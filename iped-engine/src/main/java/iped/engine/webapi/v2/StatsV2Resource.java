package iped.engine.webapi.v2;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import iped.engine.webapi.v2.model.StatsV2Response;
import iped.engine.webapi.v2.service.StatsV2Service;

@Api(value = "Stats v2")
@Path("v2/stats")
public class StatsV2Resource {

    @ApiOperation(value = "Get aggregated statistics and metadata for all loaded cases", response = StatsV2Response.class)
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public StatsV2Response getStats(
            @ApiParam(value = "Maximum number of top leaf categories to return (default 10)") @QueryParam("topCategories") @DefaultValue("10") int topCategoriesLimit) {
        return StatsV2Service.getStats(topCategoriesLimit);
    }
}
