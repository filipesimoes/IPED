package iped.engine.webapi.v2;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import iped.engine.webapi.v2.model.HealthV2Response;

@Api(value = "Health")
@Path("health")
public class HealthResource {

    @ApiOperation(value = "Service health check alias (exempt from Bearer authentication)", response = HealthV2Response.class)
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public HealthV2Response health() {
        return HealthV2Resource.buildHealth();
    }
}
