package iped.engine.webapi.filter;

import java.io.IOException;

import javax.annotation.Priority;
import javax.ws.rs.Priorities;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerRequestFilter;
import javax.ws.rs.container.ContainerResponseContext;
import javax.ws.rs.container.ContainerResponseFilter;
import javax.ws.rs.container.PreMatching;
import javax.ws.rs.core.MultivaluedMap;
import javax.ws.rs.core.Response;
import javax.ws.rs.ext.Provider;

import iped.engine.webapi.Main;

/**
 * Configurable CORS filter driven by {@code --cors-origins}.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION - 100)
public class CorsFilter implements ContainerRequestFilter, ContainerResponseFilter {

    private static final String ALLOWED_METHODS = "GET, POST, PUT, DELETE, OPTIONS";
    private static final String ALLOWED_HEADERS = "Authorization, Content-Type, Accept, MCP-Protocol-Version, Mcp-Session-Id";
    private static final String EXPOSED_HEADERS = "MCP-Protocol-Version";

    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        ApiSecurityConfig config = Main.getSecurityConfig();
        if (!config.isCorsEnabled()) {
            return;
        }
        String origin = requestContext.getHeaderString("Origin");
        if (origin == null || origin.isBlank()) {
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(requestContext.getMethod())
                && requestContext.getHeaderString("Access-Control-Request-Method") != null) {
            if (config.isOriginAllowed(origin)) {
                Response.ResponseBuilder builder = Response.noContent();
                String allowOrigin = config.isWildcardCors() ? "*" : origin;
                builder.header("Access-Control-Allow-Origin", allowOrigin);
                builder.header("Access-Control-Allow-Methods", ALLOWED_METHODS);
                builder.header("Access-Control-Allow-Headers", ALLOWED_HEADERS);
                builder.header("Access-Control-Expose-Headers", EXPOSED_HEADERS);
                builder.header("Access-Control-Max-Age", "3600");
                builder.header("Vary", "Origin");
                requestContext.abortWith(builder.build());
            } else {
                requestContext.abortWith(Response.status(Response.Status.FORBIDDEN).build());
            }
        }
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext)
            throws IOException {
        ApiSecurityConfig config = Main.getSecurityConfig();
        if (!config.isCorsEnabled()) {
            return;
        }
        String origin = requestContext.getHeaderString("Origin");
        if (origin == null || origin.isBlank() || !config.isOriginAllowed(origin)) {
            return;
        }
        MultivaluedMap<String, Object> headers = responseContext.getHeaders();
        if (!headers.containsKey("Access-Control-Allow-Origin")) {
            headers.putSingle("Access-Control-Allow-Origin", config.isWildcardCors() ? "*" : origin);
            headers.putSingle("Access-Control-Allow-Methods", ALLOWED_METHODS);
            headers.putSingle("Access-Control-Allow-Headers", ALLOWED_HEADERS);
            headers.putSingle("Access-Control-Expose-Headers", EXPOSED_HEADERS);
            headers.putSingle("Vary", "Origin");
        }
    }
}
