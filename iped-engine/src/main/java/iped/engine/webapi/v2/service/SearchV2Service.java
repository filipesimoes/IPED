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
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.FieldDoc;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.SortedNumericSortField;
import org.apache.lucene.search.SortedSetSortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.TotalHits;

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
            long generation = Sources.getGeneration();
            IPEDMultiSource multiSource = Sources.multiSource;
            if (multiSource == null || multiSource.getAtomicSources().isEmpty()) {
                return new SearchV2Response(0L, TotalHits.Relation.EQUAL_TO.name(), Collections.emptyList(), null);
            }

            // 1. Resolve target sources
            List<String> resolvedSourceIds = resolveSourceIds(req.getSources());
            List<IPEDSource> targetSources = new ArrayList<>(resolvedSourceIds.size());
            for (String srcId : resolvedSourceIds) {
                targetSources.add(Sources.getIPEDSource(srcId));
            }

            boolean singleSourceMode = targetSources.size() == 1;
            boolean subsetMultiMode = !singleSourceMode
                    && targetSources.size() < multiSource.getAtomicSources().size();
            IIPEDSource targetCase = singleSourceMode ? targetSources.get(0) : multiSource;

            // 2. Inspect schema across target sources
            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(targetSources);

            // 3. Build Sort specification and determine scoring requirement
            SortPlan sortPlan = buildSortPlan(req.getSort(), schema);
            boolean effectiveIncludeScore = req.getIncludeScore() != null
                    ? req.getIncludeScore()
                    : sortPlan.sortsByScore;
            boolean includeTotal = req.getIncludeTotal() == null || req.getIncludeTotal();
            boolean includeBookmarks = Boolean.TRUE.equals(req.getIncludeBookmarks());

            // 4. Decode and validate cursor if provided
            String queryText = req.getQuery() != null ? req.getQuery() : "";
            int contextHash = CursorCodec.computeContextHash(resolvedSourceIds, queryText, req.getFilters(),
                    req.getSort());
            DecodedCursor decodedCursor = null;
            if (req.getCursor() != null && !req.getCursor().isBlank()) {
                decodedCursor = CursorCodec.decode(req.getCursor(), generation, contextHash);
                if (sortPlan.sort != null && !(decodedCursor.scoreDoc instanceof FieldDoc)) {
                    throw new BadRequestException("Cursor is incompatible with requested sort");
                }
            }

            // 5. Build final Lucene query
            Query finalQuery = buildFinalQuery(targetCase, targetSources, subsetMultiMode, queryText,
                    req.getFilters(), schema);

            // 6. Execute top-(limit + 1) search or searchAfter
            IndexSearcher searcher = targetCase.getSearcher();
            int fetchSize = limit + 1;
            TopDocs topDocs = executeTopK(searcher, finalQuery, fetchSize, sortPlan.sort,
                    decodedCursor != null ? decodedCursor.scoreDoc : null, effectiveIncludeScore);

            ScoreDoc[] scoreDocs = topDocs.scoreDocs;
            boolean hasMore = scoreDocs.length > limit;
            int pageCount = Math.min(limit, scoreDocs.length);

            // 7. Resolve total hits (carry over exact total from cursor when available)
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

            // 8. Build projection targets
            List<ProjectionTarget> targets = new ArrayList<>(pageCount);
            for (int i = 0; i < pageCount; i++) {
                ScoreDoc sd = scoreDocs[i];
                IPEDSource atomicSource;
                String sourceIdStr;
                int sourceLuceneId;
                if (singleSourceMode) {
                    atomicSource = targetSources.get(0);
                    sourceIdStr = resolvedSourceIds.get(0);
                    sourceLuceneId = sd.doc;
                } else {
                    atomicSource = (IPEDSource) multiSource.getAtomicSource(sd.doc);
                    sourceIdStr = Sources.sourceIntToString.get(atomicSource.getSourceId());
                    sourceLuceneId = sd.doc - multiSource.getBaseLuceneId(atomicSource);
                }
                int itemId = atomicSource.getId(sourceLuceneId);
                Float scoreVal = effectiveIncludeScore ? sd.score : null;
                targets.add(new ProjectionTarget(i, sourceIdStr, atomicSource, itemId, sourceLuceneId, scoreVal));
            }

            List<HitV2JSON> hits = FieldProjector.project(targets, req.getFields(), includeBookmarks, schema);

            // 9. Encode nextCursor if more results exist
            String nextCursor = null;
            if (hasMore && pageCount > 0) {
                ScoreDoc lastDoc = scoreDocs[pageCount - 1];
                nextCursor = CursorCodec.encode(generation, contextHash, hasExactTotal, totalValue, lastDoc);
            }

            return new SearchV2Response(totalValue, totalRelation, hits, nextCursor);
        } finally {
            readLock.unlock();
        }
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

    private static Query buildFinalQuery(IIPEDSource targetCase, List<IPEDSource> targetSources,
            boolean subsetMultiMode, String queryText, List<SearchFilterJSON> filters,
            Map<String, FieldSchemaInfo> schema) throws ParseException, QueryNodeException {

        BooleanQuery.Builder builder = new BooleanQuery.Builder();

        if (queryText != null && !queryText.isBlank()) {
            QueryBuilder qb = new QueryBuilder(targetCase, true);
            Query parsed = qb.getQuery(queryText);
            builder.add(parsed, BooleanClause.Occur.MUST);
        }

        // Always restrict to parent item docs (prevent content fragment leakage) and exclude treeNodes
        builder.add(QueryBuilder.getMatchAllItemsQuery(), BooleanClause.Occur.FILTER);
        builder.add(new TermQuery(new Term(BasicProps.TREENODE, "true")), BooleanClause.Occur.MUST_NOT);

        if (filters != null) {
            for (SearchFilterJSON filter : filters) {
                Query filterQuery = FilterQueryBuilder.build(filter, targetCase, schema);
                builder.add(filterQuery, BooleanClause.Occur.FILTER);
            }
        }

        Query combined = builder.build();

        if (subsetMultiMode) {
            Set<Object> allowedKeys = new HashSet<>();
            for (IPEDSource src : targetSources) {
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

    private static final class SortPlan {
        final Sort sort;
        final boolean sortsByScore;

        SortPlan(Sort sort, boolean sortsByScore) {
            this.sort = sort;
            this.sortsByScore = sortsByScore;
        }
    }
}
