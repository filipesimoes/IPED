package iped.engine.webapi.v2.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.FieldInfos;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.index.LeafReaderContext;

import iped.data.IIPEDSource;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.task.index.IndexItem;
import iped.engine.task.index.IndexTask;
import iped.engine.task.similarity.ImageSimilarityTask;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.FieldSchemaJSON;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * Inspects Lucene {@link FieldInfos}, {@link IndexItem#getMetadataTypes()} and {@link IPEDSource#getExtraAttributes()}
 * to produce a consolidated field schema across one or more loaded cases.
 */
public final class SchemaInspector {

    public static final String ALIAS_LENGTH = "length";

    private static final Set<String> INTERNAL_NON_STORED_FIELDS = Set.of(
            IndexTask.FRAG_NUM,
            IndexTask.FRAG_PARENT_ID,
            ExtraProperties.TIME_EVENT_ORDS,
            ExtraProperties.TIME_EVENT_GROUPS);

    private static final Set<String> NON_STORED_USER_FIELDS = Set.of(
            BasicProps.CONTENT);

    private static final Set<String> KNOWN_INT_FIELDS = Set.of(
            BasicProps.ID,
            BasicProps.PARENTID,
            BasicProps.SUBITEMID,
            IndexTask.TEXT_SIZE);

    private static final Set<String> KNOWN_LONG_FIELDS = Set.of(
            BasicProps.LENGTH,
            BasicProps.OFFSET);

    private static final Set<String> KNOWN_DATE_FIELDS = Set.of(
            BasicProps.CREATED,
            BasicProps.ACCESSED,
            BasicProps.MODIFIED,
            BasicProps.CHANGED,
            BasicProps.TIMESTAMP);

    private static final Set<String> KNOWN_BINARY_FIELDS = Set.of(
            BasicProps.THUMB,
            ImageSimilarityTask.IMAGE_FEATURES);

    private static final Set<String> KNOWN_MULTIVALUED_FIELDS = Set.of(
            BasicProps.CATEGORY,
            BasicProps.TIMESTAMP,
            BasicProps.TIME_EVENT,
            ExtraProperties.LOCATIONS);

    private static final Set<String> LOSSLESS_STRING_DV_FIELDS = Set.of(
            BasicProps.CREATED,
            BasicProps.ACCESSED,
            BasicProps.MODIFIED,
            BasicProps.CHANGED,
            BasicProps.TIMESTAMP,
            BasicProps.EVIDENCE_UUID,
            IndexItem.ID_IN_SOURCE,
            IndexItem.SOURCE_PATH,
            IndexItem.SOURCE_DECODER,
            BasicProps.PARENTIDs,
            BasicProps.CONTENTTYPE,
            BasicProps.TIMEOUT,
            BasicProps.HASH,
            BasicProps.DELETED,
            BasicProps.HASCHILD,
            BasicProps.ISDIR,
            BasicProps.ISROOT,
            BasicProps.CARVED,
            BasicProps.SUBITEM,
            IndexItem.HAS_PREVIEW,
            IndexItem.PREVIEW_EXT,
            BasicProps.TIME_EVENT);

    private SchemaInspector() {
    }

    /**
     * Maps field aliases to their canonical IPED index field name.
     * Currently maps {@code "length"} -> {@code "size"} ({@link BasicProps#LENGTH}).
     */
    public static String canonicalFieldName(String rawField) {
        if (rawField == null) {
            return null;
        }
        String trimmed = rawField.trim();
        if (ALIAS_LENGTH.equals(trimmed)) {
            return BasicProps.LENGTH;
        }
        return trimmed;
    }

    public static boolean isLosslessStringDocValue(String canonicalField, String type) {
        if ("date".equals(type) || "geo".equals(type)) {
            return true;
        }
        return LOSSLESS_STRING_DV_FIELDS.contains(canonicalField);
    }

    /**
     * Whether {@link IndexItem} normalizes (ASCII-folds / lowercases) the DocValues of this field.
     * Returns: 0 = not normalized, 1 = normalized preserving case (category), 2 = normalized lowercased.
     */
    public static int docValuesNormalizationMode(String canonicalField, String type) {
        if (BasicProps.CATEGORY.equals(canonicalField)) {
            return 1;
        }
        if ("int".equals(type) || "long".equals(type) || "float".equals(type) || "double".equals(type)
                || "date".equals(type) || "geo".equals(type) || "binary".equals(type)) {
            return 0;
        }
        if (LOSSLESS_STRING_DV_FIELDS.contains(canonicalField)) {
            return 0;
        }
        return 2;
    }

    public static List<FieldSchemaJSON> listFields(Collection<? extends IIPEDSource> sources) {
        Map<String, FieldSchemaInfo> map = inspect(sources);
        List<FieldSchemaJSON> result = new ArrayList<>(map.size());
        for (FieldSchemaInfo info : map.values()) {
            result.add(info.toJSON());
        }
        return result;
    }

    public static Map<String, FieldSchemaInfo> inspectSourceOrAll(String sourceID) {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (sourceID != null && !sourceID.isBlank()) {
                IPEDSource src = Sources.getIPEDSource(sourceID);
                return inspect(List.of(src));
            }
            IPEDMultiSource multi = Sources.multiSource;
            if (multi == null || multi.getAtomicSources().isEmpty()) {
                return Collections.emptyMap();
            }
            return inspect(multi.getAtomicSources());
        } finally {
            readLock.unlock();
        }
    }

    public static List<FieldSchemaJSON> listFieldsForSourceOrAll(String sourceID) {
        Map<String, FieldSchemaInfo> map = inspectSourceOrAll(sourceID);
        List<FieldSchemaJSON> result = new ArrayList<>(map.size());
        for (FieldSchemaInfo info : map.values()) {
            result.add(info.toJSON());
        }
        return result;
    }

    public static boolean isSortable(FieldSchemaInfo info) {
        return info != null && info.hasDocValues && info.docValuesType != DocValuesType.NONE
                && info.docValuesType != DocValuesType.BINARY;
    }

    public static boolean isFacetable(FieldSchemaInfo info) {
        return isSortable(info);
    }

    public static boolean isBinaryField(String rawField, Map<String, FieldSchemaInfo> schema) {
        String canonical = canonicalFieldName(rawField);
        if (canonical == null) {
            return false;
        }
        if (KNOWN_BINARY_FIELDS.contains(canonical)) {
            return true;
        }
        FieldSchemaInfo info = schema != null ? schema.get(canonical) : null;
        return info != null && "binary".equals(info.type);
    }

    public static Map<String, FieldSchemaInfo> inspect(Collection<? extends IIPEDSource> sources) {
        Map<String, Class<?>> metadataTypes = IndexItem.getMetadataTypes();
        Map<String, FieldAccumulator> accs = new TreeMap<>();

        if (sources != null) {
            for (IIPEDSource src : sources) {
                if (src == null || src.getReader() == null) {
                    continue;
                }
                for (LeafReaderContext leaf : src.getReader().leaves()) {
                    FieldInfos fieldInfos = leaf.reader().getFieldInfos();
                    for (FieldInfo fi : fieldInfos) {
                        String rawName = fi.name;
                        if (INTERNAL_NON_STORED_FIELDS.contains(rawName)) {
                            continue;
                        }
                        if (rawName.startsWith(IndexItem.GEO_SSDV_PREFIX)) {
                            String baseName = rawName.substring(IndexItem.GEO_SSDV_PREFIX.length());
                            FieldAccumulator baseAcc = accs.computeIfAbsent(baseName, FieldAccumulator::new);
                            baseAcc.hasGeoSsdv = true;
                            baseAcc.hasDocValues = true;
                            baseAcc.multivalued = true;
                            baseAcc.docValuesType = DocValuesType.SORTED_SET;
                            baseAcc.docValuesFieldName = rawName;
                            continue;
                        }
                        if (isKnnOverflowField(fi, fieldInfos)) {
                            continue;
                        }
                        FieldAccumulator acc = accs.computeIfAbsent(rawName, FieldAccumulator::new);
                        acc.merge(fi);
                    }
                }
                if (src instanceof IPEDSource ipedSrc && ipedSrc.getExtraAttributes() != null) {
                    for (String extra : ipedSrc.getExtraAttributes()) {
                        if (extra != null && !extra.isBlank() && !INTERNAL_NON_STORED_FIELDS.contains(extra)
                                && !extra.startsWith(IndexItem.GEO_SSDV_PREFIX)) {
                            accs.computeIfAbsent(extra, FieldAccumulator::new);
                        }
                    }
                }
            }
        }

        Map<String, FieldSchemaInfo> result = new TreeMap<>();
        for (FieldAccumulator acc : accs.values()) {
            FieldSchemaInfo info = acc.build(metadataTypes);
            result.put(info.name, info);
        }
        return result;
    }

    private static boolean isKnnOverflowField(FieldInfo fi, FieldInfos allInfos) {
        if (!fi.hasVectorValues()) {
            return false;
        }
        if (fi.getDocValuesType() != DocValuesType.NONE || fi.getIndexOptions() != IndexOptions.NONE) {
            return false;
        }
        String name = fi.name;
        int i = name.length() - 1;
        while (i >= 0 && Character.isDigit(name.charAt(i))) {
            i--;
        }
        if (i < name.length() - 1 && i >= 0) {
            String base = name.substring(0, i + 1);
            return allInfos.fieldInfo(base) != null;
        }
        return false;
    }

    private static final class FieldAccumulator {
        final String name;
        boolean indexed;
        boolean hasPoints;
        boolean hasDocValues;
        boolean hasVectors;
        boolean hasGeoSsdv;
        boolean multivalued;
        int pointDimensionCount;
        int pointNumBytes;
        DocValuesType docValuesType = DocValuesType.NONE;
        String docValuesFieldName;

        FieldAccumulator(String name) {
            this.name = name;
            this.docValuesFieldName = name;
        }

        void merge(FieldInfo fi) {
            if (fi.getIndexOptions() != IndexOptions.NONE) {
                indexed = true;
            }
            if (fi.getPointDimensionCount() > 0) {
                hasPoints = true;
                pointDimensionCount = Math.max(pointDimensionCount, fi.getPointDimensionCount());
                pointNumBytes = Math.max(pointNumBytes, fi.getPointNumBytes());
            }
            if (fi.hasVectorValues()) {
                hasVectors = true;
            }
            DocValuesType dvt = fi.getDocValuesType();
            if (dvt != DocValuesType.NONE) {
                hasDocValues = true;
                if (dvt == DocValuesType.SORTED_SET || dvt == DocValuesType.SORTED_NUMERIC) {
                    multivalued = true;
                }
                if (!hasGeoSsdv) {
                    docValuesType = mergeDocValuesType(docValuesType, dvt);
                }
            }
        }

        private static DocValuesType mergeDocValuesType(DocValuesType current, DocValuesType incoming) {
            if (current == DocValuesType.NONE) {
                return incoming;
            }
            if (current == incoming) {
                return current;
            }
            if ((current == DocValuesType.SORTED && incoming == DocValuesType.SORTED_SET)
                    || (current == DocValuesType.SORTED_SET && incoming == DocValuesType.SORTED)) {
                return DocValuesType.SORTED_SET;
            }
            if ((current == DocValuesType.NUMERIC && incoming == DocValuesType.SORTED_NUMERIC)
                    || (current == DocValuesType.SORTED_NUMERIC && incoming == DocValuesType.NUMERIC)) {
                return DocValuesType.SORTED_NUMERIC;
            }
            return current;
        }

        FieldSchemaInfo build(Map<String, Class<?>> metadataTypes) {
            String type = resolveType(metadataTypes);
            boolean mv = multivalued || KNOWN_MULTIVALUED_FIELDS.contains(name);
            boolean stored = !NON_STORED_USER_FIELDS.contains(name) && !INTERNAL_NON_STORED_FIELDS.contains(name);
            String dvField = hasGeoSsdv ? (IndexItem.GEO_SSDV_PREFIX + name) : name;
            return new FieldSchemaInfo(name, type, mv, hasDocValues, hasPoints, indexed, stored,
                    docValuesType, dvField);
        }

        private String resolveType(Map<String, Class<?>> metadataTypes) {
            if (KNOWN_INT_FIELDS.contains(name)) {
                return "int";
            }
            if (KNOWN_LONG_FIELDS.contains(name)) {
                return "long";
            }
            if (KNOWN_DATE_FIELDS.contains(name) || name.endsWith(":date")) {
                return "date";
            }
            if (KNOWN_BINARY_FIELDS.contains(name) || hasVectors || docValuesType == DocValuesType.BINARY) {
                return "binary";
            }
            if (ExtraProperties.LOCATIONS.equals(name) || hasGeoSsdv
                    || (pointDimensionCount == 2 && pointNumBytes == 4)) {
                return "geo";
            }
            if (metadataTypes != null) {
                Class<?> cls = metadataTypes.get(name);
                if (cls != null) {
                    if (cls == Integer.class) {
                        return "int";
                    }
                    if (cls == Long.class) {
                        return "long";
                    }
                    if (cls == Float.class) {
                        return "float";
                    }
                    if (cls == Double.class) {
                        return "double";
                    }
                    if (cls == Date.class) {
                        return "date";
                    }
                    if (cls == IndexItem.KnnVector.class) {
                        return "binary";
                    }
                }
            }
            if (hasPoints && pointDimensionCount == 1) {
                if (pointNumBytes == 4) {
                    return "int";
                }
                if (pointNumBytes == 8) {
                    return "long";
                }
            }
            if (docValuesType == DocValuesType.NUMERIC || docValuesType == DocValuesType.SORTED_NUMERIC) {
                return "long";
            }
            return "string";
        }
    }

    public static final class FieldSchemaInfo {
        public final String name;
        public final String type;
        public final boolean multivalued;
        public final boolean hasDocValues;
        public final boolean hasPoints;
        public final boolean indexed;
        public final boolean stored;
        public final DocValuesType docValuesType;
        public final String docValuesFieldName;

        public FieldSchemaInfo(String name, String type, boolean multivalued, boolean hasDocValues, boolean hasPoints,
                boolean indexed, boolean stored, DocValuesType docValuesType, String docValuesFieldName) {
            this.name = name;
            this.type = type;
            this.multivalued = multivalued;
            this.hasDocValues = hasDocValues;
            this.hasPoints = hasPoints;
            this.indexed = indexed;
            this.stored = stored;
            this.docValuesType = docValuesType;
            this.docValuesFieldName = docValuesFieldName;
        }

        public FieldSchemaJSON toJSON() {
            return new FieldSchemaJSON(name, type, multivalued, hasDocValues, hasPoints, indexed, stored);
        }
    }
}
