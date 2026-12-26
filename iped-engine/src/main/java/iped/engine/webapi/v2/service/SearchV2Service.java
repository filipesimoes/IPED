package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;

import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.FieldDoc;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.ScoreMode;
import org.apache.lucene.search.SimpleCollector;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.SortedNumericSortField;
import org.apache.lucene.search.SortedSetSortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TotalHits;
import org.apache.lucene.util.FixedBitSet;

import iped.data.IIPEDSource;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.search.QueryBuilder;
import iped.engine.search.SegmentRestrictedQuery;
import iped.engine.webapi.Main;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.model.SearchFilterJSON;
import iped.engine.webapi.v2.model.SearchV2Request;
import iped.engine.webapi.v2.model.SearchV2Response;
import iped.engine.webapi.v2.service.CursorCodec.DecodedCursor;
import iped.engine.webapi.v2.service.FieldProjector.ProjectionTarget;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.properties.BasicProps;

/**
 * High-performance top-K search service for {@code POST /v2/search}.
 * Uses Lucene {@code search}/{@code searchAfter} with cursor pagination, never materializing all hits.
 */
public final class SearchV2Service {

    public static final int DEFAULT_LIMIT = 50;

    private SearchV2Service() {
    }

    public static SearchV2Response execute(SearchV2Request request)
            throws IOException, ParseException, QueryNodeException {
        SearchV2Request req = request != null ? request : new SearchV2Request();

        int maxLimit = Main.getSecurityConfig().getMaxSearchLimit();
        int limit = req.getLimit() != null ? req.getLimit() : DEFAULT_LIMIT;
        if (limit < 1 || limit > maxLimit) {
            throw new BadRequestException("Parameter 'limit' must be between 1 and " + maxLimit);
        }

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            TargetSearchContext ctx = resolveTargetContext(req.getSources());
            if (ctx == null) {
                return new SearchV2Response(0L, TotalHits.Relation.EQUAL_TO.name(), Collections.emptyList(), null);
            }

            // 3. Build Sort specification and determine scoring requirement
            SortPlan sortPlan = buildSortPlan(req.getSort(), ctx.schema);
            boolean effectiveIncludeScore = req.getIncludeScore() != null
                    ? req.getIncludeScore()
                    : sortPlan.sortsByScore;
            boolean includeTotal = req.getIncludeTotal() == null || req.getIncludeTotal();
            boolean includeBookmarks = Boolean.TRUE.equals(req.getIncludeBookmarks());

            // 4. Decode and validate cursor if provided
            String queryText = req.getQuery() != null ? req.getQuery() : "";
            int contextHash = CursorCodec.computeContextHash(ctx.resolvedSourceIds, queryText, req.getFilters(),
                    req.getSort());
            DecodedCursor decodedCursor = null;
            if (req.getCursor() != null && !req.getCursor().isBlank()) {
                decodedCursor = CursorCodec.decode(req.getCursor(), ctx.generation, contextHash);
                if (sortPlan.sort != null && !(decodedCursor.scoreDoc instanceof FieldDoc)) {
                    throw new BadRequestException("Cursor is incompatible with requested sort");
                }
            }

            // 5. Build final Lucene query
            Query finalQuery = buildFinalQuery(ctx, queryText, req.getFilters());

            return executePlannedSearch(ctx, finalQuery, limit, sortPlan, effectiveIncludeScore, includeTotal,
                    includeBookmarks, req.getFields(), contextHash, decodedCursor);
        } finally {
            readLock.unlock();
        }
    }

    /**
     * Resolves target sources, schema, and single/multi-source execution mode.
     * Caller MUST hold {@link Sources#readLock()}.
     *
     * @return context, or {@code null} if no sources are loaded.
     */
    public static TargetSearchContext resolveTargetContext(List<String> requestedSources) {
        long generation = Sources.getGeneration();
        IPEDMultiSource multiSource = Sources.multiSource;
        if (multiSource == null || multiSource.getAtomicSources().isEmpty()) {
            return null;
        }
        List<String> resolvedSourceIds = resolveSourceIds(requestedSources);
        List<IPEDSource> targetSources = new ArrayList<>(resolvedSourceIds.size());
        for (String srcId : resolvedSourceIds) {
            targetSources.add(Sources.getIPEDSource(srcId));
        }
        boolean singleSourceMode = targetSources.size() == 1;
        boolean subsetMultiMode = !singleSourceMode
                && targetSources.size() < multiSource.getAtomicSources().size();
        IIPEDSource targetCase = singleSourceMode ? targetSources.get(0) : multiSource;
        Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(targetSources);
        return new TargetSearchContext(generation, multiSource, resolvedSourceIds, targetSources, targetCase,
                singleSourceMode, subsetMultiMode, schema);
    }

    /**
     * Executes a pre-built Lucene base query with cursor pagination and field projection.
     * Caller MUST hold {@link Sources#readLock()}.
     */
    public static SearchV2Response executeBaseQuery(TargetSearchContext ctx, Query baseQuery, String cursorContextKey,
            Integer limitParam, String cursor, List<String> sortSpecs, List<String> fields, boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        int maxLimit = Main.getSecurityConfig().getMaxSearchLimit();
        int limit = limitParam != null ? limitParam : DEFAULT_LIMIT;
        if (limit < 1 || limit > maxLimit) {
            throw new BadRequestException("Parameter 'limit' must be between 1 and " + maxLimit);
        }

        SortPlan sortPlan = buildSortPlan(sortSpecs, ctx.schema);
        int contextHash = CursorCodec.computeContextHash(ctx.resolvedSourceIds,
                cursorContextKey != null ? cursorContextKey : "", null, sortSpecs);
        DecodedCursor decodedCursor = null;
        if (cursor != null && !cursor.isBlank()) {
            decodedCursor = CursorCodec.decode(cursor, ctx.generation, contextHash);
            if (sortPlan.sort != null && !(decodedCursor.scoreDoc instanceof FieldDoc)) {
                throw new BadRequestException("Cursor is incompatible with requested sort");
            }
        }

        Query finalQuery = buildFinalQuery(ctx, baseQuery, null);
        return executePlannedSearch(ctx, finalQuery, limit, sortPlan, sortPlan.sortsByScore, true, includeBookmarks,
                fields, contextHash, decodedCursor);
    }

    private static SearchV2Response executePlannedSearch(TargetSearchContext ctx, Query finalQuery, int limit,
            SortPlan sortPlan, boolean effectiveIncludeScore, boolean includeTotal, boolean includeBookmarks,
            List<String> fields, int contextHash, DecodedCursor decodedCursor) throws IOException {
        IndexSearcher searcher = ctx.targetCase.getSearcher();
        int fetchSize = limit + 1;
        TopDocs topDocs = executeTopK(searcher, finalQuery, fetchSize, sortPlan.sort,
                decodedCursor != null ? decodedCursor.scoreDoc : null, effectiveIncludeScore);

        ScoreDoc[] scoreDocs = topDocs.scoreDocs;
        boolean hasMore = scoreDocs.length > limit;
        int pageCount = Math.min(limit, scoreDocs.length);

        long totalValue;
        String totalRelation;
        boolean hasExactTotal;
        if (includeTotal) {
            if (decodedCursor != null && decodedCursor.hasExactTotal) {
                totalValue = decodedCursor.exactTotal;
                totalRelation = TotalHits.Relation.EQUAL_TO.name();
                hasExactTotal = true;
            } else if (topDocs.totalHits.relation() == TotalHits.Relation.EQUAL_TO) {
                totalValue = topDocs.totalHits.value();
                totalRelation = TotalHits.Relation.EQUAL_TO.name();
                hasExactTotal = true;
            } else {
                totalValue = searcher.count(finalQuery);
                totalRelation = TotalHits.Relation.EQUAL_TO.name();
                hasExactTotal = true;
            }
        } else {
            totalValue = topDocs.totalHits.value();
            totalRelation = topDocs.totalHits.relation().name();
            hasExactTotal = topDocs.totalHits.relation() == TotalHits.Relation.EQUAL_TO;
        }

        List<ProjectionTarget> targets = new ArrayList<>(pageCount);
        for (int i = 0; i < pageCount; i++) {
            ScoreDoc sd = scoreDocs[i];
            IPEDSource atomicSource;
            String sourceIdStr;
            int sourceLuceneId;
            if (ctx.singleSourceMode) {
                atomicSource = ctx.targetSources.get(0);
                sourceIdStr = ctx.resolvedSourceIds.get(0);
                sourceLuceneId = sd.doc;
            } else {
                atomicSource = (IPEDSource) ctx.multiSource.getAtomicSource(sd.doc);
                sourceIdStr = Sources.sourceIntToString.get(atomicSource.getSourceId());
                sourceLuceneId = sd.doc - ctx.multiSource.getBaseLuceneId(atomicSource);
            }
            int itemId = atomicSource.getId(sourceLuceneId);
            Float scoreVal = effectiveIncludeScore ? sd.score : null;
            targets.add(new ProjectionTarget(i, sourceIdStr, atomicSource, itemId, sourceLuceneId, scoreVal));
        }

        List<HitV2JSON> hits = FieldProjector.project(targets, fields, includeBookmarks, ctx.schema);

        String nextCursor = null;
        if (hasMore && pageCount > 0) {
            ScoreDoc lastDoc = scoreDocs[pageCount - 1];
            nextCursor = CursorCodec.encode(ctx.generation, contextHash, hasExactTotal, totalValue, lastDoc);
        }

        return new SearchV2Response(totalValue, totalRelation, hits, nextCursor);
    }

    /**
     * Collects per-segment {@link FixedBitSet}s of all matching documents in a single non-scoring pass.
     */
    public static MatchingDocsBitSets collectMatchingBitSets(IndexSearcher searcher, Query finalQuery)
            throws IOException {
        List<LeafReaderContext> leaves = searcher.getIndexReader().leaves();
        FixedBitSet[] bitSets = new FixedBitSet[leaves.size()];
        long[] total = new long[1];

        searcher.search(finalQuery, new SimpleCollector() {
            private FixedBitSet currentBits;

            @Override
            protected void doSetNextReader(LeafReaderContext context) {
                FixedBitSet bits = new FixedBitSet(context.reader().maxDoc());
                bitSets[context.ord] = bits;
                currentBits = bits;
            }

            @Override
            public void collect(int doc) {
                currentBits.set(doc);
                total[0]++;
            }

            @Override
            public ScoreMode scoreMode() {
                return ScoreMode.COMPLETE_NO_SCORES;
            }
        });

        return new MatchingDocsBitSets(leaves, bitSets, total[0]);
    }

    public static Query buildFinalQuery(TargetSearchContext ctx, String queryText, List<SearchFilterJSON> filters)
            throws ParseException, QueryNodeException {
        Query parsed = null;
        if (queryText != null && !queryText.isBlank()) {
            QueryBuilder qb = new QueryBuilder(ctx.targetCase, true);
            parsed = qb.getQuery(queryText);
        }
        return buildFinalQuery(ctx, parsed, filters);
    }

    public static Query buildFinalQuery(TargetSearchContext ctx, Query baseQuery, List<SearchFilterJSON> filters)
            throws ParseException, QueryNodeException {
        BooleanQuery.Builder builder = new BooleanQuery.Builder();

        if (baseQuery != null) {
            builder.add(baseQuery, BooleanClause.Occur.MUST);
        }

        // Always restrict to parent item docs (prevent content fragment leakage) and exclude treeNodes
        builder.add(QueryBuilder.getMatchAllItemsQuery(), BooleanClause.Occur.FILTER);
        builder.add(new TermQuery(new Term(BasicProps.TREENODE, "true")), BooleanClause.Occur.MUST_NOT);

        if (filters != null) {
            for (SearchFilterJSON filter : filters) {
                Query filterQuery = FilterQueryBuilder.build(filter, ctx.targetCase, ctx.schema);
                builder.add(filterQuery, BooleanClause.Occur.FILTER);
            }
        }

        Query combined = builder.build();

        if (ctx.subsetMultiMode) {
            Set<Object> allowedKeys = new HashSet<>();
            for (IPEDSource src : ctx.targetSources) {
                allowedKeys.addAll(SegmentRestrictedQuery.getSegmentKeys(src.getReader()));
            }
            return new SegmentRestrictedQuery(combined, allowedKeys);
        }
        return combined;
    }

    private static TopDocs executeTopK(IndexSearcher searcher, Query query, int fetchSize, Sort sort, ScoreDoc after,
            boolean doDocScores) throws IOException {
        if (sort == null) {
            if (after != null) {
                return searcher.searchAfter(after, query, fetchSize);
            }
            return searcher.search(query, fetchSize);
        }
        if (after != null) {
            return searcher.searchAfter((FieldDoc) after, query, fetchSize, sort, doDocScores);
        }
        return searcher.search(query, fetchSize, sort, doDocScores);
    }

    private static SortPlan buildSortPlan(List<String> sortSpecs, Map<String, FieldSchemaInfo> schema) {
        if (sortSpecs == null || sortSpecs.isEmpty()) {
            // Default: relevance score + doc tie-breaker (using FieldDoc-free ScoreDoc path)
            return new SortPlan(null, true);
        }

        List<SortField> sortFields = new ArrayList<>(sortSpecs.size() + 1);
        boolean sortsByScore = false;
        boolean hasDocTieBreaker = false;

        for (String raw : sortSpecs) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String spec = raw.trim();
            boolean reverse = false;
            if (spec.startsWith("-")) {
                reverse = true;
                spec = spec.substring(1).trim();
            } else if (spec.startsWith("+")) {
                spec = spec.substring(1).trim();
            }
            if (spec.isEmpty()) {
                throw new BadRequestException("Invalid empty sort field specification: '" + raw + "'");
            }

            if ("score".equalsIgnoreCase(spec)) {
                // FIELD_SCORE is descending by default in Lucene; reverse=true would flip to ascending.
                // Convention: "score" or "-score" = highest score first; "+score" = lowest score first.
                boolean ascending = raw.trim().startsWith("+");
                sortFields.add(ascending ? new SortField(null, SortField.Type.SCORE, true) : SortField.FIELD_SCORE);
                sortsByScore = true;
                continue;
            }
            if ("doc".equalsIgnoreCase(spec)) {
                sortFields.add(reverse ? new SortField(null, SortField.Type.DOC, true) : SortField.FIELD_DOC);
                hasDocTieBreaker = true;
                continue;
            }

            String canonical = SchemaInspector.canonicalFieldName(spec);
            FieldSchemaInfo info = schema.get(canonical);
            if (info == null) {
                throw new BadRequestException("Unknown sort field: '" + spec + "'");
            }
            if (!info.hasDocValues || info.docValuesType == DocValuesType.NONE
                    || info.docValuesType == DocValuesType.BINARY) {
                throw new BadRequestException("Field '" + spec + "' does not have sortable DocValues");
            }

            sortFields.add(createSortField(info, reverse));
        }

        if (sortFields.isEmpty()) {
            return new SortPlan(null, true);
        }
        if (!hasDocTieBreaker) {
            sortFields.add(SortField.FIELD_DOC);
        }
        return new SortPlan(new Sort(sortFields.toArray(new SortField[0])), sortsByScore);
    }

    private static SortField createSortField(FieldSchemaInfo info, boolean reverse) {
        String dvField = info.docValuesFieldName;
        return switch (info.docValuesType) {
            case NUMERIC -> new SortField(dvField, numericSortType(info.type), reverse);
            case SORTED_NUMERIC -> new SortedNumericSortField(dvField, numericSortType(info.type), reverse);
            case SORTED -> new SortField(dvField, SortField.Type.STRING, reverse);
            case SORTED_SET -> new SortedSetSortField(dvField, reverse);
            default -> throw new BadRequestException("Field '" + info.name + "' has unsupported DocValuesType for sorting: "
                    + info.docValuesType);
        };
    }

    private static SortField.Type numericSortType(String type) {
        return switch (type) {
            case "int" -> SortField.Type.INT;
            case "float" -> SortField.Type.FLOAT;
            case "double" -> SortField.Type.DOUBLE;
            default -> SortField.Type.LONG;
        };
    }

    private static List<String> resolveSourceIds(List<String> requestedSources) {
        if (requestedSources == null || requestedSources.isEmpty()) {
            return Sources.getLoadedSourceIds();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String id : requestedSources) {
            if (id != null && !id.isBlank()) {
                // Validate existence immediately (throws 404 if unknown)
                Sources.getIPEDSource(id);
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            return Sources.getLoadedSourceIds();
        }
        return new ArrayList<>(unique);
    }

    public static final class TargetSearchContext {
        public final long generation;
        public final IPEDMultiSource multiSource;
        public final List<String> resolvedSourceIds;
        public final List<IPEDSource> targetSources;
        public final IIPEDSource targetCase;
        public final boolean singleSourceMode;
        public final boolean subsetMultiMode;
        public final Map<String, FieldSchemaInfo> schema;

        TargetSearchContext(long generation, IPEDMultiSource multiSource, List<String> resolvedSourceIds,
                List<IPEDSource> targetSources, IIPEDSource targetCase, boolean singleSourceMode,
                boolean subsetMultiMode, Map<String, FieldSchemaInfo> schema) {
            this.generation = generation;
            this.multiSource = multiSource;
            this.resolvedSourceIds = resolvedSourceIds;
            this.targetSources = targetSources;
            this.targetCase = targetCase;
            this.singleSourceMode = singleSourceMode;
            this.subsetMultiMode = subsetMultiMode;
            this.schema = schema;
        }
    }

    public static final class MatchingDocsBitSets {
        public final List<LeafReaderContext> leaves;
        public final FixedBitSet[] bitSets;
        public final long totalHits;

        MatchingDocsBitSets(List<LeafReaderContext> leaves, FixedBitSet[] bitSets, long totalHits) {
            this.leaves = leaves;
            this.bitSets = bitSets;
            this.totalHits = totalHits;
        }
    }

    private static final class SortPlan {
        final Sort sort;
        final boolean sortsByScore;

        SortPlan(Sort sort, boolean sortsByScore) {
            this.sort = sort;
            this.sortsByScore = sortsByScore;
        }
    }
}
