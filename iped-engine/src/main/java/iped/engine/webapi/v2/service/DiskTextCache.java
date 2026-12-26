package iped.engine.webapi.v2.service;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import com.github.luben.zstd.Zstd;

/**
 * Thread-safe disk-backed LRU cache for extracted document text.
 * <p>
 * Stores each document as indexed 64K-char UTF-8 blocks compressed with Zstd (falling back to Deflate
 * if native zstd is unavailable), allowing O(pageSize) random-access pagination without reading or
 * decompressing the whole document.
 */
public final class DiskTextCache implements Closeable {

    private static final Logger LOGGER = Logger.getLogger(DiskTextCache.class.getName());

    public static final int BLOCK_CHARS = 65_536;
    private static final int FORMAT_VERSION = 1;
    private static final int MAGIC = 0x49505458; // "IPTX"
    private static final int FOOTER_BYTES = 28;
    private static final int BLOCK_ENTRY_BYTES = 21;
    private static final byte CODEC_ZSTD = 1;
    private static final byte CODEC_DEFLATE = 2;
    private static final int ZSTD_LEVEL = 3;

    private static final boolean ZSTD_AVAILABLE = detectZstd();

    private final Path cacheDir;
    private final boolean persistent;
    private final long maxBytes;

    // Access-ordered LRU map guarded by 'this'
    private final LinkedHashMap<String, CacheEntry> lru = new LinkedHashMap<>(64, 0.75f, true);
    private long currentBytes = 0L;

    public DiskTextCache(Path configuredDir, long maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive, got: " + maxBytes);
        }
        this.maxBytes = maxBytes;
        if (configuredDir != null) {
            Files.createDirectories(configuredDir);
            this.cacheDir = configuredDir.toAbsolutePath().normalize();
            this.persistent = true;
            rehydrateFromDisk();
        } else {
            this.cacheDir = Files.createTempDirectory("iped-webapi-text-cache-");
            this.persistent = false;
        }
    }

    private static boolean detectZstd() {
        try {
            byte[] sample = "iped-zstd-check".getBytes(StandardCharsets.UTF_8);
            byte[] compressed = Zstd.compress(sample, ZSTD_LEVEL);
            byte[] decompressed = Zstd.decompress(compressed, sample.length);
            return decompressed != null && decompressed.length == sample.length;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Native zstd-jni unavailable; falling back to Deflate for DiskTextCache", t);
            return false;
        }
    }

    public static String buildCacheKey(Path caseDir, int itemId) {
        String canonical;
        try {
            canonical = caseDir.toRealPath().toString();
        } catch (IOException e) {
            canonical = caseDir.toAbsolutePath().normalize().toString();
        }
        return sha256Hex16(canonical) + "_" + itemId;
    }

    private static String sha256Hex16(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", digest[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public Path getCacheDir() {
        return cacheDir;
    }

    public boolean isPersistent() {
        return persistent;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public synchronized long getCurrentBytes() {
        return currentBytes;
    }

    public synchronized int size() {
        return lru.size();
    }

    /**
     * Looks up a cached entry and pins it ({@code activeReaders++}) if present.
     * Caller MUST invoke {@link CacheEntry#releaseReader()} in a {@code finally} block.
     */
    public synchronized CacheEntry acquireIfPresent(String key) {
        CacheEntry entry = lru.get(key);
        if (entry == null) {
            return null;
        }
        if (!Files.isRegularFile(entry.file)) {
            lru.remove(key);
            currentBytes -= entry.fileSize;
            return null;
        }
        entry.activeReaders.incrementAndGet();
        return entry;
    }

    /**
     * Creates a temporary writer file inside the cache directory.
     */
    public BlockWriter newBlockWriter(String key) throws IOException {
        Path tmpFile = Files.createTempFile(cacheDir, key + ".", ".tmp");
        return new BlockWriter(key, tmpFile);
    }

    /**
     * Atomically commits a completed {@link BlockWriter} into the cache and returns a pinned
     * {@link CacheEntry}. Caller MUST invoke {@link CacheEntry#releaseReader()} in a {@code finally} block.
     */
    public CacheEntry commitAndAcquire(BlockWriter writer) throws IOException {
        CacheEntry newEntry = writer.finish(cacheDir.resolve(writer.key + ".zst"));
        synchronized (this) {
            CacheEntry previous = lru.remove(writer.key);
            if (previous != null) {
                currentBytes -= previous.fileSize;
            }
            lru.put(writer.key, newEntry);
            currentBytes += newEntry.fileSize;
            newEntry.activeReaders.incrementAndGet();
            evictIfNeededLocked();
            return newEntry;
        }
    }

    private void evictIfNeededLocked() {
        if (currentBytes <= maxBytes) {
            return;
        }
        Iterator<Map.Entry<String, CacheEntry>> it = lru.entrySet().iterator();
        while (currentBytes > maxBytes && it.hasNext()) {
            Map.Entry<String, CacheEntry> mapEntry = it.next();
            CacheEntry candidate = mapEntry.getValue();
            if (candidate.activeReaders.get() > 0) {
                continue;
            }
            it.remove();
            currentBytes -= candidate.fileSize;
            deleteQuietly(candidate.file);
        }
    }

    /**
     * Reads a slice of characters {@code [offset, offset + length)} from a pinned {@link CacheEntry}.
     */
    public String readSlice(CacheEntry entry, long offset, int length) throws IOException {
        if (length <= 0 || offset >= entry.totalChars) {
            return "";
        }
        long end = Math.min(entry.totalChars, offset + length);
        int toRead = (int) (end - offset);
        StringBuilder out = new StringBuilder(toRead);

        try (FileChannel ch = FileChannel.open(entry.file, StandardOpenOption.READ)) {
            long blockStartChar = 0L;
            for (BlockMeta block : entry.blocks) {
                long blockEndChar = blockStartChar + block.charCount;
                if (blockEndChar <= offset) {
                    blockStartChar = blockEndChar;
                    continue;
                }
                if (blockStartChar >= end) {
                    break;
                }

                byte[] compressed = new byte[block.compressedSize];
                readFully(ch, ByteBuffer.wrap(compressed), block.fileOffset);
                byte[] uncompressed = decompress(compressed, block.uncompressedUtf8Size, block.codec);
                String blockStr = new String(uncompressed, StandardCharsets.UTF_8);

                int sliceStart = (int) Math.max(0L, offset - blockStartChar);
                int sliceEnd = (int) Math.min(blockStr.length(), end - blockStartChar);
                if (sliceStart < sliceEnd) {
                    out.append(blockStr, sliceStart, sliceEnd);
                }

                blockStartChar = blockEndChar;
            }
        }
        return out.toString();
    }

    private void rehydrateFromDisk() throws IOException {
        List<RehydratedFile> found = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir)) {
            for (Path p : stream) {
                String name = p.getFileName().toString();
                if (name.endsWith(".tmp")) {
                    deleteQuietly(p);
                    continue;
                }
                if (!name.endsWith(".zst") || !Files.isRegularFile(p)) {
                    continue;
                }
                String key = name.substring(0, name.length() - 4);
                try {
                    CacheEntry entry = readEntryTrailer(key, p);
                    FileTime mtime = Files.getLastModifiedTime(p);
                    found.add(new RehydratedFile(entry, mtime.toMillis()));
                } catch (IOException e) {
                    LOGGER.log(Level.FINE, "Discarding invalid text cache file: " + p, e);
                    deleteQuietly(p);
                }
            }
        }
        // Oldest first so LinkedHashMap LRU order matches mtime
        found.sort(Comparator.comparingLong(f -> f.mtimeMillis));
        synchronized (this) {
            for (RehydratedFile rf : found) {
                lru.put(rf.entry.key, rf.entry);
                currentBytes += rf.entry.fileSize;
            }
            evictIfNeededLocked();
        }
    }

    private static CacheEntry readEntryTrailer(String key, Path file) throws IOException {
        long fileSize = Files.size(file);
        if (fileSize < FOOTER_BYTES) {
            throw new IOException("Cache file too small: " + fileSize);
        }
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer footer = ByteBuffer.allocate(FOOTER_BYTES);
            readFully(ch, footer, fileSize - FOOTER_BYTES);
            footer.flip();

            long totalChars = footer.getLong();
            int blockCount = footer.getInt();
            long indexOffset = footer.getLong();
            int version = footer.getInt();
            int magic = footer.getInt();

            if (magic != MAGIC || version != FORMAT_VERSION || blockCount < 0 || totalChars < 0) {
                throw new IOException("Invalid cache file header/magic");
            }
            long expectedIndexBytes = (long) blockCount * BLOCK_ENTRY_BYTES;
            if (indexOffset < 0 || indexOffset + expectedIndexBytes != fileSize - FOOTER_BYTES) {
                throw new IOException("Corrupt cache index offset");
            }

            List<BlockMeta> blocks = new ArrayList<>(blockCount);
            if (blockCount > 0) {
                ByteBuffer indexBuf = ByteBuffer.allocate((int) expectedIndexBytes);
                readFully(ch, indexBuf, indexOffset);
                indexBuf.flip();
                for (int i = 0; i < blockCount; i++) {
                    long off = indexBuf.getLong();
                    int compSize = indexBuf.getInt();
                    int uncompSize = indexBuf.getInt();
                    int charCount = indexBuf.getInt();
                    byte codec = indexBuf.get();
                    blocks.add(new BlockMeta(off, compSize, uncompSize, charCount, codec));
                }
            }
            return new CacheEntry(key, file, fileSize, totalChars, blocks);
        }
    }

    private static void readFully(FileChannel ch, ByteBuffer dst, long position) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, pos);
            if (n < 0) {
                throw new IOException("Unexpected EOF reading cache file at offset " + pos);
            }
            pos += n;
        }
    }

    private static CompressedBlock compress(byte[] utf8) {
        if (ZSTD_AVAILABLE) {
            try {
                byte[] out = Zstd.compress(utf8, ZSTD_LEVEL);
                return new CompressedBlock(out, CODEC_ZSTD);
            } catch (Throwable t) {
                LOGGER.log(Level.FINE, "Zstd compression failed, falling back to Deflate", t);
            }
        }
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(utf8);
            deflater.finish();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(64, utf8.length / 2));
            byte[] buf = new byte[4096];
            while (!deflater.finished()) {
                int count = deflater.deflate(buf);
                baos.write(buf, 0, count);
            }
            return new CompressedBlock(baos.toByteArray(), CODEC_DEFLATE);
        } finally {
            deflater.end();
        }
    }

    private static byte[] decompress(byte[] compressed, int uncompressedSize, byte codec) throws IOException {
        if (codec == CODEC_ZSTD) {
            byte[] out = Zstd.decompress(compressed, uncompressedSize);
            if (out == null || out.length != uncompressedSize) {
                throw new IOException("Zstd decompression size mismatch");
            }
            return out;
        }
        if (codec == CODEC_DEFLATE) {
            Inflater inflater = new Inflater();
            try {
                inflater.setInput(compressed);
                byte[] out = new byte[uncompressedSize];
                int offset = 0;
                while (offset < uncompressedSize && !inflater.finished()) {
                    int n = inflater.inflate(out, offset, uncompressedSize - offset);
                    if (n == 0 && inflater.needsInput()) {
                        break;
                    }
                    offset += n;
                }
                if (offset != uncompressedSize) {
                    throw new IOException("Deflate decompression size mismatch: expected " + uncompressedSize
                            + ", got " + offset);
                }
                return out;
            } catch (DataFormatException e) {
                throw new IOException("Corrupt deflate block", e);
            } finally {
                inflater.end();
            }
        }
        throw new IOException("Unsupported compression codec: " + codec);
    }

    @Override
    public synchronized void close() throws IOException {
        if (!persistent) {
            for (CacheEntry entry : lru.values()) {
                deleteQuietly(entry.file);
            }
            lru.clear();
            currentBytes = 0L;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir)) {
                for (Path p : stream) {
                    deleteQuietly(p);
                }
            } catch (IOException ignored) {
            }
            deleteQuietly(cacheDir);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
            }
        }
    }

    public static final class BlockWriter implements Closeable {
        final String key;
        private final Path tmpFile;
        private final FileChannel channel;
        private final StringBuilder buffer = new StringBuilder(BLOCK_CHARS);
        private final List<BlockMeta> blocks = new ArrayList<>();
        private long totalChars = 0L;
        private long currentOffset = 0L;
        private boolean finished = false;
        private boolean closed = false;

        BlockWriter(String key, Path tmpFile) throws IOException {
            this.key = key;
            this.tmpFile = tmpFile;
            this.channel = FileChannel.open(tmpFile, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
        }

        public void append(char[] ch, int start, int length) throws IOException {
            int pos = start;
            int remaining = length;
            while (remaining > 0) {
                int space = BLOCK_CHARS - buffer.length();
                int copy = Math.min(space, remaining);
                buffer.append(ch, pos, copy);
                pos += copy;
                remaining -= copy;
                if (buffer.length() >= BLOCK_CHARS) {
                    flushBlock();
                }
            }
        }

        public void append(CharSequence seq) throws IOException {
            if (seq == null || seq.length() == 0) {
                return;
            }
            int pos = 0;
            int remaining = seq.length();
            while (remaining > 0) {
                int space = BLOCK_CHARS - buffer.length();
                int copy = Math.min(space, remaining);
                buffer.append(seq, pos, pos + copy);
                pos += copy;
                remaining -= copy;
                if (buffer.length() >= BLOCK_CHARS) {
                    flushBlock();
                }
            }
        }

        private void flushBlock() throws IOException {
            if (buffer.length() == 0) {
                return;
            }
            String blockStr = buffer.toString();
            int charCount = blockStr.length();
            buffer.setLength(0);

            byte[] utf8 = blockStr.getBytes(StandardCharsets.UTF_8);
            CompressedBlock cb = compress(utf8);
            writeFully(channel, ByteBuffer.wrap(cb.bytes));
            blocks.add(new BlockMeta(currentOffset, cb.bytes.length, utf8.length, charCount, cb.codec));
            currentOffset += cb.bytes.length;
            totalChars += charCount;
        }

        CacheEntry finish(Path targetFile) throws IOException {
            flushBlock();
            long indexOffset = currentOffset;
            ByteBuffer indexBuf = ByteBuffer.allocate(blocks.size() * BLOCK_ENTRY_BYTES + FOOTER_BYTES);
            for (BlockMeta bm : blocks) {
                indexBuf.putLong(bm.fileOffset);
                indexBuf.putInt(bm.compressedSize);
                indexBuf.putInt(bm.uncompressedUtf8Size);
                indexBuf.putInt(bm.charCount);
                indexBuf.put(bm.codec);
            }
            indexBuf.putLong(totalChars);
            indexBuf.putInt(blocks.size());
            indexBuf.putLong(indexOffset);
            indexBuf.putInt(FORMAT_VERSION);
            indexBuf.putInt(MAGIC);
            indexBuf.flip();
            writeFully(channel, indexBuf);
            channel.close();
            closed = true;

            Files.move(tmpFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            finished = true;
            long fileSize = Files.size(targetFile);
            return new CacheEntry(key, targetFile, fileSize, totalChars, blocks);
        }

        public void abort() {
            try {
                if (!closed) {
                    channel.close();
                    closed = true;
                }
            } catch (IOException ignored) {
            }
            if (!finished) {
                deleteQuietly(tmpFile);
            }
        }

        @Override
        public void close() {
            abort();
        }

        private static void writeFully(FileChannel ch, ByteBuffer src) throws IOException {
            while (src.hasRemaining()) {
                ch.write(src);
            }
        }
    }

    public static final class CacheEntry {
        public final String key;
        public final Path file;
        public final long fileSize;
        public final long totalChars;
        final List<BlockMeta> blocks;
        final AtomicInteger activeReaders = new AtomicInteger(0);

        CacheEntry(String key, Path file, long fileSize, long totalChars, List<BlockMeta> blocks) {
            this.key = key;
            this.file = file;
            this.fileSize = fileSize;
            this.totalChars = totalChars;
            this.blocks = blocks;
        }

        public void releaseReader() {
            activeReaders.decrementAndGet();
        }
    }

    private static final class BlockMeta {
        final long fileOffset;
        final int compressedSize;
        final int uncompressedUtf8Size;
        final int charCount;
        final byte codec;

        BlockMeta(long fileOffset, int compressedSize, int uncompressedUtf8Size, int charCount, byte codec) {
            this.fileOffset = fileOffset;
            this.compressedSize = compressedSize;
            this.uncompressedUtf8Size = uncompressedUtf8Size;
            this.charCount = charCount;
            this.codec = codec;
        }
    }

    private static final class CompressedBlock {
        final byte[] bytes;
        final byte codec;

        CompressedBlock(byte[] bytes, byte codec) {
            this.bytes = bytes;
            this.codec = codec;
        }
    }

    private static final class RehydratedFile {
        final CacheEntry entry;
        final long mtimeMillis;

        RehydratedFile(CacheEntry entry, long mtimeMillis) {
            this.entry = entry;
            this.mtimeMillis = mtimeMillis;
        }
    }
}
