package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.ServerErrorException;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.Response;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.xml.sax.SAXException;

import iped.content.TikaManager;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ParsersConfig;
import iped.engine.config.ParsingTaskConfig;
import iped.engine.data.IPEDSource;
import iped.engine.task.ParsingTask;
import iped.engine.util.TikaInitializer;
import iped.engine.webapi.Main;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.v2.model.TextPageV2Response;
import iped.engine.webapi.v2.service.DiskTextCache.BlockWriter;
import iped.engine.webapi.v2.service.DiskTextCache.CacheEntry;
import iped.parsers.standard.StandardParser;

/**
 * Thread-safe paginated text extraction service backed by {@link DiskTextCache}, single-flight
 * deduplication, and per-document parse timeouts.
 */
public final class TextExtractionService {

    private static final Logger LOGGER = Logger.getLogger(TextExtractionService.class.getName());

    public static final int DEFAULT_PAGE_LENGTH = 32_768;
    public static final int MAX_PAGE_LENGTH = 1_048_576;

    @FunctionalInterface
    public interface TextExtractor {
        void extract(IPEDSource source, IItem item, BlockWriter writer, long deadlineNanos) throws Exception;
    }

    private static final Object CACHE_LOCK = new Object();
    private static volatile DiskTextCache diskCache;
    private static volatile Path configuredCacheDir;
    private static volatile long configuredMaxBytes = -1L;

    private static final ConcurrentHashMap<String, CompletableFuture<CacheEntry>> IN_FLIGHT = new ConcurrentHashMap<>();

    private static final ExecutorService PARSE_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "iped-webapi-text-parser");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicBoolean TIKA_INITIALIZED = new AtomicBoolean(false);
    private static final AtomicLong PARSE_COUNT = new AtomicLong(0);
    private static final AtomicLong CACHE_HIT_COUNT = new AtomicLong(0);

    private static volatile TextExtractor customExtractorForTesting = null;
    private static volatile long timeoutMillisOverrideForTesting = -1L;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            synchronized (CACHE_LOCK) {
                if (diskCache != null) {
                    try {
                        diskCache.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }, "iped-webapi-text-cache-shutdown"));
    }

    private TextExtractionService() {
    }

    public static TextPageV2Response getTextPage(String sourceID, int id, long offset, int length) throws IOException {
        if (offset < 0) {
            throw new BadRequestException("Parameter 'offset' must be >= 0");
        }
        if (length < 1 || length > MAX_PAGE_LENGTH) {
            throw new BadRequestException("Parameter 'length' must be between 1 and " + MAX_PAGE_LENGTH);
        }

        IPEDSource src;
        Path caseDir;
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            src = Sources.getIPEDSource(sourceID);
            RelationV2Service.resolveLuceneIdOrThrow(src, sourceID, id);
            caseDir = src.getModuleDir().toPath();
        } finally {
            readLock.unlock();
        }

        DiskTextCache cache = getOrInitCache();
        String cacheKey = DiskTextCache.buildCacheKey(caseDir, id);

        // Fast path: cache hit
        CacheEntry pinned = cache.acquireIfPresent(cacheKey);
        if (pinned != null) {
            CACHE_HIT_COUNT.incrementAndGet();
            try {
                return buildPageResponse(sourceID, id, offset, length, cache, pinned);
            } finally {
                pinned.releaseReader();
            }
        }

        // Single-flight deduplication on cache miss
        CompletableFuture<CacheEntry> newFuture = new CompletableFuture<>();
        CompletableFuture<CacheEntry> existingFuture = IN_FLIGHT.putIfAbsent(cacheKey, newFuture);
        if (existingFuture != null) {
            try {
                existingFuture.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted while waiting for text extraction");
            } catch (ExecutionException e) {
                rethrowExecutionCause(e.getCause());
            }
            CacheEntry joined = cache.acquireIfPresent(cacheKey);
            if (joined != null) {
                CACHE_HIT_COUNT.incrementAndGet();
                try {
                    return buildPageResponse(sourceID, id, offset, length, cache, joined);
                } finally {
                    joined.releaseReader();
                }
            }
        }

        try {
            CacheEntry created = parseAndCache(src, id, cache, cacheKey);
            newFuture.complete(created);
            try {
                return buildPageResponse(sourceID, id, offset, length, cache, created);
            } finally {
                created.releaseReader();
            }
        } catch (Throwable t) {
            newFuture.completeExceptionally(t);
            if (t instanceof WebApplicationException) {
                throw (WebApplicationException) t;
            }
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            throw new IOException("Text extraction failed for " + sourceID + "/" + id, t);
        } finally {
            IN_FLIGHT.remove(cacheKey, newFuture);
        }
    }

    private static TextPageV2Response buildPageResponse(String sourceID, int id, long offset, int length,
            DiskTextCache cache, CacheEntry entry) throws IOException {
        String text = cache.readSlice(entry, offset, length);
        int returnedLength = text.length();
        boolean hasMore = (offset + returnedLength) < entry.totalChars;
        return new TextPageV2Response(sourceID, id, offset, returnedLength, entry.totalChars, hasMore, text);
    }

    private static CacheEntry parseAndCache(IPEDSource src, int itemId, DiskTextCache cache, String cacheKey)
            throws Exception {
        PARSE_COUNT.incrementAndGet();
        long timeoutMs = getEffectiveTimeoutMillis();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);

        BlockWriter writer = cache.newBlockWriter(cacheKey);
        boolean committed = false;
        try {
            Future<?> task = PARSE_EXECUTOR.submit(() -> {
                IItem item = null;
                ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
                readLock.lock();
                try {
                    item = src.getItemByID(itemId);
                } finally {
                    readLock.unlock();
                }
                try {
                    TextExtractor extractor = customExtractorForTesting;
                    if (extractor != null) {
                        extractor.extract(src, item, writer, deadlineNanos);
                    } else {
                        extractWithStandardParser(src, item, writer, deadlineNanos);
                    }
                    return null;
                } finally {
                    if (item != null) {
                        try {
                            item.dispose();
                        } catch (Exception ignored) {
                        }
                    }
                }
            });

            try {
                task.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                task.cancel(true);
                throw new ServerErrorException("Text extraction timed out after " + timeoutMs + " ms",
                        Response.Status.GATEWAY_TIMEOUT, te);
            } catch (InterruptedException ie) {
                task.cancel(true);
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Text extraction interrupted");
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause();
                if (cause instanceof ParseTimeoutException) {
                    throw new ServerErrorException("Text extraction timed out after " + timeoutMs + " ms",
                            Response.Status.GATEWAY_TIMEOUT, cause);
                }
                rethrowExecutionCause(cause);
            } catch (CancellationException ce) {
                throw new ServerErrorException("Text extraction cancelled", Response.Status.GATEWAY_TIMEOUT, ce);
            }

            CacheEntry entry = cache.commitAndAcquire(writer);
            committed = true;
            return entry;
        } finally {
            if (!committed) {
                writer.abort();
            }
        }
    }

    private static void extractWithStandardParser(IPEDSource src, IItem item, BlockWriter writer, long deadlineNanos)
            throws Exception {
        ensureTikaInitialized();

        StandardParser parser = new StandardParser();
        parser.setPrintMetadata(false);
        parser.setCanUseForkParser(false);

        Metadata metadata = new Metadata();
        ParsingTask.fillMetadata(item, metadata);

        ParseContext context = buildParseContext(src, item, parser);
        DeadlineBlockContentHandler handler = new DeadlineBlockContentHandler(writer, deadlineNanos);

        try (TikaInputStream is = item.getTikaStream()) {
            if (is == null) {
                return;
            }
            parser.parse(is, handler, metadata, context);
        }
    }

    private static ParseContext buildParseContext(IPEDSource src, IItem item, StandardParser parser) throws Exception {
        ConfigurationManager cm = ConfigurationManager.get();
        if (cm != null && cm.findObject(ParsingTaskConfig.class) != null) {
            ParsingTask expander = new ParsingTask(item, parser);
            expander.init(cm);
            ParseContext ctx = expander.getTikaContext(src);
            expander.setExtractEmbedded(false);
            return ctx;
        }
        ParseContext ctx = new ParseContext();
        ctx.set(IItem.class, item);
        return ctx;
    }

    private static void ensureTikaInitialized() {
        if (TIKA_INITIALIZED.get()) {
            return;
        }
        synchronized (TIKA_INITIALIZED) {
            if (TIKA_INITIALIZED.get()) {
                return;
            }
            try {
                ConfigurationManager cm = ConfigurationManager.get();
                if (cm != null && cm.findObject(ParsersConfig.class) != null) {
                    TikaInitializer.init(cm);
                } else {
                    TikaManager.initializeTikaConfig(false, false);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "TikaInitializer.init failed; falling back to default TikaManager init", t);
                try {
                    TikaManager.initializeTikaConfig(false, false);
                } catch (Throwable ignored) {
                }
            } finally {
                TIKA_INITIALIZED.set(true);
            }
        }
    }

    public static DiskTextCache getOrInitCache() throws IOException {
        ApiSecurityConfig config = Main.getSecurityConfig();
        Path desiredDir = config.getTextCacheDir();
        long desiredMaxBytes = config.getTextCacheMaxMb() * 1024L * 1024L;

        DiskTextCache current = diskCache;
        if (current != null && Objects.equals(configuredCacheDir, desiredDir) && configuredMaxBytes == desiredMaxBytes) {
            return current;
        }
        synchronized (CACHE_LOCK) {
            current = diskCache;
            if (current != null && Objects.equals(configuredCacheDir, desiredDir)
                    && configuredMaxBytes == desiredMaxBytes) {
                return current;
            }
            if (current != null) {
                try {
                    current.close();
                } catch (IOException ignored) {
                }
            }
            diskCache = new DiskTextCache(desiredDir, desiredMaxBytes);
            configuredCacheDir = desiredDir;
            configuredMaxBytes = desiredMaxBytes;
            return diskCache;
        }
    }

    /**
     * Explicitly reconfigures the cache (useful for tests with custom small maxBytes).
     */
    public static void configureCacheForTesting(Path dir, long maxBytes) throws IOException {
        synchronized (CACHE_LOCK) {
            if (diskCache != null) {
                diskCache.close();
            }
            diskCache = new DiskTextCache(dir, maxBytes);
            configuredCacheDir = Main.getSecurityConfig().getTextCacheDir();
            configuredMaxBytes = Main.getSecurityConfig().getTextCacheMaxMb() * 1024L * 1024L;
        }
    }

    public static void resetForTesting() {
        customExtractorForTesting = null;
        timeoutMillisOverrideForTesting = -1L;
        PARSE_COUNT.set(0);
        CACHE_HIT_COUNT.set(0);
        synchronized (CACHE_LOCK) {
            if (diskCache != null) {
                try {
                    diskCache.close();
                } catch (IOException ignored) {
                }
                diskCache = null;
                configuredCacheDir = null;
                configuredMaxBytes = -1L;
            }
        }
    }

    public static void setCustomExtractorForTesting(TextExtractor extractor) {
        customExtractorForTesting = extractor;
    }

    public static void setTimeoutMillisOverrideForTesting(long timeoutMillis) {
        timeoutMillisOverrideForTesting = timeoutMillis;
    }

    public static long getParseCount() {
        return PARSE_COUNT.get();
    }

    public static long getCacheHitCount() {
        return CACHE_HIT_COUNT.get();
    }

    public static void resetMetrics() {
        PARSE_COUNT.set(0);
        CACHE_HIT_COUNT.set(0);
    }

    private static long getEffectiveTimeoutMillis() {
        long override = timeoutMillisOverrideForTesting;
        if (override > 0) {
            return override;
        }
        return Main.getSecurityConfig().getTextParseTimeoutSec() * 1000L;
    }

    private static void rethrowExecutionCause(Throwable cause) throws IOException {
        if (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof WebApplicationException) {
            throw (WebApplicationException) cause;
        }
        if (cause instanceof IOException) {
            throw (IOException) cause;
        }
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        throw new IOException("Text extraction failed", cause);
    }

    public static final class ParseTimeoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ParseTimeoutException(String message) {
            super(message);
        }
    }

    private static final class DeadlineBlockContentHandler extends ContentHandlerDecorator {
        private final BlockWriter writer;
        private final long deadlineNanos;

        DeadlineBlockContentHandler(BlockWriter writer, long deadlineNanos) {
            this.writer = writer;
            this.deadlineNanos = deadlineNanos;
        }

        private void checkDeadline() {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadlineNanos) {
                throw new ParseTimeoutException("Text extraction deadline exceeded");
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) throws SAXException {
            checkDeadline();
            try {
                writer.append(ch, start, length);
            } catch (IOException e) {
                throw new SAXException(e);
            }
        }

        @Override
        public void ignorableWhitespace(char[] ch, int start, int length) throws SAXException {
            checkDeadline();
            try {
                writer.append(ch, start, length);
            } catch (IOException e) {
                throw new SAXException(e);
            }
        }
    }
}
