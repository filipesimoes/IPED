package iped.engine.webapi.filter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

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
 * Bearer token authentication filter driven by {@code --api-token} or {@code IPED_API_TOKEN}.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION)
public class AuthFilter implements ContainerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        ApiSecurityConfig config = Main.getSecurityConfig();
        if (!config.hasApiToken()) {
            return;
        }
        if ("OPTIONS".equalsIgnoreCase(requestContext.getMethod())) {
            return;
        }

        String normalizedPath = normalizePath(requestContext.getUriInfo().getPath());
        if ("health".equals(normalizedPath) || "v2/health".equals(normalizedPath)) {
            return;
        }

        String authHeader = requestContext.getHeaderString("Authorization");
        if (authHeader != null && authHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            String providedToken = authHeader.substring(BEARER_PREFIX.length()).trim();
            byte[] expected = config.getApiToken().getBytes(StandardCharsets.UTF_8);
            byte[] actual = providedToken.getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(expected, actual)) {
                return;
            }
        }

        String fullPath = "/" + normalizedPath;
        ApiErrorJSON error = new ApiErrorJSON("Unauthorized",
                "Missing or invalid Bearer token in Authorization header",
                Response.Status.UNAUTHORIZED.getStatusCode(), fullPath);
        requestContext.abortWith(Response.status(Response.Status.UNAUTHORIZED)
                .header("WWW-Authenticate", "Bearer")
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(error)
                .build());
    }

    static String normalizePath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        int start = 0;
        int end = rawPath.length();
        while (start < end && rawPath.charAt(start) == '/') {
            start++;
        }
        while (end > start && rawPath.charAt(end - 1) == '/') {
            end--;
        }
        return rawPath.substring(start, end);
    }
}
