package iped.engine.webapi.v2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.data.Category;
import iped.engine.data.IPEDSource;
import iped.engine.localization.CategoryLocalization;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.CategoryNodeJSON;

@Api(value = "Categories v2")
@Path("v2/categories")
public class CategoriesV2Resource {

    @ApiOperation(value = "Get hierarchical category tree with precomputed item counts", response = CategoryNodeJSON.class)
    @ApiResponses({
            @ApiResponse(code = 404, message = "Requested sourceID not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("tree")
    @Produces(MediaType.APPLICATION_JSON)
    public CategoryNodeJSON getTree(
            @ApiParam(value = "Optional sourceID to return category tree for a single case") @QueryParam("sourceID") String sourceID) {

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            IPEDSource target;
            if (sourceID != null && !sourceID.isBlank()) {
                target = Sources.getIPEDSource(sourceID);
            } else {
                target = Sources.multiSource;
            }
            if (target == null || target.getCategoryTree() == null) {
                return new CategoryNodeJSON("Categories", "Categories", 0L, Collections.emptyList());
            }
            return toNodeJSON(target.getCategoryTree());
        } finally {
            readLock.unlock();
        }
    }

    public static CategoryNodeJSON toNodeJSON(Category cat) {
        String name = cat.getName();
        String localized = CategoryLocalization.getInstance().getLocalizedCategory(name);
        List<CategoryNodeJSON> children = new ArrayList<>();
        if (cat.getChildren() != null) {
            for (Category child : cat.getChildren()) {
                children.add(toNodeJSON(child));
            }
        }
        long count = cat.getNumItems() >= 0 ? cat.getNumItems() : 0L;
        return new CategoryNodeJSON(name, localized, count, children);
    }
}
