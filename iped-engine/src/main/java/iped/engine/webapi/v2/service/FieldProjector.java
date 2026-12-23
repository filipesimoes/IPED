package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedNumericDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.index.StoredFieldVisitor;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.NumericUtils;

import iped.data.IBookmarks;
import iped.engine.data.IPEDSource;
import iped.engine.task.index.IndexItem;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.properties.BasicProps;

/**
 * Projects requested fields for a batch of Lucene documents across one or more {@link IPEDSource} instances.
 * <p>
 * Strategy:
 * <ol>
 *   <li>Reads all lossless fields directly from Lucene DocValues (numerics, dates, technical strings, geo).</li>
 *   <li>Falls back to a {@link SelectiveStoredFieldVisitor} restricted strictly to the remaining requested fields
 *       (e.g. original-case/accented strings, {@code offset}, or explicitly requested binaries encoded as Base64),
 *       never touching {@code thumbnail} or {@code similarityFeatures} unless explicitly requested.</li>
 * </ol>
 */
public final class FieldProjector {

    public static final List<String> DEFAULT_FIELDS = List.of(
            BasicProps.NAME,
            BasicProps.PATH,
            BasicProps.TYPE,
            BasicProps.CATEGORY,
            BasicProps.LENGTH,
            BasicProps.MODIFIED,
            BasicProps.HASH);

    public static final class ProjectionTarget {
        public final int outputIndex;
        public final String sourceId;
        public final IPEDSource source;
        public final int itemId;
        public final int sourceLuceneId;
        public final Float score;

        public ProjectionTarget(int outputIndex, String sourceId, IPEDSource source, int itemId, int sourceLuceneId,
                Float score) {
            this.outputIndex = outputIndex;
            this.sourceId = sourceId;
            this.source = source;
            this.itemId = itemId;
            this.sourceLuceneId = sourceLuceneId;
            this.score = score;
        }
    }

    private FieldProjector() {
    }

    public static List<String> normalizeRequestedFields(List<String> requestedFields) {
        if (requestedFields == null || requestedFields.isEmpty()) {
            return DEFAULT_FIELDS;
        }
        LinkedHashSet<String> canonical = new LinkedHashSet<>();
        for (String f : requestedFields) {
            if (f != null && !f.isBlank()) {
                canonical.add(SchemaInspector.canonicalFieldName(f));
            }
        }
        return canonical.isEmpty() ? DEFAULT_FIELDS : new ArrayList<>(canonical);
    }

    public static List<HitV2JSON> project(List<ProjectionTarget> targets, List<String> requestedFields,
            boolean includeBookmarks, Map<String, FieldSchemaInfo> schema) throws IOException {
        if (targets == null || targets.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> fields = normalizeRequestedFields(requestedFields);
        HitV2JSON[] results = new HitV2JSON[targets.size()];

        // Group targets by IPEDSource
        Map<IPEDSource, List<ProjectionTarget>> bySource = new LinkedHashMap<>();
        for (ProjectionTarget target : targets) {
            bySource.computeIfAbsent(target.source, k -> new ArrayList<>()).add(target);
        }

        for (Map.Entry<IPEDSource, List<ProjectionTarget>> srcEntry : bySource.entrySet()) {
            IPEDSource source = srcEntry.getKey();
            List<ProjectionTarget> sourceTargets = srcEntry.getValue();
            List<LeafReaderContext> leaves = source.getReader().leaves();

            // Group targets by leaf segment
            Map<Integer, List<LeafTarget>> byLeaf = new HashMap<>();
            for (ProjectionTarget target : sourceTargets) {
                int leafIdx = ReaderUtil.subIndex(target.sourceLuceneId, leaves);
                LeafReaderContext leaf = leaves.get(leafIdx);
                int docInLeaf = target.sourceLuceneId - leaf.docBase;
                byLeaf.computeIfAbsent(leafIdx, k -> new ArrayList<>()).add(new LeafTarget(target, docInLeaf));
            }

            for (Map.Entry<Integer, List<LeafTarget>> leafEntry : byLeaf.entrySet()) {
                LeafReaderContext leaf = leaves.get(leafEntry.getKey());
                List<LeafTarget> leafTargets = leafEntry.getValue();
                leafTargets.sort(Comparator.comparingInt(lt -> lt.docInLeaf));
                projectLeaf(leaf.reader(), leafTargets, fields, includeBookmarks, schema, results);
            }
        }

        List<HitV2JSON> output = new ArrayList<>(results.length);
        Collections.addAll(output, results);
        return output;
    }

    private static void projectLeaf(LeafReader leafReader, List<LeafTarget> leafTargets, List<String> fields,
            boolean includeBookmarks, Map<String, FieldSchemaInfo> schema, HitV2JSON[] results) throws IOException {

        FieldInfos fieldInfos = leafReader.getFieldInfos();
        List<FieldPlan> dvPlans = new ArrayList<>();
        Set<String> storedFieldNames = new LinkedHashSet<>();

        for (String fieldName : fields) {
            FieldSchemaInfo schemaInfo = schema != null ? schema.get(fieldName) : null;
            String type = schemaInfo != null ? schemaInfo.type : "string";
            String dvFieldName = (schemaInfo != null && schemaInfo.docValuesFieldName != null)
                    ? schemaInfo.docValuesFieldName
                    : fieldName;

            FieldInfo dvFi = fieldInfos.fieldInfo(dvFieldName);
            if (dvFi == null && !dvFieldName.equals(fieldName)) {
                dvFi = fieldInfos.fieldInfo(IndexItem.GEO_SSDV_PREFIX + fieldName);
                if (dvFi != null) {
                    dvFieldName = IndexItem.GEO_SSDV_PREFIX + fieldName;
                }
            }

            DocValuesType dvt = dvFi != null ? dvFi.getDocValuesType() : DocValuesType.NONE;
            if (canUseDocValuesLosslessly(fieldName, type, dvt)) {
                dvPlans.add(new FieldPlan(fieldName, dvFieldName, type, dvt,
                        schemaInfo != null && schemaInfo.multivalued));
            } else {
                storedFieldNames.add(fieldName);
            }
        }

        // Prepare per-target field maps
        @SuppressWarnings("unchecked")
        Map<String, Object>[] fieldMaps = new Map[leafTargets.size()];
        for (int i = 0; i < leafTargets.size(); i++) {
            fieldMaps[i] = new LinkedHashMap<>();
        }

        // 1. Read lossless fields from DocValues (one pass per field in ascending docInLeaf order)
        for (FieldPlan plan : dvPlans) {
            readDocValuesForPlan(leafReader, plan, leafTargets, fieldMaps);
        }

        // 2. Read remaining fields via SelectiveStoredFieldVisitor ONLY when needed
        if (!storedFieldNames.isEmpty()) {
            StoredFields storedFields = leafReader.storedFields();
            SelectiveStoredFieldVisitor visitor = new SelectiveStoredFieldVisitor(storedFieldNames, schema);
            for (int i = 0; i < leafTargets.size(); i++) {
                visitor.reset(fieldMaps[i]);
                storedFields.document(leafTargets.get(i).docInLeaf, visitor);
            }
        }

        // 3. Assemble HitV2JSON + optional bookmarks/selected
        for (int i = 0; i < leafTargets.size(); i++) {
            ProjectionTarget target = leafTargets.get(i).target;
            List<String> bookmarks = null;
            Boolean selected = null;
            if (includeBookmarks) {
                IBookmarks bm = target.source.getBookmarks();
                if (bm != null) {
                    bookmarks = bm.getBookmarkList(target.itemId);
                    selected = bm.isChecked(target.itemId);
                } else {
                    bookmarks = Collections.emptyList();
                    selected = Boolean.FALSE;
                }
            }
            results[target.outputIndex] = new HitV2JSON(
                    target.sourceId,
                    target.itemId,
                    target.score,
                    fieldMaps[i],
                    bookmarks,
                    selected);
        }
    }

    private static boolean canUseDocValuesLosslessly(String fieldName, String type, DocValuesType dvt) {
        if (dvt == DocValuesType.NONE || dvt == DocValuesType.BINARY) {
            return false;
        }
        if ("binary".equals(type)) {
            return false;
        }
        if (dvt == DocValuesType.NUMERIC || dvt == DocValuesType.SORTED_NUMERIC) {
            return true;
        }
        if (dvt == DocValuesType.SORTED || dvt == DocValuesType.SORTED_SET) {
            return SchemaInspector.isLosslessStringDocValue(fieldName, type);
        }
        return false;
    }

    private static void readDocValuesForPlan(LeafReader leafReader, FieldPlan plan, List<LeafTarget> leafTargets,
            Map<String, Object>[] fieldMaps) throws IOException {
        switch (plan.docValuesType) {
            case NUMERIC -> {
                NumericDocValues ndv = leafReader.getNumericDocValues(plan.dvFieldName);
                if (ndv == null) {
                    return;
                }
                for (int i = 0; i < leafTargets.size(); i++) {
                    int doc = leafTargets.get(i).docInLeaf;
                    if (ndv.advanceExact(doc)) {
                        Object decoded = decodeSingleNumeric(ndv.longValue(), plan.type);
                        fieldMaps[i].put(plan.canonicalName, plan.multivalued ? List.of(decoded) : decoded);
                    }
                }
            }
            case SORTED_NUMERIC -> {
                SortedNumericDocValues sndv = leafReader.getSortedNumericDocValues(plan.dvFieldName);
                if (sndv == null) {
                    return;
                }
                for (int i = 0; i < leafTargets.size(); i++) {
                    int doc = leafTargets.get(i).docInLeaf;
                    if (sndv.advanceExact(doc)) {
                        int count = sndv.docValueCount();
                        List<Object> vals = new ArrayList<>(count);
                        for (int j = 0; j < count; j++) {
                            vals.add(decodeSortedNumeric(sndv.nextValue(), plan.type));
                        }
                        if (!vals.isEmpty()) {
                            fieldMaps[i].put(plan.canonicalName,
                                    (plan.multivalued || vals.size() > 1) ? vals : vals.get(0));
                        }
                    }
                }
            }
            case SORTED -> {
                SortedDocValues sdv = leafReader.getSortedDocValues(plan.dvFieldName);
                if (sdv == null) {
                    return;
                }
                for (int i = 0; i < leafTargets.size(); i++) {
                    int doc = leafTargets.get(i).docInLeaf;
                    if (sdv.advanceExact(doc)) {
                        BytesRef ref = sdv.lookupOrd(sdv.ordValue());
                        String str = ref.utf8ToString();
                        if ("date".equals(plan.type) && str.isEmpty()) {
                            continue;
                        }
                        fieldMaps[i].put(plan.canonicalName, plan.multivalued ? List.of(str) : str);
                    }
                }
            }
            case SORTED_SET -> {
                SortedSetDocValues ssdv = leafReader.getSortedSetDocValues(plan.dvFieldName);
                if (ssdv == null) {
                    return;
                }
                for (int i = 0; i < leafTargets.size(); i++) {
                    int doc = leafTargets.get(i).docInLeaf;
                    if (ssdv.advanceExact(doc)) {
                        int count = ssdv.docValueCount();
                        List<String> vals = new ArrayList<>(count);
                        for (int j = 0; j < count; j++) {
                            String str = ssdv.lookupOrd(ssdv.nextOrd()).utf8ToString();
                            if ("date".equals(plan.type) && str.isEmpty()) {
                                continue;
                            }
                            vals.add(str);
                        }
                        if (!vals.isEmpty()) {
                            fieldMaps[i].put(plan.canonicalName,
                                    (plan.multivalued || vals.size() > 1) ? vals : vals.get(0));
                        }
                    }
                }
            }
            default -> {
            }
        }
    }

    private static Object decodeSingleNumeric(long raw, String type) {
        return switch (type) {
            case "int" -> (int) raw;
            case "float" -> Float.intBitsToFloat((int) raw);
            case "double" -> Double.longBitsToDouble(raw);
            default -> raw;
        };
    }

    private static Object decodeSortedNumeric(long raw, String type) {
        return switch (type) {
            case "int" -> (int) raw;
            case "float" -> NumericUtils.sortableIntToFloat((int) raw);
            case "double" -> NumericUtils.sortableLongToDouble(raw);
            default -> raw;
        };
    }

    private static final class LeafTarget {
        final ProjectionTarget target;
        final int docInLeaf;

        LeafTarget(ProjectionTarget target, int docInLeaf) {
            this.target = target;
            this.docInLeaf = docInLeaf;
        }
    }

    private static final class FieldPlan {
        final String canonicalName;
        final String dvFieldName;
        final String type;
        final DocValuesType docValuesType;
        final boolean multivalued;

        FieldPlan(String canonicalName, String dvFieldName, String type, DocValuesType docValuesType,
                boolean multivalued) {
            this.canonicalName = canonicalName;
            this.dvFieldName = dvFieldName;
            this.type = type;
            this.docValuesType = docValuesType;
            this.multivalued = multivalued;
        }
    }

    /**
     * Custom {@link StoredFieldVisitor} that loads ONLY the explicitly requested remaining fields,
     * skipping binary/heavy stored fields such as {@code thumbnail} and {@code similarityFeatures}.
     */
    static final class SelectiveStoredFieldVisitor extends StoredFieldVisitor {

        private final Set<String> wantedFields;
        private final Map<String, FieldSchemaInfo> schema;
        private Map<String, Object> targetMap;

        SelectiveStoredFieldVisitor(Set<String> wantedFields, Map<String, FieldSchemaInfo> schema) {
            this.wantedFields = wantedFields;
            this.schema = schema;
        }

        void reset(Map<String, Object> map) {
            this.targetMap = map;
        }

        @Override
        public Status needsField(FieldInfo fieldInfo) {
            return wantedFields.contains(fieldInfo.name) ? Status.YES : Status.NO;
        }

        @Override
        public void stringField(FieldInfo fieldInfo, String value) {
            if (value == null) {
                return;
            }
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            if (info != null && "date".equals(info.type) && value.isEmpty()) {
                return;
            }
            Object converted = coerceStringIfNumeric(value, info);
            putValue(fieldInfo.name, converted, info != null && info.multivalued);
        }

        @Override
        public void intField(FieldInfo fieldInfo, int value) {
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            putValue(fieldInfo.name, value, info != null && info.multivalued);
        }

        @Override
        public void longField(FieldInfo fieldInfo, long value) {
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            putValue(fieldInfo.name, value, info != null && info.multivalued);
        }

        @Override
        public void floatField(FieldInfo fieldInfo, float value) {
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            putValue(fieldInfo.name, value, info != null && info.multivalued);
        }

        @Override
        public void doubleField(FieldInfo fieldInfo, double value) {
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            putValue(fieldInfo.name, value, info != null && info.multivalued);
        }

        @Override
        public void binaryField(FieldInfo fieldInfo, byte[] value) {
            if (value == null) {
                return;
            }
            FieldSchemaInfo info = schema != null ? schema.get(fieldInfo.name) : null;
            String encoded = Base64.getEncoder().encodeToString(value);
            putValue(fieldInfo.name, encoded, info != null && info.multivalued);
        }

        private static Object coerceStringIfNumeric(String value, FieldSchemaInfo info) {
            if (info == null || value.isEmpty()) {
                return value;
            }
            try {
                return switch (info.type) {
                    case "int" -> Integer.valueOf(value);
                    case "long" -> Long.valueOf(value);
                    case "float" -> Float.valueOf(value);
                    case "double" -> Double.valueOf(value);
                    default -> value;
                };
            } catch (NumberFormatException e) {
                return value;
            }
        }

        @SuppressWarnings("unchecked")
        private void putValue(String fieldName, Object value, boolean schemaMultivalued) {
            Object existing = targetMap.get(fieldName);
            if (existing == null) {
                if (schemaMultivalued) {
                    List<Object> list = new ArrayList<>(2);
                    list.add(value);
                    targetMap.put(fieldName, list);
                } else {
                    targetMap.put(fieldName, value);
                }
            } else if (existing instanceof List) {
                ((List<Object>) existing).add(value);
            } else {
                List<Object> list = new ArrayList<>(2);
                list.add(existing);
                list.add(value);
                targetMap.put(fieldName, list);
            }
        }
    }
}
