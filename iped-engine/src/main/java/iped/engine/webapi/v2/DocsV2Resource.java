package iped.engine.webapi.v2;

import java.io.IOException;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.Consumes;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.webapi.filter.AuditLogFilter;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.DocsV2Request;
import iped.engine.webapi.v2.model.DocsV2Response;
import iped.engine.webapi.v2.service.DocsV2Service;

@Api(value = "Documents v2")
@Path("v2/docs")
public class DocsV2Resource {

    @ApiOperation(value = "Multi-case batch document retrieval with DocValues-first selective field projection", response = DocsV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid request body", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sourceIDs were not found", response = ApiErrorJSON.class)
    })
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public DocsV2Response getDocs(
            @ApiParam(value = "Batch document references and fields to project", required = true) DocsV2Request request,
            @Context ContainerRequestContext requestContext) throws IOException {

        if (request == null || request.getDocs() == null) {
            throw new BadRequestException("Request body with 'docs' array is required");
        }

        if (requestContext != null) {
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, "docs=" + request.getDocs().size());
        }

        return DocsV2Service.getDocs(request);
    }
}
