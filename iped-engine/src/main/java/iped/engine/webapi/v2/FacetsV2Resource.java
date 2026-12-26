package iped.engine.webapi.v2;

import java.io.IOException;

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
import iped.engine.webapi.v2.model.FacetsV2Request;
import iped.engine.webapi.v2.model.FacetsV2Response;
import iped.engine.webapi.v2.service.FacetsV2Service;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

@Api(value = "Facets v2")
@Path("v2/facets")
public class FacetsV2Resource {

    @ApiOperation(value = "Compute DocValues facet counts and ranges for a query without loading stored fields", response = FacetsV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid query, filter, facet field, scale, or range", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sourceIDs were not found", response = ApiErrorJSON.class)
    })
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public FacetsV2Response facets(
            @ApiParam(value = "Facet query and field specifications") FacetsV2Request request,
            @Context ContainerRequestContext requestContext)
            throws IOException, ParseException, QueryNodeException {

        if (requestContext != null && request != null) {
            StringBuilder summary = new StringBuilder();
            if (request.getQuery() != null && !request.getQuery().isBlank()) {
                summary.append("q=").append(request.getQuery());
            } else {
                summary.append("q=*");
            }
            if (request.getFacets() != null) {
                summary.append(" facets=").append(request.getFacets().size());
            }
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, summary.toString());
        }

        return FacetsV2Service.compute(request);
    }
}
