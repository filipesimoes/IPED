package iped.engine.webapi.v2;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import iped.engine.Version;
import iped.engine.webapi.Main;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.v2.model.HealthV2Response;

@Api(value = "Health v2")
@Path("v2/health")
public class HealthV2Resource {

    @ApiOperation(value = "Service health check (exempt from Bearer authentication)", response = HealthV2Response.class)
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public HealthV2Response health() {
        return buildHealth();
    }

    public static HealthV2Response buildHealth() {
        ApiSecurityConfig config = Main.getSecurityConfig();
        int sourcesLoaded = Sources.getLoadedSourceIds().size();
        return new HealthV2Response(
                "ok",
                Version.APP_VERSION,
                sourcesLoaded,
                config.isReadOnly(),
                config.hasApiToken(),
                config.getUptimeMs());
    }
}
