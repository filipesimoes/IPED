package iped.engine.webapi.v2;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import iped.data.IBookmarks;
import iped.engine.data.Category;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.localization.CategoryLocalization;
import iped.engine.graph.GraphTask;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.CategoryCountJSON;
import iped.engine.webapi.v2.model.SourceStatsJSON;
import iped.engine.webapi.v2.model.StatsV2Response;

@Api(value = "Stats v2")
@Path("v2/stats")
public class StatsV2Resource {

    private static final String OCR_RESULTS_REL_PATH = "text/ocr-results.db";

    @ApiOperation(value = "Get aggregated statistics and metadata for all loaded cases", response = StatsV2Response.class)
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public StatsV2Response getStats(
            @ApiParam(value = "Maximum number of top leaf categories to return (default 10)") @QueryParam("topCategories") @DefaultValue("10") int topCategoriesLimit) {

        if (topCategoriesLimit < 0) {
            throw new BadRequestException("Parameter 'topCategories' must be >= 0");
        }

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDMultiSource multi = Sources.multiSource;
            if (multi == null || multi.getAtomicSources().isEmpty()) {
                return new StatsV2Response(0, 0L, 0, 0L, Collections.emptyList(), Collections.emptyList());
            }

            List<SourceStatsJSON> sourceStats = new ArrayList<>();
            long totalItems = 0L;
            long totalSelected = 0L;
            Set<String> distinctBookmarks = new TreeSet<>();

            for (IPEDSource src : multi.getAtomicSources()) {
                String sourceId = Sources.sourceIntToString.get(src.getSourceId());
                String path = src.getCaseDir() != null ? src.getCaseDir().toString() : "";
                int items = src.getTotalItems();
                totalItems += items;

                List<String> uuids = src.getEvidenceUUIDs() != null
                        ? new ArrayList<>(src.getEvidenceUUIDs())
                        : Collections.emptyList();

                File moduleDir = src.getModuleDir();
                boolean hasNeo4j = moduleDir != null && new File(moduleDir, GraphTask.DB_HOME_DIR).isDirectory();
                boolean hasOcrDb = moduleDir != null && new File(moduleDir, OCR_RESULTS_REL_PATH).isFile();

                sourceStats.add(new SourceStatsJSON(
                        sourceId,
                        path,
                        items,
                        uuids,
                        src.getAnalyzerVersion(),
                        hasNeo4j,
                        hasOcrDb,
                        src.isReport()));

                IBookmarks bm = src.getBookmarks();
                if (bm != null) {
                    totalSelected += bm.getTotalChecked();
                    if (bm.getBookmarkMap() != null) {
                        distinctBookmarks.addAll(bm.getBookmarkMap().values());
                    }
                }
            }

            List<CategoryCountJSON> topCategories = computeTopLeafCategories(multi, topCategoriesLimit);

            return new StatsV2Response(
                    sourceStats.size(),
                    totalItems,
                    distinctBookmarks.size(),
                    totalSelected,
                    sourceStats,
                    topCategories);
        } finally {
            readLock.unlock();
        }
    }

    private static List<CategoryCountJSON> computeTopLeafCategories(IPEDMultiSource multi, int limit) {
        if (limit == 0 || multi.getCategoryTree() == null) {
            return Collections.emptyList();
        }
        Map<String, CategoryCountJSON> leaves = new LinkedHashMap<>();
        collectLeafCategories(multi.getCategoryTree(), true, leaves);

        List<CategoryCountJSON> ranked = new ArrayList<>(leaves.values());
        ranked.sort(Comparator.comparingLong(CategoryCountJSON::getCount).reversed()
                .thenComparing(CategoryCountJSON::getName));
        if (ranked.size() > limit) {
            return new ArrayList<>(ranked.subList(0, limit));
        }
        return ranked;
    }

    private static void collectLeafCategories(Category node, boolean isRoot, Map<String, CategoryCountJSON> out) {
        if (node == null) {
            return;
        }
        boolean hasChildren = node.getChildren() != null && !node.getChildren().isEmpty();
        if (!isRoot && !hasChildren) {
            long count = node.getNumItems() >= 0 ? node.getNumItems() : 0L;
            if (count > 0) {
                String name = node.getName();
                String localized = CategoryLocalization.getInstance().getLocalizedCategory(name);
                out.put(name, new CategoryCountJSON(name, localized, count));
            }
            return;
        }
        if (hasChildren) {
            for (Category child : node.getChildren()) {
                collectLeafCategories(child, false, out);
            }
        }
    }
}
