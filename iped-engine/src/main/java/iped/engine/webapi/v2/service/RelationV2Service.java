package iped.engine.webapi.v2.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.ws.rs.NotFoundException;

import org.apache.commons.lang3.StringUtils;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.index.FieldInfo;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.index.ReaderUtil;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.index.StoredFieldVisitor;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TotalHits;
import org.apache.lucene.util.BytesRef;

import iped.engine.data.IPEDSource;
import iped.engine.search.QueryBuilder;
import iped.engine.search.SegmentRestrictedQuery;
import iped.engine.task.HashTask;
import iped.engine.task.jumplist.JumpListTask;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.AncestorsV2Response;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.model.ParentDocV2Response;
import iped.engine.webapi.v2.model.SearchV2Response;
import iped.engine.webapi.v2.service.FieldProjector.ProjectionTarget;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.engine.webapi.v2.service.SearchV2Service.TargetSearchContext;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;
import iped.parsers.ares.AresParser;
import iped.parsers.emule.KnownMetParser;
import iped.parsers.shareaza.ShareazaLibraryDatParser;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

/**
 * Relational navigation and link discovery service for {@code /v2/sources/{s}/docs/{id}/...}.
 */
public final class RelationV2Service {

    private static final Logger LOGGER = Logger.getLogger(RelationV2Service.class.getName());

    private static final Set<String> REFERENCING_STORED_FIELDS = Set.of(
            ExtraProperties.LINKED_ITEMS,
            ExtraProperties.SHARED_HASHES,
            BasicProps.CONTENTTYPE,
            ExtraProperties.UFED_JUMP_TARGETS,
            ExtraProperties.UFED_FILE_ID);

    private static final Set<String> REFERENCED_BY_STORED_FIELDS = Set.of(
            HashTask.HASH.MD5.toString(),
            HashTask.HASH.SHA1.toString(),
            HashTask.HASH.SHA256.toString(),
            HashTask.HASH.EDONKEY.toString(),
            BasicProps.HASH,
            BasicProps.TRACK_ID,
            JumpListTask.JUMPLIST_PROGRAM_APP_IDS,
            ExtraProperties.UFED_ID);

    private RelationV2Service() {
    }

    public static ParentDocV2Response getParent(String sourceID, int id, List<String> fields, boolean includeBookmarks)
            throws IOException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource src = Sources.getIPEDSource(sourceID);
            int luceneId = resolveLuceneIdOrThrow(src, sourceID, id);

            Integer parentId = readParentIdDocValue(src, luceneId);
            if (parentId == null) {
                return new ParentDocV2Response(sourceID, id, null, null);
            }

            int parentLuceneId = resolveLuceneIdOrMinusOne(src, parentId);
            if (parentLuceneId < 0) {
                return new ParentDocV2Response(sourceID, id, parentId, null);
            }

            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(Collections.singletonList(src));
            ProjectionTarget target = new ProjectionTarget(0, sourceID, src, parentId, parentLuceneId, null);
            List<HitV2JSON> hits = FieldProjector.project(Collections.singletonList(target), fields, includeBookmarks,
                    schema);
            HitV2JSON parentHit = hits.isEmpty() ? null : hits.get(0);
            return new ParentDocV2Response(sourceID, id, parentId, parentHit);
        } finally {
            readLock.unlock();
        }
    }

    public static AncestorsV2Response getAncestors(String sourceID, int id, List<String> fields,
            boolean includeBookmarks) throws IOException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource src = Sources.getIPEDSource(sourceID);
            int startLuceneId = resolveLuceneIdOrThrow(src, sourceID, id);

            // Walk PARENTID DocValues bottom-up [immediateParent, ..., root]
            List<Integer> ancestorIds = new ArrayList<>();
            LinkedHashSet<Integer> visited = new LinkedHashSet<>();
            visited.add(id);

            Integer currParentId = readParentIdDocValue(src, startLuceneId);
            int lastKnownLuceneId = startLuceneId;
            boolean hitMissingIntermediate = false;

            while (currParentId != null && visited.add(currParentId)) {
                int parentLuceneId = resolveLuceneIdOrMinusOne(src, currParentId);
                if (parentLuceneId < 0) {
                    hitMissingIntermediate = true;
                    break;
                }
                ancestorIds.add(currParentId);
                lastKnownLuceneId = parentLuceneId;
                currParentId = readParentIdDocValue(src, parentLuceneId);
            }

            // Partial report fallback: inspect PARENTIDs DocValue on the last resolved node
            if (hitMissingIntermediate) {
                String parentIdsStr = readSortedDocValue(src, lastKnownLuceneId, BasicProps.PARENTIDs);
                if (StringUtils.isNotBlank(parentIdsStr)) {
                    List<Integer> remaining = new ArrayList<>();
                    for (String token : parentIdsStr.trim().split("\\s+")) {
                        try {
                            int parsed = Integer.parseInt(token);
                            if (visited.add(parsed) && resolveLuceneIdOrMinusOne(src, parsed) >= 0) {
                                remaining.add(parsed);
                            }
                        } catch (NumberFormatException ignored) {
                            // Ignore malformed tokens
                        }
                    }
                    // Order remaining ancestors bottom-up by following their PARENTID pointers
                    ancestorIds.addAll(orderBottomUp(src, remaining));
                }
            }

            if (ancestorIds.isEmpty()) {
                return new AncestorsV2Response(sourceID, id, Collections.emptyList());
            }

            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(Collections.singletonList(src));
            List<ProjectionTarget> targets = new ArrayList<>(ancestorIds.size());
            for (int i = 0; i < ancestorIds.size(); i++) {
                int ancId = ancestorIds.get(i);
                int ancLuceneId = src.getLuceneId(ancId);
                targets.add(new ProjectionTarget(i, sourceID, src, ancId, ancLuceneId, null));
            }
            List<HitV2JSON> hits = FieldProjector.project(targets, fields, includeBookmarks, schema);
            return new AncestorsV2Response(sourceID, id, hits);
        } finally {
            readLock.unlock();
        }
    }

    public static SearchV2Response getChildren(String sourceID, int id, Integer limit, String cursor,
            List<String> sortSpecs, List<String> fields, boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource src = Sources.getIPEDSource(sourceID);
            resolveLuceneIdOrThrow(src, sourceID, id);

            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(Collections.singletonList(sourceID));
            if (ctx == null) {
                return emptySearchResponse();
            }
            List<String> effectiveSort = (sortSpecs == null || sortSpecs.isEmpty())
                    ? Collections.singletonList("+" + BasicProps.ID)
                    : sortSpecs;
            Query baseQuery = IntPoint.newExactQuery(BasicProps.PARENTID, id);
            String contextKey = "children:" + sourceID + ":" + id;
            return SearchV2Service.executeBaseQuery(ctx, baseQuery, contextKey, limit, cursor, effectiveSort, fields,
                    includeBookmarks);
        } finally {
            readLock.unlock();
        }
    }

    public static SearchV2Response getDuplicates(String sourceID, int id, List<String> requestedSources, Integer limit,
            String cursor, List<String> sortSpecs, List<String> fields, boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource originSource = Sources.getIPEDSource(sourceID);
            int luceneId = resolveLuceneIdOrThrow(originSource, sourceID, id);

            String hash = readSortedDocValue(originSource, luceneId, BasicProps.HASH);
            if (StringUtils.isBlank(hash)) {
                return emptySearchResponse();
            }

            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(requestedSources);
            if (ctx == null) {
                return emptySearchResponse();
            }

            BooleanQuery.Builder qb = new BooleanQuery.Builder();
            qb.add(new TermQuery(new Term(BasicProps.HASH, hash.trim().toLowerCase(Locale.ROOT))), Occur.MUST);
            addSelfExclusion(qb, ctx, originSource, id);

            List<String> effectiveSort = (sortSpecs == null || sortSpecs.isEmpty())
                    ? Collections.singletonList("+" + BasicProps.ID)
                    : sortSpecs;
            String contextKey = "duplicates:" + sourceID + ":" + id + ":" + hash;
            return SearchV2Service.executeBaseQuery(ctx, qb.build(), contextKey, limit, cursor, effectiveSort, fields,
                    includeBookmarks);
        } finally {
            readLock.unlock();
        }
    }

    public static SearchV2Response getReferences(String sourceID, int id, List<String> requestedSources, Integer limit,
            String cursor, List<String> sortSpecs, List<String> fields, boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource originSource = Sources.getIPEDSource(sourceID);
            int luceneId = resolveLuceneIdOrThrow(originSource, sourceID, id);

            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(requestedSources);
            if (ctx == null) {
                return emptySearchResponse();
            }

            Map<String, List<String>> meta = readSelectiveStoredFields(originSource, luceneId,
                    REFERENCING_STORED_FIELDS);

            BooleanQuery.Builder positive = new BooleanQuery.Builder();
            int positiveCount = 0;

            // 1. linkedItems queries
            List<String> linkedItems = meta.get(ExtraProperties.LINKED_ITEMS);
            if (linkedItems != null && !linkedItems.isEmpty()) {
                QueryBuilder b = new QueryBuilder(ctx.targetCase);
                for (String q : linkedItems) {
                    if (StringUtils.isNotBlank(q)) {
                        try {
                            positive.add(b.getQuery(q), Occur.SHOULD);
                            positiveCount++;
                        } catch (ParseException | QueryNodeException e) {
                            LOGGER.log(Level.FINE, "Failed to parse linkedItems query '" + q + "'", e);
                        }
                    }
                }
            }

            // 2. sharedHashes (case-insensitive lowercase match against target hash field)
            List<String> sharedHashes = meta.get(ExtraProperties.SHARED_HASHES);
            if (sharedHashes != null && !sharedHashes.isEmpty()) {
                String mediaType = firstValue(meta, BasicProps.CONTENTTYPE);
                String hashField;
                if (KnownMetParser.isKnownMetMimeType(mediaType)) {
                    hashField = HashTask.HASH.EDONKEY.toString();
                } else if (AresParser.ARES_MIME_TYPE.equals(mediaType)) {
                    hashField = HashTask.HASH.SHA1.toString();
                } else if (ShareazaLibraryDatParser.LIBRARY_DAT_MIME_TYPE.equals(mediaType)) {
                    hashField = HashTask.HASH.MD5.toString();
                } else {
                    hashField = BasicProps.HASH;
                }
                List<BytesRef> hashes = new ArrayList<>();
                Set<String> dedup = new LinkedHashSet<>();
                for (String h : sharedHashes) {
                    if (StringUtils.isNotBlank(h)) {
                        String lower = h.trim().toLowerCase(Locale.ROOT);
                        if (dedup.add(lower)) {
                            hashes.add(new BytesRef(lower));
                        }
                    }
                }
                if (!hashes.isEmpty()) {
                    positive.add(new TermInSetQuery(hashField, hashes), Occur.SHOULD);
                    positiveCount++;
                }
            }

            // 3. ufed:jumpTargets (exact case via KeywordAnalyzer)
            List<String> jumpTargets = meta.get(ExtraProperties.UFED_JUMP_TARGETS);
            if (jumpTargets != null) {
                for (String jt : jumpTargets) {
                    if (StringUtils.isNotBlank(jt)) {
                        positive.add(new TermQuery(new Term(ExtraProperties.UFED_ID, jt)), Occur.SHOULD);
                        positiveCount++;
                    }
                }
            }

            // 4. ufed:file_id (exact case via KeywordAnalyzer)
            String fileId = firstValue(meta, ExtraProperties.UFED_FILE_ID);
            if (StringUtils.isNotBlank(fileId)) {
                positive.add(new TermQuery(new Term(ExtraProperties.UFED_ID, fileId)), Occur.SHOULD);
                positiveCount++;
            }

            if (positiveCount == 0) {
                return emptySearchResponse();
            }

            BooleanQuery.Builder finalBase = new BooleanQuery.Builder();
            finalBase.add(positive.build(), Occur.MUST);
            addSelfExclusion(finalBase, ctx, originSource, id);

            List<String> effectiveSort = (sortSpecs == null || sortSpecs.isEmpty())
                    ? Collections.singletonList("+" + BasicProps.ID)
                    : sortSpecs;
            String contextKey = "references:" + sourceID + ":" + id;
            return SearchV2Service.executeBaseQuery(ctx, finalBase.build(), contextKey, limit, cursor, effectiveSort,
                    fields, includeBookmarks);
        } finally {
            readLock.unlock();
        }
    }

    public static SearchV2Response getReferencedBy(String sourceID, int id, List<String> requestedSources,
            Integer limit, String cursor, List<String> sortSpecs, List<String> fields, boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource originSource = Sources.getIPEDSource(sourceID);
            int luceneId = resolveLuceneIdOrThrow(originSource, sourceID, id);

            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(requestedSources);
            if (ctx == null) {
                return emptySearchResponse();
            }

            Map<String, List<String>> meta = readSelectiveStoredFields(originSource, luceneId,
                    REFERENCED_BY_STORED_FIELDS);

            BooleanQuery.Builder positive = new BooleanQuery.Builder();
            QueryBuilder b = new QueryBuilder(ctx.targetCase);
            int positiveCount = 0;

            // 1. hashes -> linkedItems / sharedHashes
            Set<String> hashes = new LinkedHashSet<>();
            addIfNotBlank(hashes, firstValue(meta, HashTask.HASH.MD5.toString()));
            addIfNotBlank(hashes, firstValue(meta, HashTask.HASH.SHA1.toString()));
            addIfNotBlank(hashes, firstValue(meta, HashTask.HASH.SHA256.toString()));
            addIfNotBlank(hashes, firstValue(meta, HashTask.HASH.EDONKEY.toString()));
            addIfNotBlank(hashes, firstValue(meta, BasicProps.HASH));
            if (!hashes.isEmpty()) {
                String joined = String.join(" ", hashes);
                try {
                    positive.add(b.getQuery(ExtraProperties.LINKED_ITEMS + ":(" + joined + ")"), Occur.SHOULD);
                    positiveCount++;
                } catch (ParseException | QueryNodeException e) {
                    LOGGER.log(Level.FINE, "Failed to build linkedItems hash query", e);
                }
                try {
                    positive.add(b.getQuery(ExtraProperties.SHARED_HASHES + ":(" + joined + ")"), Occur.SHOULD);
                    positiveCount++;
                } catch (ParseException | QueryNodeException e) {
                    LOGGER.log(Level.FINE, "Failed to build sharedHashes query", e);
                }
            }

            // 2. trackId
            String trackId = firstValue(meta, BasicProps.TRACK_ID);
            if (StringUtils.isNotBlank(trackId)) {
                String trackIdQuery = QueryBuilder.escape(BasicProps.TRACK_ID + ":" + trackId);
                try {
                    positive.add(b.getQuery(ExtraProperties.LINKED_ITEMS + ":\"" + trackIdQuery + "\""), Occur.SHOULD);
                    positiveCount++;
                } catch (ParseException | QueryNodeException e) {
                    LOGGER.log(Level.FINE, "Failed to build trackId referencedBy query", e);
                }
            }

            // 3. jumpList:ids
            List<String> appIds = meta.get(JumpListTask.JUMPLIST_PROGRAM_APP_IDS);
            if (appIds != null) {
                for (String appId : appIds) {
                    if (StringUtils.isNotBlank(appId)) {
                        String appIdQuery = QueryBuilder.escape(JumpListTask.JUMPLIST_PROGRAM_APP_IDS) + ":" + appId;
                        try {
                            positive.add(b.getQuery(ExtraProperties.LINKED_ITEMS + ":\"" + appIdQuery + "\""),
                                    Occur.SHOULD);
                            positiveCount++;
                        } catch (ParseException | QueryNodeException e) {
                            LOGGER.log(Level.FINE, "Failed to build jumpList referencedBy query", e);
                        }
                    }
                }
            }

            // 4. ufed:id -> ufed:jumpTargets, ufed:file_id, linkedItems
            String ufedId = firstValue(meta, ExtraProperties.UFED_ID);
            if (StringUtils.isNotBlank(ufedId)) {
                positive.add(new TermQuery(new Term(ExtraProperties.UFED_JUMP_TARGETS, ufedId)), Occur.SHOULD);
                positive.add(new TermQuery(new Term(ExtraProperties.UFED_FILE_ID, ufedId)), Occur.SHOULD);
                positiveCount += 2;
                try {
                    positive.add(b.getQuery(ExtraProperties.LINKED_ITEMS + ":\"" + QueryBuilder.escape(ufedId) + "\""),
                            Occur.SHOULD);
                    positiveCount++;
                } catch (ParseException | QueryNodeException e) {
                    LOGGER.log(Level.FINE, "Failed to build ufed:id linkedItems query", e);
                }
            }

            if (positiveCount == 0) {
                return emptySearchResponse();
            }

            BooleanQuery.Builder finalBase = new BooleanQuery.Builder();
            finalBase.add(positive.build(), Occur.MUST);
            addSelfExclusion(finalBase, ctx, originSource, id);

            List<String> effectiveSort = (sortSpecs == null || sortSpecs.isEmpty())
                    ? Collections.singletonList("+" + BasicProps.ID)
                    : sortSpecs;
            String contextKey = "referenced-by:" + sourceID + ":" + id;
            return SearchV2Service.executeBaseQuery(ctx, finalBase.build(), contextKey, limit, cursor, effectiveSort,
                    fields, includeBookmarks);
        } finally {
            readLock.unlock();
        }
    }

    private static void addSelfExclusion(BooleanQuery.Builder qb, TargetSearchContext ctx, IPEDSource originSource,
            int originItemId) {
        if (ctx.singleSourceMode) {
            if (ctx.targetSources.get(0) == originSource) {
                qb.add(IntPoint.newExactQuery(BasicProps.ID, originItemId), Occur.MUST_NOT);
            }
        } else {
            Set<Object> originKeys = SegmentRestrictedQuery.getSegmentKeys(originSource.getReader());
            qb.add(new SegmentRestrictedQuery(IntPoint.newExactQuery(BasicProps.ID, originItemId), originKeys),
                    Occur.MUST_NOT);
        }
    }

    private static List<Integer> orderBottomUp(IPEDSource src, List<Integer> ids) throws IOException {
        if (ids.size() <= 1) {
            return ids;
        }
        // Build child -> parent map among the remaining set
        Map<Integer, Integer> parentOf = new HashMap<>();
        Set<Integer> parentsSet = new LinkedHashSet<>();
        for (int candidate : ids) {
            int luceneId = resolveLuceneIdOrMinusOne(src, candidate);
            if (luceneId >= 0) {
                Integer p = readParentIdDocValue(src, luceneId);
                if (p != null && ids.contains(p)) {
                    parentOf.put(candidate, p);
                    parentsSet.add(p);
                }
            }
        }
        List<Integer> ordered = new ArrayList<>(ids.size());
        Set<Integer> emitted = new LinkedHashSet<>();
        // Start from lowest nodes (those that are not parents of any other node in ids)
        for (int candidate : ids) {
            if (!parentsSet.contains(candidate)) {
                Integer curr = candidate;
                while (curr != null && emitted.add(curr)) {
                    ordered.add(curr);
                    curr = parentOf.get(curr);
                }
            }
        }
        for (int candidate : ids) {
            if (emitted.add(candidate)) {
                ordered.add(candidate);
            }
        }
        return ordered;
    }

    static int resolveLuceneIdOrThrow(IPEDSource src, String sourceID, int itemId) {
        int luceneId = resolveLuceneIdOrMinusOne(src, itemId);
        if (luceneId < 0) {
            throw new NotFoundException("Document " + itemId + " not found in source '" + sourceID + "'");
        }
        return luceneId;
    }

    static int resolveLuceneIdOrMinusOne(IPEDSource src, int itemId) {
        if (itemId < 0 || itemId > src.getLastId()) {
            return -1;
        }
        return src.getLuceneId(itemId);
    }

    private static Integer readParentIdDocValue(IPEDSource src, int luceneId) throws IOException {
        List<LeafReaderContext> leaves = src.getReader().leaves();
        int leafIdx = ReaderUtil.subIndex(luceneId, leaves);
        LeafReaderContext leafCtx = leaves.get(leafIdx);
        NumericDocValues ndv = leafCtx.reader().getNumericDocValues(BasicProps.PARENTID);
        if (ndv == null) {
            return null;
        }
        int segDoc = luceneId - leafCtx.docBase;
        if (!ndv.advanceExact(segDoc)) {
            return null;
        }
        return (int) ndv.longValue();
    }

    private static String readSortedDocValue(IPEDSource src, int luceneId, String field) throws IOException {
        List<LeafReaderContext> leaves = src.getReader().leaves();
        int leafIdx = ReaderUtil.subIndex(luceneId, leaves);
        LeafReaderContext leafCtx = leaves.get(leafIdx);
        SortedDocValues sdv = leafCtx.reader().getSortedDocValues(field);
        if (sdv == null) {
            return null;
        }
        int segDoc = luceneId - leafCtx.docBase;
        if (!sdv.advanceExact(segDoc)) {
            return null;
        }
        BytesRef ref = sdv.lookupOrd(sdv.ordValue());
        return ref != null ? ref.utf8ToString() : null;
    }

    private static Map<String, List<String>> readSelectiveStoredFields(IPEDSource src, int luceneId,
            Set<String> targetFields) throws IOException {
        Map<String, List<String>> values = new HashMap<>();
        src.getReader().storedFields().document(luceneId, new StoredFieldVisitor() {
            @Override
            public Status needsField(FieldInfo fieldInfo) {
                return targetFields.contains(fieldInfo.name) ? Status.YES : Status.NO;
            }

            @Override
            public void stringField(FieldInfo fieldInfo, String value) {
                if (value != null) {
                    values.computeIfAbsent(fieldInfo.name, k -> new ArrayList<>()).add(value);
                }
            }
        });
        return values;
    }

    private static String firstValue(Map<String, List<String>> meta, String field) {
        List<String> list = meta.get(field);
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    private static void addIfNotBlank(Set<String> target, String value) {
        if (StringUtils.isNotBlank(value)) {
            target.add(value.trim());
        }
    }

    private static SearchV2Response emptySearchResponse() {
        return new SearchV2Response(0L, TotalHits.Relation.EQUAL_TO.name(), Collections.emptyList(), null);
    }
}
