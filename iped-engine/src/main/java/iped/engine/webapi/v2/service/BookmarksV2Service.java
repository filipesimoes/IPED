package iped.engine.webapi.v2.service;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.NotFoundException;

import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.Query;
import org.apache.lucene.util.FixedBitSet;

import iped.data.IBookmarks;
import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.BookmarkApplyQueryV2Request;
import iped.engine.webapi.v2.model.BookmarkCommentV2Request;
import iped.engine.webapi.v2.model.BookmarkCreateV2Request;
import iped.engine.webapi.v2.model.BookmarkInfoV2JSON;
import iped.engine.webapi.v2.model.BookmarkItemsV2Request;
import iped.engine.webapi.v2.model.BookmarkMutationV2Response;
import iped.engine.webapi.v2.model.BookmarksListV2Response;
import iped.engine.webapi.v2.model.DocRefJSON;
import iped.engine.webapi.v2.service.SearchV2Service.MatchingDocsBitSets;
import iped.engine.webapi.v2.service.SearchV2Service.TargetSearchContext;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

/**
 * Full CRUD and bulk query-application service for Bookmarks v2 ({@code /v2/bookmarks}).
 */
public final class BookmarksV2Service {

    private static final Object BOOKMARKS_LOCK = new Object();

    private BookmarksV2Service() {
    }

    public static BookmarksListV2Response listBookmarks() {
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (Sources.multiSource == null || Sources.multiSource.getAtomicSources().isEmpty()) {
                return new BookmarksListV2Response(0, 0L, Collections.emptyList());
            }

            synchronized (BOOKMARKS_LOCK) {
                List<String> sourceIds = Sources.getLoadedSourceIds();
                long totalSelected = 0L;
                Set<String> sortedNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                for (String srcId : sourceIds) {
                    IPEDSource src = Sources.getIPEDSource(srcId);
                    IBookmarks bm = src.getBookmarks();
                    totalSelected += bm.getTotalChecked();
                    sortedNames.addAll(bm.getBookmarkMap().values());
                }

                List<BookmarkInfoV2JSON> result = new ArrayList<>(sortedNames.size());
                for (String name : sortedNames) {
                    result.add(buildBookmarkInfoLocked(name, sourceIds));
                }
                return new BookmarksListV2Response(result.size(), totalSelected, result);
            }
        } finally {
            readLock.unlock();
        }
    }

    public static BookmarkInfoV2JSON createBookmark(String rawName, BookmarkCreateV2Request request) {
        String name = validateBookmarkName(rawName);
        Color parsedColor = (request != null && request.getColor() != null && !request.getColor().isBlank())
                ? parseHexColor(request.getColor())
                : null;
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(
                    request != null ? request.getSources() : null);
            if (ctx == null) {
                throw new NotFoundException("No sources loaded");
            }

            synchronized (BOOKMARKS_LOCK) {
                for (IPEDSource src : ctx.targetSources) {
                    IBookmarks bm = src.getBookmarks();
                    int bmId = bm.getBookmarkId(name);
                    if (bmId == -1) {
                        bmId = bm.newBookmark(name);
                    }
                    if (request != null && request.getComment() != null) {
                        bm.setBookmarkComment(bmId, request.getComment());
                    }
                    if (parsedColor != null) {
                        bm.setBookmarkColor(bmId, parsedColor);
                    }
                    if (request != null && request.getInReport() != null) {
                        bm.setInReport(bmId, request.getInReport());
                    }
                }
                Sources.multiSource.getMultiBookmarks().saveState(true);
                return buildBookmarkInfoLocked(name, Sources.getLoadedSourceIds());
            }
        } finally {
            readLock.unlock();
        }
    }

    public static void deleteBookmark(String rawName) {
        String name = validateBookmarkName(rawName);
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (Sources.multiSource == null || Sources.multiSource.getAtomicSources().isEmpty()) {
                throw new NotFoundException("Bookmark '" + name + "' not found");
            }
            synchronized (BOOKMARKS_LOCK) {
                boolean found = false;
                for (String srcId : Sources.getLoadedSourceIds()) {
                    IPEDSource src = Sources.getIPEDSource(srcId);
                    IBookmarks bm = src.getBookmarks();
                    int bmId = bm.getBookmarkId(name);
                    if (bmId != -1) {
                        bm.delBookmark(bmId);
                        found = true;
                    }
                }
                if (!found) {
                    throw new NotFoundException("Bookmark '" + name + "' not found");
                }
                Sources.multiSource.getMultiBookmarks().saveState(true);
            }
        } finally {
            readLock.unlock();
        }
    }

    public static BookmarkInfoV2JSON updateComment(String rawName, BookmarkCommentV2Request request) {
        String name = validateBookmarkName(rawName);
        if (request == null) {
            throw new BadRequestException("Request body is required");
        }
        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (Sources.multiSource == null || Sources.multiSource.getAtomicSources().isEmpty()) {
                throw new NotFoundException("Bookmark '" + name + "' not found");
            }
            synchronized (BOOKMARKS_LOCK) {
                List<String> sourceIds = Sources.getLoadedSourceIds();
                boolean found = false;
                for (String srcId : sourceIds) {
                    IPEDSource src = Sources.getIPEDSource(srcId);
                    IBookmarks bm = src.getBookmarks();
                    int bmId = bm.getBookmarkId(name);
                    if (bmId != -1) {
                        bm.setBookmarkComment(bmId, request.getComment());
                        found = true;
                    }
                }
                if (!found) {
                    throw new NotFoundException("Bookmark '" + name + "' not found");
                }
                Sources.multiSource.getMultiBookmarks().saveState(true);
                return buildBookmarkInfoLocked(name, sourceIds);
            }
        } finally {
            readLock.unlock();
        }
    }

    public static BookmarkMutationV2Response mutateItems(String rawName, BookmarkItemsV2Request request) {
        String name = validateBookmarkName(rawName);
        if (request == null) {
            throw new BadRequestException("Request body is required");
        }
        String action = validateAction(request.getAction());
        List<DocRefJSON> docs = request.getDocs();
        if (docs == null) {
            throw new BadRequestException("Field 'docs' is required");
        }

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (Sources.multiSource == null || Sources.multiSource.getAtomicSources().isEmpty()) {
                throw new NotFoundException("No sources loaded");
            }

            // Group valid doc IDs per source, validating each referenced source exists
            Map<IPEDSource, List<Integer>> idsBySource = new LinkedHashMap<>();
            long matched = 0L;
            for (DocRefJSON ref : docs) {
                if (ref == null || ref.getSource() == null || ref.getSource().isBlank()) {
                    throw new BadRequestException("Each doc entry must specify a non-empty 'source'");
                }
                IPEDSource src = Sources.getIPEDSource(ref.getSource().trim());
                if (RelationV2Service.resolveLuceneIdOrMinusOne(src, ref.getId()) >= 0) {
                    idsBySource.computeIfAbsent(src, k -> new ArrayList<>()).add(ref.getId());
                    matched++;
                }
            }

            synchronized (BOOKMARKS_LOCK) {
                return applyMutationLocked(name, action, matched, idsBySource);
            }
        } finally {
            readLock.unlock();
        }
    }

    public static BookmarkMutationV2Response applyQuery(String rawName, BookmarkApplyQueryV2Request request)
            throws IOException, ParseException, QueryNodeException {
        String name = validateBookmarkName(rawName);
        BookmarkApplyQueryV2Request req = request != null ? request : new BookmarkApplyQueryV2Request();
        String action = validateAction(req.getAction());

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            TargetSearchContext ctx = SearchV2Service.resolveTargetContext(req.getSources());
            if (ctx == null) {
                return new BookmarkMutationV2Response(name, action, 0L, 0L, 0L, Collections.emptyMap());
            }

            String queryText = req.getQuery() != null ? req.getQuery() : "";
            Query finalQuery = SearchV2Service.buildFinalQuery(ctx, queryText, req.getFilters());
            MatchingDocsBitSets matching = SearchV2Service.collectMatchingBitSets(ctx.targetCase.getSearcher(),
                    finalQuery);

            Map<IPEDSource, List<Integer>> idsBySource = new LinkedHashMap<>();
            if (matching.totalHits > 0) {
                for (int leafIdx = 0; leafIdx < matching.leaves.size(); leafIdx++) {
                    FixedBitSet bits = matching.bitSets[leafIdx];
                    if (bits == null) {
                        continue;
                    }
                    LeafReaderContext leafCtx = matching.leaves.get(leafIdx);
                    int maxDoc = leafCtx.reader().maxDoc();
                    for (int doc = bits.nextSetBit(0); doc != DocIdSetIterator.NO_MORE_DOCS; doc = nextBit(bits, doc,
                            maxDoc)) {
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
                        idsBySource.computeIfAbsent(atomicSource, k -> new ArrayList<>()).add(itemId);
                    }
                }
            }

            synchronized (BOOKMARKS_LOCK) {
                return applyMutationLocked(name, action, matching.totalHits, idsBySource);
            }
        } finally {
            readLock.unlock();
        }
    }

    private static BookmarkMutationV2Response applyMutationLocked(String name, String action, long matched,
            Map<IPEDSource, List<Integer>> idsBySource) {
        long modified = 0L;
        boolean stateChanged = false;
        boolean isAdd = "add".equals(action);

        for (Map.Entry<IPEDSource, List<Integer>> entry : idsBySource.entrySet()) {
            List<Integer> ids = entry.getValue();
            if (ids.isEmpty()) {
                continue;
            }
            IBookmarks bm = entry.getKey().getBookmarks();
            int bmId = bm.getBookmarkId(name);
            if (isAdd) {
                if (bmId == -1) {
                    bmId = bm.newBookmark(name);
                    stateChanged = true;
                }
                int before = bm.getBookmarkCount(bmId);
                bm.addBookmark(ids, bmId);
                int after = bm.getBookmarkCount(bmId);
                int delta = Math.max(0, after - before);
                modified += delta;
                if (delta > 0) {
                    stateChanged = true;
                }
            } else {
                if (bmId == -1) {
                    continue;
                }
                int before = bm.getBookmarkCount(bmId);
                bm.removeBookmark(ids, bmId);
                int after = bm.getBookmarkCount(bmId);
                int delta = Math.max(0, before - after);
                modified += delta;
                if (delta > 0) {
                    stateChanged = true;
                }
            }
        }

        if (stateChanged) {
            Sources.multiSource.getMultiBookmarks().saveState(true);
        }

        List<String> allSources = Sources.getLoadedSourceIds();
        BookmarkInfoV2JSON info = buildBookmarkInfoLocked(name, allSources);
        return new BookmarkMutationV2Response(name, action, matched, modified, info.getCount(),
                info.getCountsBySource());
    }

    private static BookmarkInfoV2JSON buildBookmarkInfoLocked(String name, List<String> sourceIds) {
        long totalCount = 0L;
        Map<String, Integer> countsBySource = new LinkedHashMap<>();
        String comment = null;
        boolean inReport = false;
        String colorHex = null;

        for (String srcId : sourceIds) {
            IPEDSource src = Sources.getIPEDSource(srcId);
            IBookmarks bm = src.getBookmarks();
            int bmId = bm.getBookmarkId(name);
            if (bmId == -1) {
                continue;
            }
            int cnt = bm.getBookmarkCount(bmId);
            countsBySource.put(srcId, cnt);
            totalCount += cnt;
            if (comment == null) {
                String c = bm.getBookmarkComment(bmId);
                if (c != null) {
                    comment = c;
                }
            }
            if (bm.isInReport(bmId)) {
                inReport = true;
            }
            if (colorHex == null) {
                Color col = bm.getBookmarkColor(bmId);
                if (col != null) {
                    colorHex = String.format("#%02X%02X%02X", col.getRed(), col.getGreen(), col.getBlue());
                }
            }
        }

        return new BookmarkInfoV2JSON(name, totalCount, countsBySource, comment, inReport, colorHex);
    }

    private static Color parseHexColor(String rawColor) {
        String trimmed = rawColor.trim();
        String hex = trimmed.startsWith("#") ? trimmed.substring(1) : trimmed;
        if (hex.length() != 6) {
            throw new BadRequestException("Invalid color '" + rawColor + "'. Expected hex format '#RRGGBB'");
        }
        try {
            int rgb = Integer.parseInt(hex, 16);
            return new Color(rgb);
        } catch (NumberFormatException e) {
            throw new BadRequestException("Invalid color '" + rawColor + "'. Expected hex format '#RRGGBB'");
        }
    }

    private static String validateBookmarkName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BadRequestException("Bookmark name must not be empty");
        }
        return rawName.trim();
    }

    private static String validateAction(String rawAction) {
        if (rawAction == null || rawAction.isBlank()) {
            throw new BadRequestException("Parameter 'action' is required ('add' or 'remove')");
        }
        String normalized = rawAction.trim().toLowerCase(Locale.ROOT);
        if (!"add".equals(normalized) && !"remove".equals(normalized)) {
            throw new BadRequestException("Invalid action '" + rawAction + "'. Expected 'add' or 'remove'");
        }
        return normalized;
    }

    private static int nextBit(FixedBitSet bits, int currentDoc, int maxDoc) {
        int next = currentDoc + 1;
        return next < maxDoc ? bits.nextSetBit(next) : DocIdSetIterator.NO_MORE_DOCS;
    }
}
