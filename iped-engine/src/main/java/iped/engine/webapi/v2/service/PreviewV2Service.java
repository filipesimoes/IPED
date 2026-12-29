package iped.engine.webapi.v2.service;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.NotFoundException;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.StreamingOutput;

import org.apache.commons.lang3.StringUtils;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import iped.data.IItem;
import iped.engine.data.IPEDSource;
import iped.engine.preview.PreviewConstants;
import iped.engine.preview.PreviewRepository;
import iped.engine.preview.PreviewRepositoryManager;
import iped.engine.webapi.Sources;

/**
 * Serves pre-generated item previews from {@code iped/view} (with strict canonical path confinement)
 * or from the read-only H2 {@link PreviewRepository} ({@code previews.mv.db}), always enforcing
 * anti-XSS Content-Security-Policy and security headers.
 */
public final class PreviewV2Service {

    private static final Logger LOGGER = Logger.getLogger(PreviewV2Service.class.getName());

    private static final Pattern STRICT_HEX_HASH = Pattern.compile("^[0-9A-Fa-f]{32,128}$");
    private static final Pattern SAFE_EXT = Pattern.compile("^[A-Za-z0-9]{1,16}$");
    private static final String CHAT_JS_RESOURCE = "iped/parsers/util/js/chat.js";

    public static final int DEFAULT_TEXT_PREVIEW_LENGTH = 16_384;
    public static final int MAX_TEXT_PREVIEW_LENGTH = 65_536;

    private static final String PREVIEW_CSP = buildPreviewCsp();

    @JsonInclude(Include.NON_NULL)
    public static final class PreviewReadResult {
        private final String source;
        private final int id;
        private final boolean available;
        private final boolean textual;
        private final String mediaType;
        private final Long offset;
        private final Integer length;
        private final Long totalChars;
        private final Boolean hasMore;
        private final Long nextOffset;
        private final String text;
        private final String message;

        private PreviewReadResult(String source, int id, boolean available, boolean textual, String mediaType,
                Long offset, Integer length, Long totalChars, Boolean hasMore, Long nextOffset, String text,
                String message) {
            this.source = source;
            this.id = id;
            this.available = available;
            this.textual = textual;
            this.mediaType = mediaType;
            this.offset = offset;
            this.length = length;
            this.totalChars = totalChars;
            this.hasMore = hasMore;
            this.nextOffset = nextOffset;
            this.text = text;
            this.message = message;
        }

        public static PreviewReadResult textual(String source, int id, String mediaType, long offset, long totalChars,
                String text) {
            int returnedLen = text.length();
            boolean more = (offset + returnedLen) < totalChars;
            Long next = more ? (offset + returnedLen) : null;
            return new PreviewReadResult(source, id, true, true, mediaType, offset, returnedLen, totalChars, more, next,
                    text, null);
        }

        public static PreviewReadResult binary(String source, int id, String mediaType) {
            String msg = "Preview has binary mediaType '" + mediaType
                    + "' and cannot be returned as text. Use iped_read_document_text to extract paginated text content.";
            return new PreviewReadResult(source, id, true, false, mediaType, null, null, null, null, null, null, msg);
        }

        public static PreviewReadResult unavailable(String source, int id, String itemMediaType) {
            String detected = (itemMediaType != null && !itemMediaType.isBlank()) ? itemMediaType : "unknown";
            String msg = "No pre-generated preview is available for this document (item mediaType: '" + detected
                    + "'). Use iped_read_document_text to extract paginated text content.";
            return new PreviewReadResult(source, id, false, false, detected, null, null, null, null, null, null, msg);
        }

        public String getSource() {
            return source;
        }

        public int getId() {
            return id;
        }

        public boolean isAvailable() {
            return available;
        }

        public boolean isTextual() {
            return textual;
        }

        public String getMediaType() {
            return mediaType;
        }

        public Long getOffset() {
            return offset;
        }

        public Integer getLength() {
            return length;
        }

        public Long getTotalChars() {
            return totalChars;
        }

        public Boolean getHasMore() {
            return hasMore;
        }

        public Long getNextOffset() {
            return nextOffset;
        }

        public String getText() {
            return text;
        }

        public String getMessage() {
            return message;
        }
    }

    private PreviewV2Service() {
    }

    public static String getPreviewCsp() {
        return PREVIEW_CSP;
    }

    public static PreviewReadResult readTextPreviewPage(String sourceID, int id, long offset, int length)
            throws IOException {
        if (offset < 0) {
            throw new BadRequestException("Parameter 'offset' must be >= 0");
        }
        if (length < 1 || length > MAX_TEXT_PREVIEW_LENGTH) {
            throw new BadRequestException(
                    "Parameter 'length' must be between 1 and " + MAX_TEXT_PREVIEW_LENGTH);
        }

        IPEDSource src;
        IItem item;
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            src = Sources.getIPEDSource(sourceID);
            RelationV2Service.resolveLuceneIdOrThrow(src, sourceID, id);
            item = src.getItemByID(id);
        } finally {
            readLock.unlock();
        }

        if (item == null) {
            throw new NotFoundException("Document " + id + " not found in source '" + sourceID + "'");
        }

        try {
            String itemMediaType = item.getMediaType() != null ? item.getMediaType().toString() : null;

            // 1. Try iped/view filesystem folder with strict canonical confinement
            Path confinedViewFile = resolveConfinedViewFile(src, item);
            if (confinedViewFile != null) {
                String contentType = resolveContentType(confinedViewFile.getFileName().toString(),
                        item.getPreviewExt());
                String baseMime = stripCharset(contentType);
                if (!isTextualMediaType(baseMime)) {
                    return PreviewReadResult.binary(sourceID, id, baseMime);
                }
                try (InputStream is = Files.newInputStream(confinedViewFile)) {
                    PagedText paged = readPagedText(is, offset, length);
                    return PreviewReadResult.textual(sourceID, id, baseMime, offset, paged.totalChars, paged.text);
                }
            }

            // 2. Try read-only H2 PreviewRepository
            if (item.hasPreview()) {
                try {
                    PreviewRepository repo = PreviewRepositoryManager.getOrConfigureReadOnly(src.getModuleDir());
                    if (repo != null && repo.previewExists(item)) {
                        String contentType = resolveContentType(null, item.getPreviewExt());
                        String baseMime = stripCharset(contentType);
                        if (!isTextualMediaType(baseMime)) {
                            return PreviewReadResult.binary(sourceID, id, baseMime);
                        }
                        PagedText[] holder = new PagedText[1];
                        repo.consumePreview(item, is -> holder[0] = readPagedText(is, offset, length));
                        PagedText paged = holder[0] != null ? holder[0] : new PagedText("", 0L);
                        return PreviewReadResult.textual(sourceID, id, baseMime, offset, paged.totalChars, paged.text);
                    }
                } catch (SQLException e) {
                    LOGGER.log(Level.WARNING, "Failed to query PreviewRepository for " + sourceID + "/" + id, e);
                }
            }

            return PreviewReadResult.unavailable(sourceID, id, itemMediaType);
        } finally {
            try {
                item.dispose();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean isTextualMediaType(String baseMime) {
        if (baseMime == null || baseMime.isBlank()) {
            return false;
        }
        String lower = baseMime.toLowerCase(Locale.ROOT);
        return lower.startsWith("text/")
                || "application/xhtml+xml".equals(lower)
                || "application/json".equals(lower)
                || "application/xml".equals(lower);
    }

    private static String stripCharset(String contentType) {
        if (contentType == null) {
            return "application/octet-stream";
        }
        int semi = contentType.indexOf(';');
        return (semi >= 0 ? contentType.substring(0, semi) : contentType).trim().toLowerCase(Locale.ROOT);
    }

    private static PagedText readPagedText(InputStream is, long offset, int length) throws IOException {
        InputStreamReader reader = new InputStreamReader(is, StandardCharsets.UTF_8);
        char[] buf = new char[8192];
        StringBuilder out = new StringBuilder(Math.min(length, 8192));
        long totalChars = 0L;
        long endExclusive = offset + length;
        int read;
        while ((read = reader.read(buf)) != -1) {
            long chunkStart = totalChars;
            long chunkEnd = chunkStart + read;
            if (chunkEnd > offset && chunkStart < endExclusive) {
                int copyStart = (int) Math.max(0L, offset - chunkStart);
                int copyEnd = (int) Math.min(read, endExclusive - chunkStart);
                if (copyEnd > copyStart) {
                    out.append(buf, copyStart, copyEnd - copyStart);
                }
            }
            totalChars = chunkEnd;
        }
        return new PagedText(out.toString(), totalChars);
    }

    private record PagedText(String text, long totalChars) {
    }

    public static Response getPreview(String sourceID, int id) throws IOException {
        IPEDSource src;
        IItem item;
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            src = Sources.getIPEDSource(sourceID);
            RelationV2Service.resolveLuceneIdOrThrow(src, sourceID, id);
            item = src.getItemByID(id);
        } finally {
            readLock.unlock();
        }

        if (item == null) {
            throw new NotFoundException("Document " + id + " not found in source '" + sourceID + "'");
        }

        try {
            // 1. Try iped/view filesystem folder with strict canonical confinement
            Path confinedViewFile = resolveConfinedViewFile(src, item);
            if (confinedViewFile != null) {
                String contentType = resolveContentType(confinedViewFile.getFileName().toString(),
                        item.getPreviewExt());
                StreamingOutput stream = out -> {
                    try (InputStream is = Files.newInputStream(confinedViewFile)) {
                        is.transferTo(out);
                    }
                };
                return applySecurityHeaders(Response.ok(stream, contentType)).build();
            }

            // 2. Try read-only H2 PreviewRepository (IPED 4.3+ MakePreviewTask)
            if (item.hasPreview()) {
                PreviewRepository repo;
                try {
                    repo = PreviewRepositoryManager.getOrConfigureReadOnly(src.getModuleDir());
                    if (repo != null && repo.previewExists(item)) {
                        String contentType = resolveContentType(null, item.getPreviewExt());
                        final IItem finalItem = item;
                        StreamingOutput stream = out -> {
                            try {
                                repo.consumePreview(finalItem, is -> is.transferTo(out));
                            } catch (SQLException e) {
                                throw new WebApplicationException("Failed to read preview from repository", e,
                                        Response.Status.INTERNAL_SERVER_ERROR);
                            } finally {
                                try {
                                    finalItem.dispose();
                                } catch (Exception ignored) {
                                }
                            }
                        };
                        // Ownership transferred to StreamingOutput
                        item = null;
                        return applySecurityHeaders(Response.ok(stream, contentType)).build();
                    }
                } catch (SQLException e) {
                    LOGGER.log(Level.WARNING, "Failed to query PreviewRepository for " + sourceID + "/" + id, e);
                }
            }

            throw new NotFoundException("Preview not available for document " + id + " in source '" + sourceID + "'");
        } finally {
            if (item != null) {
                try {
                    item.dispose();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static Path resolveConfinedViewFile(IPEDSource src, IItem item) throws IOException {
        Path viewRoot = src.getModuleDir().toPath().resolve(PreviewConstants.VIEW_FOLDER_NAME);
        if (!Files.isDirectory(viewRoot)) {
            return null;
        }
        Path realViewRoot = viewRoot.toRealPath();

        // Check item's explicit viewFile if set, strictly confined to realViewRoot
        File itemViewFile = item.getViewFile();
        if (itemViewFile != null) {
            Path candidate = itemViewFile.toPath();
            if (Files.exists(candidate)) {
                Path realCandidate = candidate.toRealPath();
                if (realCandidate.startsWith(realViewRoot) && Files.isRegularFile(realCandidate)) {
                    return realCandidate;
                }
                LOGGER.warning("Blocked view file outside iped/view root: " + candidate);
                return null;
            }
        }

        // Check standard iped/view/<H0>/<H1>/<HASH>.<ext> layout
        String hash = item.getHash();
        if (StringUtils.isBlank(hash) || !STRICT_HEX_HASH.matcher(hash).matches()) {
            return null;
        }
        String ext = item.getPreviewExt();
        if (StringUtils.isNotBlank(ext)) {
            String cleanExt = ext.startsWith(".") ? ext.substring(1) : ext;
            if (!SAFE_EXT.matcher(cleanExt).matches()) {
                return null;
            }
            Path candidate = resolveViewCandidate(viewRoot, realViewRoot, hash, cleanExt);
            if (candidate != null) {
                return candidate;
            }
        }

        // Fallback: try common preview extensions if previewExt was not stored
        for (String fallbackExt : new String[] { "html", "htm", "pdf", "jpg", "jpeg", "png" }) {
            Path candidate = resolveViewCandidate(viewRoot, realViewRoot, hash, fallbackExt);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private static Path resolveViewCandidate(Path viewRoot, Path realViewRoot, String hash, String ext)
            throws IOException {
        String hUpper = hash.toUpperCase(Locale.ROOT);
        String hLower = hash.toLowerCase(Locale.ROOT);
        for (String h : new String[] { hUpper, hLower }) {
            Path p = viewRoot.resolve(String.valueOf(h.charAt(0)))
                    .resolve(String.valueOf(h.charAt(1)))
                    .resolve(h + "." + ext);
            if (Files.exists(p)) {
                Path real = p.toRealPath();
                if (real.startsWith(realViewRoot) && Files.isRegularFile(real)) {
                    return real;
                }
                LOGGER.warning("Blocked symlink/traversal outside iped/view root: " + p);
                return null;
            }
        }
        return null;
    }

    private static Response.ResponseBuilder applySecurityHeaders(Response.ResponseBuilder builder) {
        return builder
                .header("Content-Security-Policy", PREVIEW_CSP)
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "SAMEORIGIN")
                .header("Referrer-Policy", "no-referrer");
    }

    private static String resolveContentType(String fileName, String previewExt) {
        String ext = previewExt;
        if (StringUtils.isBlank(ext) && fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                ext = fileName.substring(dot + 1);
            }
        }
        if (ext == null) {
            return "application/octet-stream";
        }
        String lower = ext.startsWith(".") ? ext.substring(1).toLowerCase(Locale.ROOT) : ext.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "html", "htm" -> "text/html; charset=UTF-8";
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "svg" -> "image/svg+xml";
            case "txt", "log", "csv" -> "text/plain; charset=UTF-8";
            case "xml" -> "application/xml; charset=UTF-8";
            case "json" -> "application/json; charset=UTF-8";
            case "mp4" -> "video/mp4";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            default -> "application/octet-stream";
        };
    }

    private static String buildPreviewCsp() {
        StringBuilder scriptSrc = new StringBuilder();
        Set<String> hashes = computeChatJsCspHashes();
        if (hashes.isEmpty()) {
            scriptSrc.append("'none'");
        } else {
            boolean first = true;
            for (String h : hashes) {
                if (!first) {
                    scriptSrc.append(' ');
                }
                scriptSrc.append("'sha256-").append(h).append('\'');
                first = false;
            }
        }
        return "sandbox allow-scripts; default-src 'none'; script-src " + scriptSrc
                + "; img-src 'self' data: blob:; media-src 'self' data: blob:; style-src 'self' 'unsafe-inline';"
                + " font-src 'self' data:; connect-src 'none'; form-action 'none'; frame-ancestors 'self'";
    }

    private static Set<String> computeChatJsCspHashes() {
        Set<String> hashes = new LinkedHashSet<>();
        try (InputStream is = PreviewV2Service.class.getClassLoader().getResourceAsStream(CHAT_JS_RESOURCE)) {
            if (is == null) {
                return hashes;
            }
            String raw = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            // HTML5 spec normalizes CRLF and CR to LF before hashing inline script text
            String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
            for (String variant : new String[] {
                    normalized,
                    "\n" + normalized + "\n",
                    normalized + "\n",
                    "\n" + normalized
            }) {
                hashes.add(sha256Base64(variant));
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to compute CSP hashes for " + CHAT_JS_RESOURCE, e);
        }
        return hashes;
    }

    private static String sha256Base64(String content) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(content.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(digest);
    }
}
