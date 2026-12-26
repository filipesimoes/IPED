package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;

import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.LeafReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.SortedNumericDocValues;
import org.apache.lucene.index.SortedSetDocValues;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.Query;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.FixedBitSet;

import iped.data.IBookmarks;
import iped.engine.data.IPEDSource;
import iped.engine.localization.CategoryLocalization;
import iped.engine.metadata.MetadataSearch;
import iped.engine.metadata.MoneyCount;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.FacetBucketJSON;
import iped.engine.webapi.v2.model.FacetRangeJSON;
import iped.engine.webapi.v2.model.FacetSpecJSON;
import iped.engine.webapi.v2.model.FacetsV2Request;
import iped.engine.webapi.v2.model.FacetsV2Response;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.engine.webapi.v2.service.SearchV2Service.MatchingDocsBitSets;
import iped.engine.webapi.v2.service.SearchV2Service.TargetSearchContext;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.localization.LocalizedProperties;
import iped.properties.BasicProps;

/**
 * DocValues-based facet aggregation service for {@code POST /v2/facets}.
 * Computes the matching document {@link FixedBitSet} once per request with zero scoring
 * and zero stored-field loading.
 */
public final class FacetsV2Service {

    public static final int DEFAULT_FACET_LIMIT = 50;
    public static final int MAX_FACET_LIMIT = 10_000;

    private FacetsV2Service() {
    }

    public static FacetsV2Response compute(FacetsV2Request request)
            throws IOException, ParseException, QueryNodeException {
        FacetsV2Request req = request != null ? request : new FacetsV2Request();

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(req.getSources());
            if (ctx == null) {
                return new FacetsV2Response(0L, Collections.emptyMap());
            }

            String queryText = req.getQuery() != null ? req.getQuery() : "";
            Query finalQuery = SearchV2Service.buildFinalQuery(ctx, queryText, req.getFilters());
            MatchingDocsBitSets matching = SearchV2Service.collectMatchingBitSets(ctx.targetCase.getSearcher(),
                    finalQuery);

            Map<String, List<FacetBucketJSON>> facetsResult = new LinkedHashMap<>();
            List<FacetSpecJSON> specs = req.getFacets();
            if (specs != null) {
                for (FacetSpecJSON spec : specs) {
                    if (spec == null || spec.getField() == null || spec.getField().isBlank()) {
                        throw new BadRequestException("Each facet entry must specify a non-empty 'field'");
                    }
                    String requestedField = spec.getField().trim();
                    List<FacetBucketJSON> buckets = computeFacet(ctx, matching, spec, requestedField);
                    facetsResult.put(requestedField, buckets);
                }
            }

            return new FacetsV2Response(matching.totalHits, facetsResult);
        } finally {
            readLock.unlock();
        }
    }

    private static List<FacetBucketJSON> computeFacet(TargetSearchContext ctx, MatchingDocsBitSets matching,
            FacetSpecJSON spec, String requestedField) throws IOException {

        int limit = spec.getLimit() != null ? spec.getLimit() : DEFAULT_FACET_LIMIT;
        if (limit < 1 || limit > MAX_FACET_LIMIT) {
            throw new BadRequestException(
                    "Facet 'limit' must be between 1 and " + MAX_FACET_LIMIT + " for field '" + requestedField + "'");
        }

        String rawSort = spec.getSort();
        String sort = (rawSort == null || rawSort.isBlank()) ? null : rawSort.trim().toLowerCase(Locale.ROOT);
        if (sort != null && !"count".equals(sort) && !"value".equals(sort)) {
            throw new BadRequestException(
                    "Invalid facet sort '" + rawSort + "' for field '" + requestedField + "'. Expected 'count' or 'value'");
        }

        String rawScale = spec.getScale();
        String scale = (rawScale == null || rawScale.isBlank()) ? "none" : rawScale.trim().toLowerCase(Locale.ROOT);
        if (!"none".equals(scale) && !"linear".equals(scale) && !"log".equals(scale)) {
            throw new BadRequestException("Invalid facet scale '" + rawScale + "' for field '" + requestedField
                    + "'. Expected 'none', 'linear', or 'log'");
        }

        boolean hasRanges = spec.getRanges() != null && !spec.getRanges().isEmpty();
        if (hasRanges && !"none".equals(scale)) {
            throw new BadRequestException(
                    "Facet 'ranges' and 'scale' cannot both be specified for field '" + requestedField + "'");
        }

        String nonLocalized = LocalizedProperties.getNonLocalizedField(requestedField);
        String canonical = SchemaInspector.canonicalFieldName(nonLocalized);

        if ("bookmarks".equalsIgnoreCase(canonical)) {
            if (hasRanges || !"none".equals(scale)) {
                throw new BadRequestException("Facet 'bookmarks' does not support 'ranges' or 'scale'");
            }
            return computeBookmarksFacet(ctx, matching, limit, sort != null ? sort : "count");
        }
        if ("selected".equalsIgnoreCase(canonical)) {
            if (hasRanges || !"none".equals(scale)) {
                throw new BadRequestException("Facet 'selected' does not support 'ranges' or 'scale'");
            }
            return computeSelectedFacet(ctx, matching, limit, sort != null ? sort : "count");
        }

        FieldSchemaInfo info = ctx.schema.get(canonical);
        if (info == null) {
            // Dynamic metadata field absent from loaded cases
            return Collections.emptyList();
        }
        if (!info.hasDocValues || info.docValuesType == DocValuesType.NONE
                || info.docValuesType == DocValuesType.BINARY) {
            throw new BadRequestException("Field '" + requestedField + "' does not have DocValues for faceting");
        }

        boolean isNumericDv = info.docValuesType == DocValuesType.NUMERIC
                || info.docValuesType == DocValuesType.SORTED_NUMERIC;
        if (!"none".equals(scale) && !isNumericDv) {
            throw new BadRequestException(
                    "Facet scale '" + scale + "' is only supported on numeric fields (field '" + requestedField + "')");
        }

        if (matching.totalHits == 0) {
            if (hasRanges) {
                return buildEmptyRangeBuckets(spec.getRanges());
            }
            return Collections.emptyList();
        }

        if (hasRanges) {
            if (isNumericDv) {
                return computeNumericRanges(matching, info, spec.getRanges(), sort, limit);
            }
            return computeStringRanges(matching, info, spec.getRanges(), sort, limit);
        }

        if (isNumericDv) {
            if ("linear".equals(scale) || "log".equals(scale)) {
                return computeNumericAutoScale(matching, info, "log".equals(scale), sort, limit);
            }
            return computeNumericDiscrete(matching, info, sort != null ? sort : "count", limit);
        }

        return computeStringFacet(matching, info, sort != null ? sort : "count", limit);
    }

    private static List<FacetBucketJSON> computeBookmarksFacet(TargetSearchContext ctx, MatchingDocsBitSets matching,
            int limit, String sort) {
        if (matching.totalHits == 0) {
            return Collections.emptyList();
        }
        Map<String, Long> counts = new HashMap<>();
        for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
            FixedBitSet bits = matching.bitSets[leafIdx];
            if (bits == null) {
                continue;
            }
            LeafReaderContext leafCtx = matching.leaves.get(leafIdx);
            int maxDoc = leafCtx.reader().maxDoc();
            for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                int globalDoc = leafCtx.docBase + doc;
                IPEDSource atomicSource;
                int sourceLuceneId;
                if (ctx.singleSourceMode) {
                    atomicSource = ctx.targetSources.get(0);
                    sourceLuceneId = globalDoc;
                } else {
                    atomicSource = (IPEDSource) ctx.multiSource.getAtomicSource(globalDoc);
                    sourceLuceneId = globalDoc - ctx.multiSource.getBaseLuceneId(atomicSource);
                }
                int itemId = atomicSource.getId(sourceLuceneId);
                IBookmarks bookmarks = atomicSource.getBookmarks();
                List<String> names = bookmarks.getBookmarkList(itemId);
                if (names != null) {
                    for (String name : names) {
                        counts.merge(name, 1L, Long::sum);
                    }
                }
            }
        }
        return sortAndLimitStringBuckets(counts, false, false, sort, limit);
    }

    private static List<FacetBucketJSON> computeSelectedFacet(TargetSearchContext ctx, MatchingDocsBitSets matching,
            int limit, String sort) {
        if (matching.totalHits == 0) {
            return Collections.emptyList();
        }
        long selectedCount = 0;
        long unselectedCount = 0;
        for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
            FixedBitSet bits = matching.bitSets[leafIdx];
            if (bits == null) {
                continue;
            }
            LeafReaderContext leafCtx = matching.leaves.get(leafIdx);
            int maxDoc = leafCtx.reader().maxDoc();
            for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                int globalDoc = leafCtx.docBase + doc;
                IPEDSource atomicSource;
                int sourceLuceneId;
                if (ctx.singleSourceMode) {
                    atomicSource = ctx.targetSources.get(0);
                    sourceLuceneId = globalDoc;
                } else {
                    atomicSource = (IPEDSource) ctx.multiSource.getAtomicSource(globalDoc);
                    sourceLuceneId = globalDoc - ctx.multiSource.getBaseLuceneId(atomicSource);
                }
                int itemId = atomicSource.getId(sourceLuceneId);
                if (atomicSource.getBookmarks().isChecked(itemId)) {
                    selectedCount++;
                } else {
                    unselectedCount++;
                }
            }
        }
        List<FacetBucketJSON> buckets = new ArrayList<>(2);
        if (selectedCount > 0) {
            buckets.add(new FacetBucketJSON(Boolean.TRUE, selectedCount));
        }
        if (unselectedCount > 0) {
            buckets.add(new FacetBucketJSON(Boolean.FALSE, unselectedCount));
        }
        if ("count".equals(sort)) {
            buckets.sort((a, b) -> Long.compare(b.getCount(), a.getCount()));
        } else {
            buckets.sort(Comparator.comparing(b -> String.valueOf(b.getValue())));
        }
        return buckets.size() > limit ? buckets.subList(0, limit) : buckets;
    }

    private static List<FacetBucketJSON> computeStringFacet(MatchingDocsBitSets matching, FieldSchemaInfo info,
            String sort, int limit) throws IOException {
        Map<String, Long> counts = new HashMap<>();
        boolean isDate = "date".equals(info.type);
        boolean isCategory = BasicProps.CATEGORY.equals(info.name);
        boolean isMoney = MetadataSearch.MONEY_FIELD.equals(info.name);
        String dvField = info.docValuesFieldName;

        for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
            FixedBitSet bits = matching.bitSets[leafIdx];
            if (bits == null) {
                continue;
            }
            LeafReader reader = matching.leaves.get(leafIdx).reader();
            int maxDoc = reader.maxDoc();

            if (info.docValuesType == DocValuesType.SORTED) {
                SortedDocValues sdv = reader.getSortedDocValues(dvField);
                if (sdv == null) {
                    continue;
                }
                int valueCount = sdv.getValueCount();
                if (valueCount <= 0) {
                    continue;
                }
                int[] leafCounts = new int[valueCount];
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (sdv.advanceExact(doc)) {
                        int ord = sdv.ordValue();
                        if (ord >= 0 && ord < valueCount) {
                            leafCounts[ord]++;
                        }
                    }
                }
                for (int ord = 0; ord < valueCount; ord++) {
                    if (leafCounts[ord] > 0) {
                        BytesRef ref = sdv.lookupOrd(ord);
                        String val = ref.utf8ToString();
                        if (isDate && val.isEmpty()) {
                            continue;
                        }
                        counts.merge(val, (long) leafCounts[ord], Long::sum);
                    }
                }
            } else {
                SortedSetDocValues ssdv = reader.getSortedSetDocValues(dvField);
                if (ssdv == null) {
                    continue;
                }
                int valueCount = (int) ssdv.getValueCount();
                if (valueCount <= 0) {
                    continue;
                }
                int[] leafCounts = new int[valueCount];
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (ssdv.advanceExact(doc)) {
                        int cnt = ssdv.docValueCount();
                        long prevOrd = -1;
                        for (int i = 0; i < cnt; i++) {
                            long ord = ssdv.nextOrd();
                            if (ord != prevOrd && ord >= 0 && ord < valueCount) {
                                leafCounts[(int) ord]++;
                            }
                            prevOrd = ord;
                        }
                    }
                }
                for (int ord = 0; ord < valueCount; ord++) {
                    if (leafCounts[ord] > 0) {
                        BytesRef ref = ssdv.lookupOrd(ord);
                        String val = ref.utf8ToString();
                        if (isDate && val.isEmpty()) {
                            continue;
                        }
                        counts.merge(val, (long) leafCounts[ord], Long::sum);
                    }
                }
            }
        }

        return sortAndLimitStringBuckets(counts, isCategory, isMoney, sort, limit);
    }

    private static List<FacetBucketJSON> sortAndLimitStringBuckets(Map<String, Long> counts, boolean isCategory,
            boolean isMoney, String sort, int limit) {
        List<FacetBucketJSON> buckets = new ArrayList<>(counts.size());
        CategoryLocalization catLoc = isCategory ? CategoryLocalization.getInstance() : null;
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            String rawVal = e.getKey();
            String label = null;
            if (catLoc != null) {
                String localized = catLoc.getLocalizedCategory(rawVal);
                if (localized != null && !localized.equals(rawVal)) {
                    label = localized;
                }
            }
            buckets.add(new FacetBucketJSON(rawVal, label, e.getValue()));
        }

        if ("value".equals(sort)) {
            if (isMoney) {
                buckets.sort((a, b) -> {
                    int cmp = Long.compare(MoneyCount.parseMoneyRank(String.valueOf(b.getValue())),
                            MoneyCount.parseMoneyRank(String.valueOf(a.getValue())));
                    return cmp != 0 ? cmp : String.valueOf(a.getValue()).compareTo(String.valueOf(b.getValue()));
                });
            } else {
                buckets.sort(Comparator.comparing(b -> String.valueOf(b.getValue())));
            }
        } else {
            buckets.sort((a, b) -> {
                int cmp = Long.compare(b.getCount(), a.getCount());
                return cmp != 0 ? cmp : String.valueOf(a.getValue()).compareTo(String.valueOf(b.getValue()));
            });
        }

        return buckets.size() > limit ? buckets.subList(0, limit) : buckets;
    }

    private static List<FacetBucketJSON> computeNumericDiscrete(MatchingDocsBitSets matching, FieldSchemaInfo info,
            String sort, int limit) throws IOException {
        boolean isFloat = "float".equals(info.type);
        boolean isDouble = "double".equals(info.type);
        boolean isFloating = isFloat || isDouble;
        String dvField = info.docValuesFieldName;

        List<FacetBucketJSON> buckets;
        if (isFloating) {
            Map<Double, Long> counts = new HashMap<>();
            for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                FixedBitSet bits = matching.bitSets[leafIdx];
                if (bits == null) {
                    continue;
                }
                LeafReader reader = matching.leaves.get(leafIdx).reader();
                int maxDoc = reader.maxDoc();
                if (info.docValuesType == DocValuesType.NUMERIC) {
                    NumericDocValues ndv = reader.getNumericDocValues(dvField);
                    if (ndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (ndv.advanceExact(doc)) {
                            double val = MetadataSearch.decodeSingleNumeric(ndv.longValue(), isFloat, isDouble);
                            counts.merge(val, 1L, Long::sum);
                        }
                    }
                } else {
                    SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                    if (sndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (sndv.advanceExact(doc)) {
                            int cnt = sndv.docValueCount();
                            double prevVal = Double.NaN;
                            boolean hasPrev = false;
                            for (int i = 0; i < cnt; i++) {
                                double val = MetadataSearch.decodeSortedNumeric(sndv.nextValue(), isFloat, isDouble);
                                if (!hasPrev || Double.compare(val, prevVal) != 0) {
                                    counts.merge(val, 1L, Long::sum);
                                    prevVal = val;
                                    hasPrev = true;
                                }
                            }
                        }
                    }
                }
            }
            buckets = new ArrayList<>(counts.size());
            for (Map.Entry<Double, Long> e : counts.entrySet()) {
                buckets.add(new FacetBucketJSON(e.getKey(), e.getValue()));
            }
            if ("value".equals(sort)) {
                buckets.sort((a, b) -> Double.compare(((Number) a.getValue()).doubleValue(),
                        ((Number) b.getValue()).doubleValue()));
            } else {
                buckets.sort((a, b) -> {
                    int cmp = Long.compare(b.getCount(), a.getCount());
                    return cmp != 0 ? cmp
                            : Double.compare(((Number) a.getValue()).doubleValue(),
                                    ((Number) b.getValue()).doubleValue());
                });
            }
        } else {
            Map<Long, Long> counts = new HashMap<>();
            for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                FixedBitSet bits = matching.bitSets[leafIdx];
                if (bits == null) {
                    continue;
                }
                LeafReader reader = matching.leaves.get(leafIdx).reader();
                int maxDoc = reader.maxDoc();
                if (info.docValuesType == DocValuesType.NUMERIC) {
                    NumericDocValues ndv = reader.getNumericDocValues(dvField);
                    if (ndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (ndv.advanceExact(doc)) {
                            counts.merge(ndv.longValue(), 1L, Long::sum);
                        }
                    }
                } else {
                    SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                    if (sndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (sndv.advanceExact(doc)) {
                            int cnt = sndv.docValueCount();
                            long prevVal = 0;
                            for (int i = 0; i < cnt; i++) {
                                long val = sndv.nextValue();
                                if (i == 0 || val != prevVal) {
                                    counts.merge(val, 1L, Long::sum);
                                    prevVal = val;
                                }
                            }
                        }
                    }
                }
            }
            buckets = new ArrayList<>(counts.size());
            for (Map.Entry<Long, Long> e : counts.entrySet()) {
                buckets.add(new FacetBucketJSON(e.getKey(), e.getValue()));
            }
            if ("value".equals(sort)) {
                buckets.sort((a, b) -> Long.compare(((Number) a.getValue()).longValue(),
                        ((Number) b.getValue()).longValue()));
            } else {
                buckets.sort((a, b) -> {
                    int cmp = Long.compare(b.getCount(), a.getCount());
                    return cmp != 0 ? cmp
                            : Long.compare(((Number) a.getValue()).longValue(), ((Number) b.getValue()).longValue());
                });
            }
        }

        return buckets.size() > limit ? buckets.subList(0, limit) : buckets;
    }

    private static List<FacetBucketJSON> computeNumericAutoScale(MatchingDocsBitSets matching, FieldSchemaInfo info,
            boolean logScale, String sort, int limit) throws IOException {
        boolean isFloat = "float".equals(info.type);
        boolean isDouble = "double".equals(info.type);
        boolean isInteger = !isFloat && !isDouble;
        String dvField = info.docValuesFieldName;

        long[] binCounts;
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        double interval = 1.0;
        long[] actualMin = null;
        long[] actualMax = null;
        boolean hasNegInf = false;
        boolean hasPosInf = false;
        boolean hasNaN = false;

        if (logScale) {
            binCounts = new long[MetadataSearch.LOG_SCALE_BINS];
            for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                FixedBitSet bits = matching.bitSets[leafIdx];
                if (bits == null) {
                    continue;
                }
                LeafReader reader = matching.leaves.get(leafIdx).reader();
                int maxDoc = reader.maxDoc();
                if (info.docValuesType == DocValuesType.NUMERIC) {
                    NumericDocValues ndv = reader.getNumericDocValues(dvField);
                    if (ndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (ndv.advanceExact(doc)) {
                            double val = MetadataSearch.decodeSingleNumeric(ndv.longValue(), isFloat, isDouble);
                            binCounts[MetadataSearch.computeLogBin(val)]++;
                        }
                    }
                } else {
                    SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                    if (sndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (sndv.advanceExact(doc)) {
                            int cnt = sndv.docValueCount();
                            int prevOrd = -1;
                            for (int i = 0; i < cnt; i++) {
                                double val = MetadataSearch.decodeSortedNumeric(sndv.nextValue(), isFloat, isDouble);
                                int ord = MetadataSearch.computeLogBin(val);
                                if (ord != prevOrd) {
                                    binCounts[ord]++;
                                    prevOrd = ord;
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Pass 1: find finite min/max
            for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                FixedBitSet bits = matching.bitSets[leafIdx];
                if (bits == null) {
                    continue;
                }
                LeafReader reader = matching.leaves.get(leafIdx).reader();
                int maxDoc = reader.maxDoc();
                if (info.docValuesType == DocValuesType.NUMERIC) {
                    NumericDocValues ndv = reader.getNumericDocValues(dvField);
                    if (ndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (ndv.advanceExact(doc)) {
                            double val = MetadataSearch.decodeSingleNumeric(ndv.longValue(), isFloat, isDouble);
                            if (Double.isFinite(val)) {
                                if (val < min)
                                    min = val;
                                if (val > max)
                                    max = val;
                            }
                        }
                    }
                } else {
                    SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                    if (sndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (sndv.advanceExact(doc)) {
                            int cnt = sndv.docValueCount();
                            for (int i = 0; i < cnt; i++) {
                                double val = MetadataSearch.decodeSortedNumeric(sndv.nextValue(), isFloat, isDouble);
                                if (Double.isFinite(val)) {
                                    if (val < min)
                                        min = val;
                                    if (val > max)
                                        max = val;
                                }
                            }
                        }
                    }
                }
            }

            binCounts = new long[MetadataSearch.LINEAR_SCALE_BINS];
            interval = min >= max ? 1.0 : (max - min) / MetadataSearch.LINEAR_SCALE_BINS;
            long[] rangeMin = null;
            long[] rangeMax = null;
            if (isInteger && min <= max) {
                long[][] ranges = MetadataSearch.computeIntegerLinearRanges(min, interval, binCounts.length);
                rangeMin = ranges[0];
                rangeMax = ranges[1];
                actualMin = new long[binCounts.length];
                actualMax = new long[binCounts.length];
                Arrays.fill(actualMin, Long.MAX_VALUE);
                Arrays.fill(actualMax, Long.MIN_VALUE);
            }

            // Pass 2: assign bins
            for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                FixedBitSet bits = matching.bitSets[leafIdx];
                if (bits == null) {
                    continue;
                }
                LeafReader reader = matching.leaves.get(leafIdx).reader();
                int maxDoc = reader.maxDoc();
                if (info.docValuesType == DocValuesType.NUMERIC) {
                    NumericDocValues ndv = reader.getNumericDocValues(dvField);
                    if (ndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (ndv.advanceExact(doc)) {
                            double val = MetadataSearch.decodeSingleNumeric(ndv.longValue(), isFloat, isDouble);
                            if (val == Double.NEGATIVE_INFINITY)
                                hasNegInf = true;
                            else if (val == Double.POSITIVE_INFINITY)
                                hasPosInf = true;
                            else if (Double.isNaN(val))
                                hasNaN = true;
                            int ord = MetadataSearch.computeLinearBin(val, min, max, interval, isInteger, rangeMin,
                                    rangeMax);
                            if (isInteger && actualMin != null) {
                                long lval = (long) val;
                                if (lval < actualMin[ord])
                                    actualMin[ord] = lval;
                                if (lval > actualMax[ord])
                                    actualMax[ord] = lval;
                            }
                            binCounts[ord]++;
                        }
                    }
                } else {
                    SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                    if (sndv == null) {
                        continue;
                    }
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                        if (sndv.advanceExact(doc)) {
                            int cnt = sndv.docValueCount();
                            int prevOrd = -1;
                            for (int i = 0; i < cnt; i++) {
                                double val = MetadataSearch.decodeSortedNumeric(sndv.nextValue(), isFloat, isDouble);
                                if (val == Double.NEGATIVE_INFINITY)
                                    hasNegInf = true;
                                else if (val == Double.POSITIVE_INFINITY)
                                    hasPosInf = true;
                                else if (Double.isNaN(val))
                                    hasNaN = true;
                                int ord = MetadataSearch.computeLinearBin(val, min, max, interval, isInteger, rangeMin,
                                        rangeMax);
                                if (isInteger && actualMin != null) {
                                    long lval = (long) val;
                                    if (lval < actualMin[ord])
                                        actualMin[ord] = lval;
                                    if (lval > actualMax[ord])
                                        actualMax[ord] = lval;
                                }
                                if (ord != prevOrd) {
                                    binCounts[ord]++;
                                    prevOrd = ord;
                                }
                            }
                        }
                    }
                }
            }
        }

        List<FacetBucketJSON> buckets = new ArrayList<>();
        for (int ord = 0; ord < binCounts.length; ord++) {
            if (binCounts[ord] <= 0) {
                continue;
            }
            Object minBound;
            Object maxBound;
            if (logScale) {
                double[] bounds = MetadataSearch.computeLogBinBounds(ord);
                if (isInteger && Double.isFinite(bounds[0]) && Double.isFinite(bounds[1])) {
                    minBound = (long) bounds[0];
                    maxBound = (long) bounds[1];
                } else {
                    minBound = bounds[0];
                    maxBound = bounds[1];
                }
            } else if (actualMin != null) {
                minBound = actualMin[ord];
                maxBound = actualMax[ord];
            } else {
                double start = min + ord * interval;
                double end = min + (ord + 1) * interval;
                if (ord == 0 && hasNegInf) {
                    start = Double.NEGATIVE_INFINITY;
                    if (min >= max)
                        end = start;
                } else if (ord == MetadataSearch.LINEAR_SCALE_BINS - 1 && hasNaN) {
                    end = Double.NaN;
                    if (min >= max)
                        start = end;
                } else if (ord == MetadataSearch.LINEAR_SCALE_BINS - 1 && hasPosInf) {
                    end = Double.POSITIVE_INFINITY;
                    if (min >= max)
                        start = end;
                }
                minBound = start;
                maxBound = end;
            }
            String valueStr = minBound.equals(maxBound) ? String.valueOf(minBound) : (minBound + " to " + maxBound);
            buckets.add(new FacetBucketJSON(valueStr, null, binCounts[ord], minBound, maxBound));
        }

        if ("count".equals(sort)) {
            buckets.sort((a, b) -> Long.compare(b.getCount(), a.getCount()));
        }
        return buckets.size() > limit ? buckets.subList(0, limit) : buckets;
    }

    private static List<FacetBucketJSON> computeNumericRanges(MatchingDocsBitSets matching, FieldSchemaInfo info,
            List<FacetRangeJSON> ranges, String sort, int limit) throws IOException {
        boolean isFloat = "float".equals(info.type);
        boolean isDouble = "double".equals(info.type);
        String dvField = info.docValuesFieldName;

        int numRanges = ranges.size();
        double[] mins = new double[numRanges];
        double[] maxs = new double[numRanges];
        boolean[] hasMin = new boolean[numRanges];
        boolean[] hasMax = new boolean[numRanges];
        boolean[] incMin = new boolean[numRanges];
        boolean[] incMax = new boolean[numRanges];
        long[] counts = new long[numRanges];

        for (int i = 0; i < numRanges; i++) {
            FacetRangeJSON r = ranges.get(i);
            if (r == null) {
                throw new BadRequestException("Range entry at index " + i + " cannot be null");
            }
            hasMin[i] = r.getMin() != null;
            hasMax[i] = r.getMax() != null;
            if (hasMin[i]) {
                mins[i] = parseDoubleBound(r.getMin(), info.name);
            }
            if (hasMax[i]) {
                maxs[i] = parseDoubleBound(r.getMax(), info.name);
            }
            incMin[i] = r.getIncludeMin() != null ? r.getIncludeMin() : true;
            incMax[i] = r.getIncludeMax() != null ? r.getIncludeMax() : false;
        }

        boolean[] matchedDocRanges = new boolean[numRanges];
        for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
            FixedBitSet bits = matching.bitSets[leafIdx];
            if (bits == null) {
                continue;
            }
            LeafReader reader = matching.leaves.get(leafIdx).reader();
            int maxDoc = reader.maxDoc();
            if (info.docValuesType == DocValuesType.NUMERIC) {
                NumericDocValues ndv = reader.getNumericDocValues(dvField);
                if (ndv == null) {
                    continue;
                }
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (ndv.advanceExact(doc)) {
                        double val = MetadataSearch.decodeSingleNumeric(ndv.longValue(), isFloat, isDouble);
                        for (int r = 0; r < numRanges; r++) {
                            if (matchesNumericRange(val, hasMin[r], mins[r], incMin[r], hasMax[r], maxs[r], incMax[r])) {
                                counts[r]++;
                            }
                        }
                    }
                }
            } else {
                SortedNumericDocValues sndv = reader.getSortedNumericDocValues(dvField);
                if (sndv == null) {
                    continue;
                }
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (sndv.advanceExact(doc)) {
                        Arrays.fill(matchedDocRanges, false);
                        int cnt = sndv.docValueCount();
                        for (int i = 0; i < cnt; i++) {
                            double val = MetadataSearch.decodeSortedNumeric(sndv.nextValue(), isFloat, isDouble);
                            for (int r = 0; r < numRanges; r++) {
                                if (!matchedDocRanges[r] && matchesNumericRange(val, hasMin[r], mins[r], incMin[r],
                                        hasMax[r], maxs[r], incMax[r])) {
                                    matchedDocRanges[r] = true;
                                    counts[r]++;
                                }
                            }
                        }
                    }
                }
            }
        }

        return buildRangeBuckets(ranges, counts, sort, limit);
    }

    private static List<FacetBucketJSON> computeStringRanges(MatchingDocsBitSets matching, FieldSchemaInfo info,
            List<FacetRangeJSON> ranges, String sort, int limit) throws IOException {
        boolean isDate = "date".equals(info.type);
        String dvField = info.docValuesFieldName;
        int numRanges = ranges.size();
        String[] mins = new String[numRanges];
        String[] maxs = new String[numRanges];
        boolean[] incMin = new boolean[numRanges];
        boolean[] incMax = new boolean[numRanges];
        long[] counts = new long[numRanges];

        for (int i = 0; i < numRanges; i++) {
            FacetRangeJSON r = ranges.get(i);
            if (r == null) {
                throw new BadRequestException("Range entry at index " + i + " cannot be null");
            }
            mins[i] = r.getMin() != null ? r.getMin().toString() : null;
            maxs[i] = r.getMax() != null ? r.getMax().toString() : null;
            incMin[i] = r.getIncludeMin() != null ? r.getIncludeMin() : true;
            incMax[i] = r.getIncludeMax() != null ? r.getIncludeMax() : false;
        }

        boolean[] matchedDocRanges = new boolean[numRanges];
        for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
            FixedBitSet bits = matching.bitSets[leafIdx];
            if (bits == null) {
                continue;
            }
            LeafReader reader = matching.leaves.get(leafIdx).reader();
            int maxDoc = reader.maxDoc();
            if (info.docValuesType == DocValuesType.SORTED) {
                SortedDocValues sdv = reader.getSortedDocValues(dvField);
                if (sdv == null) {
                    continue;
                }
                int valueCount = sdv.getValueCount();
                if (valueCount <= 0) {
                    continue;
                }
                int[] leafCounts = new int[valueCount];
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (sdv.advanceExact(doc)) {
                        int ord = sdv.ordValue();
                        if (ord >= 0 && ord < valueCount) {
                            leafCounts[ord]++;
                        }
                    }
                }
                for (int ord = 0; ord < valueCount; ord++) {
                    if (leafCounts[ord] > 0) {
                        String val = sdv.lookupOrd(ord).utf8ToString();
                        if (isDate && val.isEmpty()) {
                            continue;
                        }
                        for (int r = 0; r < numRanges; r++) {
                            if (matchesStringRange(val, mins[r], incMin[r], maxs[r], incMax[r])) {
                                counts[r] += leafCounts[ord];
                            }
                        }
                    }
                }
            } else {
                SortedSetDocValues ssdv = reader.getSortedSetDocValues(dvField);
                if (ssdv == null) {
                    continue;
                }
                for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc, maxDoc)) {
                    if (ssdv.advanceExact(doc)) {
                        Arrays.fill(matchedDocRanges, false);
                        int cnt = ssdv.docValueCount();
                        for (int i = 0; i < cnt; i++) {
                            long ord = ssdv.nextOrd();
                            String val = ssdv.lookupOrd(ord).utf8ToString();
                            if (isDate && val.isEmpty()) {
                                continue;
                            }
                            for (int r = 0; r < numRanges; r++) {
                                if (!matchedDocRanges[r]
                                        && matchesStringRange(val, mins[r], incMin[r], maxs[r], incMax[r])) {
                                    matchedDocRanges[r] = true;
                                    counts[r]++;
                                }
                            }
                        }
                    }
                }
            }
        }

        return buildRangeBuckets(ranges, counts, sort, limit);
    }

    private static List<FacetBucketJSON> buildEmptyRangeBuckets(List<FacetRangeJSON> ranges) {
        return buildRangeBuckets(ranges, new long[ranges.size()], null, ranges.size());
    }

    private static List<FacetBucketJSON> buildRangeBuckets(List<FacetRangeJSON> ranges, long[] counts, String sort,
            int limit) {
        List<FacetBucketJSON> buckets = new ArrayList<>(ranges.size());
        for (int i = 0; i < ranges.size(); i++) {
            FacetRangeJSON r = ranges.get(i);
            boolean incMin = r.getIncludeMin() != null ? r.getIncludeMin() : true;
            boolean incMax = r.getIncludeMax() != null ? r.getIncludeMax() : false;
            String defaultValue = formatRangeDescriptor(r.getMin(), r.getMax(), incMin, incMax);
            String label = (r.getLabel() != null && !r.getLabel().isBlank()) ? r.getLabel() : null;
            String value = label != null ? label : defaultValue;
            buckets.add(new FacetBucketJSON(value, label, counts[i], r.getMin(), r.getMax()));
        }
        if ("count".equals(sort)) {
            buckets.sort((a, b) -> Long.compare(b.getCount(), a.getCount()));
        }
        return buckets.size() > limit ? buckets.subList(0, limit) : buckets;
    }

    private static String formatRangeDescriptor(Object min, Object max, boolean incMin, boolean incMax) {
        String leftBracket = incMin ? "[" : "(";
        String rightBracket = incMax ? "]" : ")";
        String minStr = min != null ? min.toString() : "*";
        String maxStr = max != null ? max.toString() : "*";
        return leftBracket + minStr + ", " + maxStr + rightBracket;
    }

    private static boolean matchesNumericRange(double val, boolean hasMin, double min, boolean incMin, boolean hasMax,
            double max, boolean incMax) {
        if (Double.isNaN(val)) {
            return false;
        }
        if (hasMin) {
            if (incMin ? val < min : val <= min) {
                return false;
            }
        }
        if (hasMax) {
            if (incMax ? val > max : val >= max) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesStringRange(String val, String min, boolean incMin, String max, boolean incMax) {
        if (min != null) {
            int cmp = val.compareTo(min);
            if (incMin ? cmp < 0 : cmp <= 0) {
                return false;
            }
        }
        if (max != null) {
            int cmp = val.compareTo(max);
            if (incMax ? cmp > 0 : cmp >= 0) {
                return false;
            }
        }
        return true;
    }

    private static double parseDoubleBound(Object raw, String fieldName) {
        if (raw instanceof Number) {
            return ((Number) raw).doubleValue();
        }
        try {
            return Double.parseDouble(raw.toString().trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(
                    "Invalid numeric range bound '" + raw + "' for numeric field '" + fieldName + "'");
        }
    }

    private static int nextBit(FixedBitSet bits, int currentDoc, int maxDoc) {
        int next = currentDoc + 1;
        return next < maxDoc ? bits.nextSetBit(next) : DocIdSetIterator.NO_MORE_DOCS;
    }
}
