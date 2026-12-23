package iped.engine.webapi.filter;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.Priority;
import javax.inject.Provider;
import javax.ws.rs.Priorities;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerRequestFilter;
import javax.ws.rs.container.ContainerResponseContext;
import javax.ws.rs.container.ContainerResponseFilter;
import javax.ws.rs.core.Context;

import org.glassfish.grizzly.http.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Emits one structured JSON audit log line per HTTP request on logger {@code iped.engine.webapi.audit}.
 * Health checks are logged at DEBUG level; all other calls (including 401/403 rejections) at INFO level.
 * Never logs the {@code Authorization} header.
 */
@javax.ws.rs.ext.Provider
@Priority(Priorities.AUTHENTICATION - 50)
public class AuditLogFilter implements ContainerRequestFilter, ContainerResponseFilter {

    public static final String AUDIT_LOGGER_NAME = "iped.engine.webapi.audit";
    public static final String AUDIT_QUERY_PROPERTY = "iped.webapi.audit.query";

    private static final String START_NANOS_PROPERTY = "iped.webapi.audit.startNanos";
    private static final int MAX_QUERY_SUMMARY_LEN = 256;

    private static final Logger AUDIT_LOGGER = LoggerFactory.getLogger(AUDIT_LOGGER_NAME);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Context
    private Provider<Request> grizzlyRequestProvider;

    @Override
    public void filter(ContainerRequestContext requestContext) throws IOException {
        requestContext.setProperty(START_NANOS_PROPERTY, System.nanoTime());
    }

    @Override
    public void filter(ContainerRequestContext requestContext, ContainerResponseContext responseContext)
            throws IOException {
        String normalizedPath = AuthFilter.normalizePath(requestContext.getUriInfo().getPath());
        boolean isHealth = "health".equals(normalizedPath) || "v2/health".equals(normalizedPath);

        if (isHealth && !AUDIT_LOGGER.isDebugEnabled()) {
            return;
        }
        if (!isHealth && !AUDIT_LOGGER.isInfoEnabled()) {
            return;
        }

        long latencyMs = 0L;
        Object startObj = requestContext.getProperty(START_NANOS_PROPERTY);
        if (startObj instanceof Long startNanos) {
            latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
        }

        String querySummary = resolveQuerySummary(requestContext);
        String clientIp = resolveClientIp(requestContext);

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("timestamp", Instant.now().toString());
        record.put("method", requestContext.getMethod());
        record.put("path", "/" + normalizedPath);
        if (querySummary != null) {
            record.put("query", querySummary);
        }
        record.put("status", responseContext.getStatus());
        record.put("latencyMs", latencyMs);
        record.put("clientIp", clientIp);

        String jsonLine = MAPPER.writeValueAsString(record);
        if (isHealth) {
            AUDIT_LOGGER.debug(jsonLine);
        } else {
            AUDIT_LOGGER.info(jsonLine);
        }
    }

    private String resolveQuerySummary(ContainerRequestContext requestContext) {
        Object custom = requestContext.getProperty(AUDIT_QUERY_PROPERTY);
        String raw = custom != null ? custom.toString() : requestContext.getUriInfo().getRequestUri().getRawQuery();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.length() > MAX_QUERY_SUMMARY_LEN) {
            return raw.substring(0, MAX_QUERY_SUMMARY_LEN) + "...";
        }
        return raw;
    }

    private String resolveClientIp(ContainerRequestContext requestContext) {
        try {
            if (grizzlyRequestProvider != null) {
                Request req = grizzlyRequestProvider.get();
                if (req != null && req.getRemoteAddr() != null) {
                    return req.getRemoteAddr();
                }
            }
        } catch (Exception ignored) {
        }
        String forwarded = requestContext.getHeaderString("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return "unknown";
    }
}
