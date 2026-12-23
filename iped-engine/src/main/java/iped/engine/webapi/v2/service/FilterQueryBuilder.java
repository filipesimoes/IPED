package iped.engine.webapi.v2.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.ws.rs.BadRequestException;

import org.apache.lucene.document.DoublePoint;
import org.apache.lucene.document.FloatPoint;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.SortedSetDocValuesField;
import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.FieldExistsQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TermRangeQuery;
import org.apache.lucene.util.BytesRef;

import iped.data.IIPEDSource;
import iped.engine.localization.CategoryLocalization;
import iped.engine.task.index.IndexItem;
import iped.engine.webapi.v2.model.SearchFilterJSON;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.properties.BasicProps;

/**
 * Translates structured {@link SearchFilterJSON} clauses into Lucene filter {@link Query} objects.
 */
public final class FilterQueryBuilder {

    public static final String VIRTUAL_BOOKMARKS = "bookmarks";
    public static final String VIRTUAL_SELECTED = "selected";

    private FilterQueryBuilder() {
    }

    public static Query build(SearchFilterJSON filter, IIPEDSource targetCase, Map<String, FieldSchemaInfo> schema) {
        if (filter == null) {
            throw new BadRequestException("Filter entry cannot be null");
        }
        if (filter.getField() == null || filter.getField().isBlank()) {
            throw new BadRequestException("Filter 'field' is required");
        }
        if (filter.getOp() == null || filter.getOp().isBlank()) {
            throw new BadRequestException("Filter 'op' is required for field '" + filter.getField() + "'");
        }

        String field = SchemaInspector.canonicalFieldName(filter.getField());
        String op = filter.getOp().trim().toLowerCase(Locale.ROOT);

        if (VIRTUAL_BOOKMARKS.equals(field)) {
            return buildBookmarksFilter(filter, op, targetCase);
        }
        if (VIRTUAL_SELECTED.equals(field)) {
            return buildSelectedFilter(filter, op, targetCase);
        }

        FieldSchemaInfo info = schema != null ? schema.get(field) : null;
        if (info == null) {
            // Dynamic field absent across all target cases: tolerant semantics
            if ("exists".equals(op)) {
                boolean expected = filter.getValue() == null || parseBoolean(filter.getValue(), field);
                return expected ? new MatchNoDocsQuery("Absent field: " + field) : new MatchAllDocsQuery();
            }
            if ("eq".equals(op) || "in".equals(op) || "range".equals(op)) {
                return new MatchNoDocsQuery("Absent field: " + field);
            }
            throw new BadRequestException("Unsupported filter operator '" + filter.getOp() + "'");
        }

        return switch (op) {
            case "exists" -> buildExistsFilter(filter, info);
            case "eq" -> buildEqOrInFilter(List.of(requireNonNullValue(filter.getValue(), field, "eq")), info, targetCase);
            case "in" -> buildEqOrInFilter(requireNonEmptyValues(filter.getValues(), field), info, targetCase);
            case "range" -> buildRangeFilter(filter, info);
            default -> throw new BadRequestException("Unsupported filter operator '" + filter.getOp() + "'");
        };
    }

    private static Query buildBookmarksFilter(SearchFilterJSON filter, String op, IIPEDSource targetCase) {
        return switch (op) {
            case "eq" -> {
                Object val = requireNonNullValue(filter.getValue(), VIRTUAL_BOOKMARKS, "eq");
                yield BookmarkBitmapQuery.forBookmarks(targetCase, Set.of(val.toString()));
            }
            case "in" -> {
                List<Object> vals = requireNonEmptyValues(filter.getValues(), VIRTUAL_BOOKMARKS);
                Set<String> names = new LinkedHashSet<>();
                for (Object v : vals) {
                    if (v != null) {
                        names.add(v.toString());
                    }
                }
                if (names.isEmpty()) {
                    yield new MatchNoDocsQuery("Empty bookmarks filter");
                }
                yield BookmarkBitmapQuery.forBookmarks(targetCase, names);
            }
            case "exists" -> {
                boolean expected = filter.getValue() == null || parseBoolean(filter.getValue(), VIRTUAL_BOOKMARKS);
                yield BookmarkBitmapQuery.forBookmarksExists(targetCase, expected);
            }
            default -> throw new BadRequestException(
                    "Operator '" + op + "' is not supported on virtual field 'bookmarks' (allowed: eq, in, exists)");
        };
    }

    private static Query buildSelectedFilter(SearchFilterJSON filter, String op, IIPEDSource targetCase) {
        if ("eq".equals(op)) {
            boolean expected = parseBoolean(requireNonNullValue(filter.getValue(), VIRTUAL_SELECTED, "eq"),
                    VIRTUAL_SELECTED);
            return BookmarkBitmapQuery.forSelected(targetCase, expected);
        }
        if ("exists".equals(op)) {
            boolean expected = filter.getValue() == null || parseBoolean(filter.getValue(), VIRTUAL_SELECTED);
            return BookmarkBitmapQuery.forSelected(targetCase, expected);
        }
        throw new BadRequestException(
                "Operator '" + op + "' is not supported on virtual field 'selected' (allowed: eq, exists)");
    }

    private static Query buildExistsFilter(SearchFilterJSON filter, FieldSchemaInfo info) {
        boolean expected = filter.getValue() == null || parseBoolean(filter.getValue(), info.name);

        Query positiveExists;
        if ("date".equals(info.type)) {
            // IndexItem stores empty string "" for null dates; exclude empty strings
            if (info.hasDocValues && info.docValuesType == DocValuesType.SORTED) {
                positiveExists = SortedDocValuesField.newSlowRangeQuery(info.docValuesFieldName,
                        new BytesRef(new byte[] { 1 }), null, true, false);
            } else if (info.hasDocValues && info.docValuesType == DocValuesType.SORTED_SET) {
                positiveExists = SortedSetDocValuesField.newSlowRangeQuery(info.docValuesFieldName,
                        new BytesRef(new byte[] { 1 }), null, true, false);
            } else {
                positiveExists = TermRangeQuery.newStringRange(info.name, "\u0001", null, true, false);
            }
        } else if (info.hasDocValues) {
            positiveExists = new FieldExistsQuery(info.docValuesFieldName);
        } else if (info.hasPoints || info.indexed) {
            positiveExists = new FieldExistsQuery(info.name);
        } else {
            positiveExists = new MatchNoDocsQuery("Field not indexed and has no DocValues: " + info.name);
        }

        if (expected) {
            return positiveExists;
        }
        return new BooleanQuery.Builder()
                .add(new MatchAllDocsQuery(), BooleanClause.Occur.FILTER)
                .add(positiveExists, BooleanClause.Occur.MUST_NOT)
                .build();
    }

    private static Query buildEqOrInFilter(List<Object> rawValues, FieldSchemaInfo info, IIPEDSource targetCase) {
        if (BasicProps.CATEGORY.equals(info.name)) {
            return buildCategoryFilter(rawValues, info, targetCase);
        }

        return switch (info.type) {
            case "int" -> buildIntExactOrSet(rawValues, info);
            case "long" -> buildLongExactOrSet(rawValues, info);
            case "float" -> buildFloatExactOrSet(rawValues, info);
            case "double" -> buildDoubleExactOrSet(rawValues, info);
            case "date" -> buildDateExactOrSet(rawValues, info);
            case "geo" -> buildGeoExactOrSet(rawValues, info);
            default -> buildStringExactOrSet(rawValues, info);
        };
    }

    private static Query buildCategoryFilter(List<Object> rawValues, FieldSchemaInfo info, IIPEDSource targetCase) {
        Set<String> expandedLower = new LinkedHashSet<>();
        for (Object raw : rawValues) {
            if (raw == null) {
                continue;
            }
            String input = raw.toString();
            String canonical = CategoryLocalization.getInstance().getNonLocalizedCategory(input);
            String lower = canonical.toLowerCase(Locale.ROOT);
            expandedLower.add(lower);
            if (targetCase != null) {
                Set<String> descendants = targetCase.getDescendantsCategories(lower);
                if (descendants != null && !descendants.isEmpty()) {
                    for (String desc : descendants) {
                        expandedLower.add(desc.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        if (expandedLower.isEmpty()) {
            return new MatchNoDocsQuery("Empty category filter");
        }

        // IPED indexes BasicProps.CATEGORY as untokenized lowercased terms (KeywordAnalyzer + LowerCaseFilter)
        List<BytesRef> termBytes = new ArrayList<>(expandedLower.size());
        for (String catLower : expandedLower) {
            termBytes.add(new BytesRef(catLower));
        }
        return new TermInSetQuery(info.name, termBytes);
    }

    private static Query buildIntExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        int[] values = new int[rawValues.size()];
        for (int i = 0; i < rawValues.size(); i++) {
            values[i] = parseInt(rawValues.get(i), info.name);
        }
        if (values.length == 1) {
            return IntPoint.newExactQuery(info.name, values[0]);
        }
        return IntPoint.newSetQuery(info.name, values);
    }

    private static Query buildLongExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        long[] values = new long[rawValues.size()];
        for (int i = 0; i < rawValues.size(); i++) {
            values[i] = parseLong(rawValues.get(i), info.name);
        }
        if (values.length == 1) {
            return LongPoint.newExactQuery(info.name, values[0]);
        }
        return LongPoint.newSetQuery(info.name, values);
    }

    private static Query buildFloatExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        float[] values = new float[rawValues.size()];
        for (int i = 0; i < rawValues.size(); i++) {
            values[i] = parseFloat(rawValues.get(i), info.name);
        }
        if (values.length == 1) {
            return FloatPoint.newExactQuery(info.name, values[0]);
        }
        return FloatPoint.newSetQuery(info.name, values);
    }

    private static Query buildDoubleExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        double[] values = new double[rawValues.size()];
        for (int i = 0; i < rawValues.size(); i++) {
            values[i] = parseDouble(rawValues.get(i), info.name);
        }
        if (values.length == 1) {
            return DoublePoint.newExactQuery(info.name, values[0]);
        }
        return DoublePoint.newSetQuery(info.name, values);
    }

    private static Query buildDateExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        List<BytesRef> bytes = new ArrayList<>(rawValues.size());
        for (Object v : rawValues) {
            if (v != null) {
                bytes.add(new BytesRef(v.toString()));
            }
        }
        if (bytes.isEmpty()) {
            return new MatchNoDocsQuery("Empty date filter");
        }
        if (info.indexed) {
            if (bytes.size() == 1) {
                return new TermQuery(new Term(info.name, bytes.get(0)));
            }
            return new TermInSetQuery(info.name, bytes);
        }
        return buildSortedDvSetQuery(info, bytes);
    }

    private static Query buildGeoExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        List<BytesRef> bytes = new ArrayList<>(rawValues.size());
        for (Object v : rawValues) {
            if (v != null) {
                bytes.add(new BytesRef(v.toString()));
            }
        }
        if (bytes.isEmpty()) {
            return new MatchNoDocsQuery("Empty geo filter");
        }
        return buildSortedDvSetQuery(info, bytes);
    }

    private static Query buildStringExactOrSet(List<Object> rawValues, FieldSchemaInfo info) {
        int normMode = SchemaInspector.docValuesNormalizationMode(info.name, info.type);
        List<BytesRef> bytes = new ArrayList<>(rawValues.size());
        for (Object v : rawValues) {
            if (v != null) {
                String s = v.toString();
                String normalized = applyNormalization(s, normMode);
                bytes.add(new BytesRef(normalized));
            }
        }
        if (bytes.isEmpty()) {
            return new MatchNoDocsQuery("Empty string filter");
        }
        if (info.hasDocValues && (info.docValuesType == DocValuesType.SORTED
                || info.docValuesType == DocValuesType.SORTED_SET)) {
            return buildSortedDvSetQuery(info, bytes);
        }
        if (info.indexed) {
            if (bytes.size() == 1) {
                return new TermQuery(new Term(info.name, bytes.get(0)));
            }
            return new TermInSetQuery(info.name, bytes);
        }
        return new MatchNoDocsQuery("Field cannot be filtered: " + info.name);
    }

    private static Query buildSortedDvSetQuery(FieldSchemaInfo info, Collection<BytesRef> bytes) {
        if (info.docValuesType == DocValuesType.SORTED_SET) {
            return SortedSetDocValuesField.newSlowSetQuery(info.docValuesFieldName, bytes);
        }
        if (info.docValuesType == DocValuesType.SORTED) {
            return SortedDocValuesField.newSlowSetQuery(info.docValuesFieldName, bytes);
        }
        return new MatchNoDocsQuery("Field has no sorted DocValues: " + info.name);
    }

    private static Query buildRangeFilter(SearchFilterJSON filter, FieldSchemaInfo info) {
        if (filter.getMin() == null && filter.getMax() == null) {
            throw new BadRequestException("Range filter on '" + info.name + "' requires at least 'min' or 'max'");
        }
        boolean includeMin = filter.getIncludeMin() == null || filter.getIncludeMin();
        boolean includeMax = filter.getIncludeMax() == null || filter.getIncludeMax();

        return switch (info.type) {
            case "int" -> {
                int lower = filter.getMin() != null ? parseInt(filter.getMin(), info.name) : Integer.MIN_VALUE;
                int upper = filter.getMax() != null ? parseInt(filter.getMax(), info.name) : Integer.MAX_VALUE;
                if (filter.getMin() != null && !includeMin) {
                    if (lower == Integer.MAX_VALUE) {
                        yield new MatchNoDocsQuery("Empty int range");
                    }
                    lower++;
                }
                if (filter.getMax() != null && !includeMax) {
                    if (upper == Integer.MIN_VALUE) {
                        yield new MatchNoDocsQuery("Empty int range");
                    }
                    upper--;
                }
                if (lower > upper) {
                    yield new MatchNoDocsQuery("Inverted int range");
                }
                yield IntPoint.newRangeQuery(info.name, lower, upper);
            }
            case "long" -> {
                long lower = filter.getMin() != null ? parseLong(filter.getMin(), info.name) : Long.MIN_VALUE;
                long upper = filter.getMax() != null ? parseLong(filter.getMax(), info.name) : Long.MAX_VALUE;
                if (filter.getMin() != null && !includeMin) {
                    if (lower == Long.MAX_VALUE) {
                        yield new MatchNoDocsQuery("Empty long range");
                    }
                    lower++;
                }
                if (filter.getMax() != null && !includeMax) {
                    if (upper == Long.MIN_VALUE) {
                        yield new MatchNoDocsQuery("Empty long range");
                    }
                    upper--;
                }
                if (lower > upper) {
                    yield new MatchNoDocsQuery("Inverted long range");
                }
                yield LongPoint.newRangeQuery(info.name, lower, upper);
            }
            case "float" -> {
                float lower = filter.getMin() != null ? parseFloat(filter.getMin(), info.name)
                        : Float.NEGATIVE_INFINITY;
                float upper = filter.getMax() != null ? parseFloat(filter.getMax(), info.name)
                        : Float.POSITIVE_INFINITY;
                if (filter.getMin() != null && !includeMin) {
                    lower = Math.nextUp(lower);
                }
                if (filter.getMax() != null && !includeMax) {
                    upper = Math.nextDown(upper);
                }
                if (lower > upper) {
                    yield new MatchNoDocsQuery("Inverted float range");
                }
                yield FloatPoint.newRangeQuery(info.name, lower, upper);
            }
            case "double" -> {
                double lower = filter.getMin() != null ? parseDouble(filter.getMin(), info.name)
                        : Double.NEGATIVE_INFINITY;
                double upper = filter.getMax() != null ? parseDouble(filter.getMax(), info.name)
                        : Double.POSITIVE_INFINITY;
                if (filter.getMin() != null && !includeMin) {
                    lower = Math.nextUp(lower);
                }
                if (filter.getMax() != null && !includeMax) {
                    upper = Math.nextDown(upper);
                }
                if (lower > upper) {
                    yield new MatchNoDocsQuery("Inverted double range");
                }
                yield DoublePoint.newRangeQuery(info.name, lower, upper);
            }
            case "date" -> {
                String lower = filter.getMin() != null ? filter.getMin().toString() : "\u0001";
                String upper = filter.getMax() != null ? filter.getMax().toString() : null;
                boolean effIncludeMin = filter.getMin() != null ? includeMin : true;
                if (info.indexed) {
                    yield TermRangeQuery.newStringRange(info.name, lower, upper, effIncludeMin, includeMax);
                }
                BytesRef lowerRef = new BytesRef(lower);
                BytesRef upperRef = upper != null ? new BytesRef(upper) : null;
                if (info.docValuesType == DocValuesType.SORTED_SET) {
                    yield SortedSetDocValuesField.newSlowRangeQuery(info.docValuesFieldName, lowerRef, upperRef,
                            effIncludeMin, includeMax);
                }
                yield SortedDocValuesField.newSlowRangeQuery(info.docValuesFieldName, lowerRef, upperRef,
                        effIncludeMin, includeMax);
            }
            default -> {
                int normMode = SchemaInspector.docValuesNormalizationMode(info.name, info.type);
                BytesRef lowerRef = filter.getMin() != null
                        ? new BytesRef(applyNormalization(filter.getMin().toString(), normMode))
                        : null;
                BytesRef upperRef = filter.getMax() != null
                        ? new BytesRef(applyNormalization(filter.getMax().toString(), normMode))
                        : null;
                if (info.hasDocValues && info.docValuesType == DocValuesType.SORTED) {
                    yield SortedDocValuesField.newSlowRangeQuery(info.docValuesFieldName, lowerRef, upperRef,
                            includeMin, includeMax);
                }
                if (info.hasDocValues && info.docValuesType == DocValuesType.SORTED_SET) {
                    yield SortedSetDocValuesField.newSlowRangeQuery(info.docValuesFieldName, lowerRef, upperRef,
                            includeMin, includeMax);
                }
                if (info.indexed) {
                    yield new TermRangeQuery(info.name, lowerRef, upperRef, includeMin, includeMax);
                }
                yield new MatchNoDocsQuery("Range filter not supported on field: " + info.name);
            }
        };
    }

    private static String applyNormalization(String raw, int normMode) {
        return switch (normMode) {
            case 1 -> IndexItem.normalize(raw, false);
            case 2 -> IndexItem.normalize(raw, true);
            default -> raw;
        };
    }

    private static Object requireNonNullValue(Object val, String field, String op) {
        if (val == null) {
            throw new BadRequestException("Filter '" + op + "' on field '" + field + "' requires 'value'");
        }
        return val;
    }

    private static List<Object> requireNonEmptyValues(List<Object> vals, String field) {
        if (vals == null || vals.isEmpty()) {
            throw new BadRequestException("Filter 'in' on field '" + field + "' requires non-empty 'values'");
        }
        return vals;
    }

    private static boolean parseBoolean(Object val, String field) {
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return true;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return false;
            }
        }
        throw new BadRequestException("Expected boolean value for field '" + field + "', got: " + val);
    }

    private static int parseInt(Object val, String field) {
        if (val instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(val.toString().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("Expected integer value for field '" + field + "', got: " + val);
        }
    }

    private static long parseLong(Object val, String field) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(val.toString().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("Expected long value for field '" + field + "', got: " + val);
        }
    }

    private static float parseFloat(Object val, String field) {
        if (val instanceof Number n) {
            return n.floatValue();
        }
        try {
            return Float.parseFloat(val.toString().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("Expected float value for field '" + field + "', got: " + val);
        }
    }

    private static double parseDouble(Object val, String field) {
        if (val instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(val.toString().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("Expected double value for field '" + field + "', got: " + val);
        }
    }
}
