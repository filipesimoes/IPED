package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;

import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.DocRefJSON;
import iped.engine.webapi.v2.model.DocsV2Request;
import iped.engine.webapi.v2.model.DocsV2Response;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.service.FieldProjector.ProjectionTarget;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;

/**
 * Shared batch document retrieval service backed by {@link FieldProjector}.
 */
public final class DocsV2Service {

    private DocsV2Service() {
    }

    public static DocsV2Response getDocs(DocsV2Request request) throws IOException {
        return getDocs(request, -1, false, false);
    }

    public static DocsV2Response getDocs(DocsV2Request request, int maxDocs, boolean allNonBinaryWhenFieldsOmitted,
            boolean rejectBinaryFields) throws IOException {
        if (request == null || request.getDocs() == null) {
            throw new BadRequestException("Request body with 'docs' array is required");
        }
        if (maxDocs > 0 && request.getDocs().size() > maxDocs) {
            throw new BadRequestException("Maximum of " + maxDocs + " document references allowed per call");
        }
        if (request.getDocs().isEmpty()) {
            return new DocsV2Response(Collections.emptyList(), Collections.emptyList());
        }

        boolean includeBookmarks = request.getIncludeBookmarks() == null || request.getIncludeBookmarks();

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            List<ProjectionTarget> targets = new ArrayList<>(request.getDocs().size());
            List<DocRefJSON> missing = new ArrayList<>();
            Set<IPEDSource> touchedSources = new LinkedHashSet<>();

            // Validate all source IDs first so unknown sources always return 404
            for (DocRefJSON ref : request.getDocs()) {
                if (ref == null || ref.getSource() == null || ref.getSource().isBlank() || ref.getId() == null) {
                    throw new BadRequestException("Each doc reference must specify non-empty 'source' and 'id'");
                }
                IPEDSource src = Sources.getIPEDSource(ref.getSource());
                touchedSources.add(src);
            }

            int outputIdx = 0;
            for (DocRefJSON ref : request.getDocs()) {
                IPEDSource src = Sources.getIPEDSource(ref.getSource());
                int itemId = ref.getId();
                int luceneId = (itemId >= 0 && itemId <= src.getLastId()) ? src.getLuceneId(itemId) : -1;
                if (luceneId < 0) {
                    missing.add(new DocRefJSON(ref.getSource(), itemId));
                } else {
                    targets.add(new ProjectionTarget(outputIdx++, ref.getSource(), src, itemId, luceneId, null));
                }
            }

            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(touchedSources);
            List<String> requestedFields = request.getFields();
            List<String> effectiveFields;
            if (requestedFields == null || requestedFields.isEmpty()) {
                if (allNonBinaryWhenFieldsOmitted) {
                    effectiveFields = collectAllNonBinaryFields(schema);
                } else {
                    effectiveFields = null;
                }
            } else {
                if (rejectBinaryFields) {
                    validateNoBinaryFields(requestedFields, schema);
                }
                effectiveFields = requestedFields;
            }

            List<HitV2JSON> docs = FieldProjector.project(targets, effectiveFields, includeBookmarks, schema);
            return new DocsV2Response(docs, missing);
        } finally {
            readLock.unlock();
        }
    }

    public static void validateNoBinaryFields(List<String> requestedFields, Map<String, FieldSchemaInfo> schema) {
        if (requestedFields == null || requestedFields.isEmpty()) {
            return;
        }
        for (String f : requestedFields) {
            if (f != null && !f.isBlank() && SchemaInspector.isBinaryField(f, schema)) {
                throw new BadRequestException(
                        "Field '" + f.trim() + "' is binary and cannot be projected via MCP");
            }
        }
    }

    private static List<String> collectAllNonBinaryFields(Map<String, FieldSchemaInfo> schema) {
        List<String> nonBinary = new ArrayList<>();
        for (FieldSchemaInfo info : schema.values()) {
            if (!"binary".equals(info.type) && (info.stored || info.hasDocValues)) {
                nonBinary.add(info.name);
            }
        }
        return nonBinary.isEmpty() ? FieldProjector.DEFAULT_FIELDS : nonBinary;
    }
}
