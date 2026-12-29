package iped.engine.webapi.mcp;

import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.GET;
import javax.ws.rs.HeaderParam;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import iped.engine.webapi.filter.AuditLogFilter;
import iped.engine.webapi.mcp.McpDispatcher.DispatchOutcome;

/**
 * Stateless MCP Streamable HTTP endpoint ({@code POST /mcp}).
 * Discovered automatically by Jersey package scanning in {@link iped.engine.webapi.Main}.
 */
@Api(value = "MCP")
@Path("mcp")
public class McpResource {

    private static final McpDispatcher DISPATCHER = McpDispatcher.createDefault();

    @ApiOperation(value = "Model Context Protocol (MCP) JSON-RPC 2.0 Streamable HTTP endpoint")
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response handlePost(
            String rawBody,
            @HeaderParam(McpProtocol.HEADER_PROTOCOL_VERSION) String requestProtocolVersion,
            @Context ContainerRequestContext requestContext) {

        DispatchOutcome outcome = DISPATCHER.dispatch(rawBody);

        if (requestContext != null && outcome.auditSummary() != null) {
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, outcome.auditSummary());
        }

        String protocolVersion = resolveResponseProtocolVersion(outcome.negotiatedProtocolVersion(),
                requestProtocolVersion);

        if (outcome.responseJson() == null) {
            return Response.accepted()
                    .header(McpProtocol.HEADER_PROTOCOL_VERSION, protocolVersion)
                    .build();
        }

        return Response.ok(outcome.responseJson(), MediaType.APPLICATION_JSON_TYPE)
                .header(McpProtocol.HEADER_PROTOCOL_VERSION, protocolVersion)
                .build();
    }

    @ApiOperation(value = "SSE stream not supported on stateless MCP server")
    @GET
    public Response handleGet() {
        return Response.status(Response.Status.METHOD_NOT_ALLOWED)
                .header("Allow", "POST")
                .build();
    }

    @ApiOperation(value = "Session termination not supported on stateless MCP server")
    @DELETE
    public Response handleDelete() {
        return Response.status(Response.Status.METHOD_NOT_ALLOWED)
                .header("Allow", "POST")
                .build();
    }

    private static String resolveResponseProtocolVersion(String negotiated, String requestHeader) {
        if (negotiated != null && !negotiated.isBlank()) {
            return negotiated;
        }
        if (McpProtocol.isSupportedProtocolVersion(requestHeader)) {
            return requestHeader.trim();
        }
        return McpProtocol.DEFAULT_PROTOCOL_VERSION;
    }
}
