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
import iped.engine.webapi.v2.model.SearchV2Request;
import iped.engine.webapi.v2.model.SearchV2Response;
import iped.engine.webapi.v2.service.SearchV2Service;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

@Api(value = "Search v2")
@Path("v2/search")
public class SearchV2Resource {

    @ApiOperation(value = "Top-K search across loaded cases with structured filters, sorting, cursor pagination and field projection", response = SearchV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid query, filter, sort, limit, or cursor", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sourceIDs were not found", response = ApiErrorJSON.class),
            @ApiResponse(code = 409, message = "Sources changed since cursor was issued", response = ApiErrorJSON.class)
    })
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public SearchV2Response search(
            @ApiParam(value = "Search parameters") SearchV2Request request,
            @Context ContainerRequestContext requestContext)
            throws IOException, ParseException, QueryNodeException {

        if (requestContext != null && request != null) {
            StringBuilder summary = new StringBuilder();
            if (request.getQuery() != null && !request.getQuery().isBlank()) {
                summary.append("q=").append(request.getQuery());
            } else {
                summary.append("q=*");
            }
            if (request.getFilters() != null && !request.getFilters().isEmpty()) {
                summary.append(" filters=").append(request.getFilters().size());
            }
            if (request.getLimit() != null) {
                summary.append(" limit=").append(request.getLimit());
            }
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, summary.toString());
        }

        return SearchV2Service.execute(request);
    }
}
