package iped.engine.webapi.v2.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.ClientErrorException;
import javax.ws.rs.core.Response;

import org.apache.lucene.search.FieldDoc;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.util.BytesRef;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import iped.engine.webapi.v2.model.SearchFilterJSON;

/**
 * Encodes and decodes opaque Base64URL pagination cursors for {@code POST /v2/search}.
 * Embeds {@code sourcesGeneration}, {@code contextHash(sources, query, filters, sort)},
 * optional exact {@code total} carried over from page 1, and the last {@link ScoreDoc}/{@link FieldDoc}.
 */
public final class CursorCodec {

    private static final byte VERSION = 1;

    private static final byte TAG_NULL = 0;
    private static final byte TAG_INT = 1;
    private static final byte TAG_LONG = 2;
    private static final byte TAG_FLOAT = 3;
    private static final byte TAG_DOUBLE = 4;
    private static final byte TAG_BYTES_REF = 5;
    private static final byte TAG_STRING = 6;

    private static final ObjectMapper HASH_MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    public static final class DecodedCursor {
        public final long sourcesGeneration;
        public final int contextHash;
        public final boolean hasExactTotal;
        public final long exactTotal;
        public final ScoreDoc scoreDoc;

        public DecodedCursor(long sourcesGeneration, int contextHash, boolean hasExactTotal, long exactTotal,
                ScoreDoc scoreDoc) {
            this.sourcesGeneration = sourcesGeneration;
            this.contextHash = contextHash;
            this.hasExactTotal = hasExactTotal;
            this.exactTotal = exactTotal;
            this.scoreDoc = scoreDoc;
        }
    }

    private CursorCodec() {
    }

    public static int computeContextHash(List<String> resolvedSources, String query, List<SearchFilterJSON> filters,
            List<String> sort) {
        try {
            Map<String, Object> canonical = new LinkedHashMap<>();
            canonical.put("sources", resolvedSources != null ? resolvedSources : Collections.emptyList());
            canonical.put("query", query != null ? query : "");
            canonical.put("filters", filters != null ? filters : Collections.emptyList());
            canonical.put("sort", sort != null ? sort : Collections.emptyList());
            byte[] jsonBytes = HASH_MAPPER.writeValueAsBytes(canonical);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(jsonBytes);
            return ByteBuffer.wrap(hash, 0, 4).getInt();
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to compute search context hash", e);
        }
    }

    public static String encode(long sourcesGeneration, int contextHash, boolean hasExactTotal, long exactTotal,
            ScoreDoc scoreDoc) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
            try (DataOutputStream out = new DataOutputStream(baos)) {
                out.writeByte(VERSION);
                out.writeLong(sourcesGeneration);
                out.writeInt(contextHash);
                out.writeByte(hasExactTotal ? 1 : 0);
                out.writeLong(hasExactTotal ? exactTotal : 0L);
                out.writeInt(scoreDoc.doc);
                out.writeInt(Float.floatToRawIntBits(scoreDoc.score));

                if (scoreDoc instanceof FieldDoc fieldDoc && fieldDoc.fields != null) {
                    out.writeShort(fieldDoc.fields.length);
                    for (Object fieldVal : fieldDoc.fields) {
                        writeSortValue(out, fieldVal);
                    }
                } else {
                    out.writeShort(-1);
                }
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(baos.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException("Failed to encode search cursor", e);
        }
    }

    public static DecodedCursor decode(String cursor, long currentSourcesGeneration, int currentContextHash) {
        if (cursor == null || cursor.isBlank()) {
            throw new BadRequestException("Search cursor cannot be blank");
        }
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(cursor.trim());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Malformed Base64 search cursor");
        }

        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            byte version = in.readByte();
            if (version != VERSION) {
                throw new BadRequestException("Unsupported search cursor version: " + version);
            }
            long generation = in.readLong();
            int contextHash = in.readInt();
            boolean hasExactTotal = in.readByte() != 0;
            long exactTotal = in.readLong();
            int doc = in.readInt();
            float score = Float.intBitsToFloat(in.readInt());
            short fieldCount = in.readShort();

            ScoreDoc scoreDoc;
            if (fieldCount == -1) {
                scoreDoc = new ScoreDoc(doc, score);
            } else if (fieldCount >= 0 && fieldCount <= 64) {
                Object[] fields = new Object[fieldCount];
                for (int i = 0; i < fieldCount; i++) {
                    fields[i] = readSortValue(in);
                }
                scoreDoc = new FieldDoc(doc, score, fields);
            } else {
                throw new BadRequestException("Corrupted search cursor field count");
            }

            if (in.available() != 0) {
                throw new BadRequestException("Corrupted search cursor (trailing bytes)");
            }

            if (generation != currentSourcesGeneration) {
                throw new ClientErrorException("Sources changed since cursor was issued; please restart pagination",
                        Response.Status.CONFLICT);
            }
            if (contextHash != currentContextHash) {
                throw new BadRequestException(
                        "Cursor does not match current search query, filters, sort, or sources");
            }

            return new DecodedCursor(generation, contextHash, hasExactTotal, exactTotal, scoreDoc);
        } catch (ClientErrorException e) {
            throw e;
        } catch (IOException e) {
            throw new BadRequestException("Invalid or truncated search cursor");
        }
    }

    private static void writeSortValue(DataOutputStream out, Object val) throws IOException {
        if (val == null) {
            out.writeByte(TAG_NULL);
        } else if (val instanceof Integer i) {
            out.writeByte(TAG_INT);
            out.writeInt(i);
        } else if (val instanceof Long l) {
            out.writeByte(TAG_LONG);
            out.writeLong(l);
        } else if (val instanceof Float f) {
            out.writeByte(TAG_FLOAT);
            out.writeInt(Float.floatToRawIntBits(f));
        } else if (val instanceof Double d) {
            out.writeByte(TAG_DOUBLE);
            out.writeLong(Double.doubleToRawLongBits(d));
        } else if (val instanceof BytesRef br) {
            out.writeByte(TAG_BYTES_REF);
            out.writeInt(br.length);
            out.write(br.bytes, br.offset, br.length);
        } else if (val instanceof String s) {
            out.writeByte(TAG_STRING);
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            out.writeInt(utf8.length);
            out.write(utf8);
        } else {
            throw new IllegalArgumentException("Unsupported sort value type in cursor: " + val.getClass().getName());
        }
    }

    private static Object readSortValue(DataInputStream in) throws IOException {
        byte tag = in.readByte();
        return switch (tag) {
            case TAG_NULL -> null;
            case TAG_INT -> in.readInt();
            case TAG_LONG -> in.readLong();
            case TAG_FLOAT -> Float.intBitsToFloat(in.readInt());
            case TAG_DOUBLE -> Double.longBitsToDouble(in.readLong());
            case TAG_BYTES_REF -> {
                int len = in.readInt();
                if (len < 0 || len > 1024 * 1024) {
                    throw new BadRequestException("Invalid BytesRef length in search cursor");
                }
                byte[] buf = new byte[len];
                in.readFully(buf);
                yield new BytesRef(buf);
            }
            case TAG_STRING -> {
                int len = in.readInt();
                if (len < 0 || len > 1024 * 1024) {
                    throw new BadRequestException("Invalid String length in search cursor");
                }
                byte[] buf = new byte[len];
                in.readFully(buf);
                yield new String(buf, StandardCharsets.UTF_8);
            }
            default -> throw new BadRequestException("Unknown sort value tag in search cursor: " + tag);
        };
    }
}
