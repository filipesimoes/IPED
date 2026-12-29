package iped.engine.webapi.v2;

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
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.CategoryNodeJSON;
import iped.engine.webapi.v2.service.CategoriesV2Service;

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
        return CategoriesV2Service.getTree(sourceID, false);
    }

    public static CategoryNodeJSON toNodeJSON(Category cat) {
        return CategoriesV2Service.toNodeJSON(cat, false);
    }
}
