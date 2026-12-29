package iped.engine.webapi.filter;

import java.io.IOException;
import java.util.regex.Pattern;

import javax.annotation.Priority;
import javax.ws.rs.Priorities;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerRequestFilter;
import javax.ws.rs.container.PreMatching;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.ext.Provider;

import iped.engine.webapi.Main;
import iped.engine.webapi.v2.model.ApiErrorJSON;

/**
 * Enforces {@code --read-only} mode by blocking mutating endpoints (adding sources, modifying bookmarks/selection)
 * while still allowing read-only POST endpoints such as {@code /v2/search}, {@code /v2/docs} and v1 docs batch.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHORIZATION)
public class ReadOnlyFilter implements ContainerRequestFilter {

    private static final Pattern V1_DOCS_BATCH_PATTERN = Pattern.compile("^sources/[^/]+/docs/batch$");

    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        ApiSecurityConfig config = Main.getSecurityConfig();
        if (!config.isReadOnly()) {
            return;
        }

        String method = requestContext.getMethod();
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method)) {
            return;
        }

        String normalizedPath = AuthFilter.normalizePath(requestContext.getUriInfo().getPath());
        if ("POST".equalsIgnoreCase(method) && isReadOnlyPostEndpoint(normalizedPath)) {
            return;
        }

        String fullPath = "/" + normalizedPath;
        ApiErrorJSON error = new ApiErrorJSON("Forbidden",
                "Server is running in read-only mode; mutating operations are disabled",
                Response.Status.FORBIDDEN.getStatusCode(), fullPath);
        requestContext.abortWith(Response.status(Response.Status.FORBIDDEN)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(error)
                .build());
    }

    private boolean isReadOnlyPostEndpoint(String normalizedPath) {
        return "mcp".equals(normalizedPath)
                || "v2/search".equals(normalizedPath)
                || "v2/docs".equals(normalizedPath)
                || "v2/facets".equals(normalizedPath)
                || V1_DOCS_BATCH_PATTERN.matcher(normalizedPath).matches();
    }
}
