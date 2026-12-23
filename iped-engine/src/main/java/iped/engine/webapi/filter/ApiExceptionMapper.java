package iped.engine.webapi.filter;

import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;
import javax.ws.rs.ext.Provider;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;

import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

/**
 * Standardizes all JAX-RS exceptions into JSON {@link ApiErrorJSON} payloads.
 */
@Provider
public class ApiExceptionMapper implements ExceptionMapper<Throwable> {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionMapper.class);

    @Context
    private UriInfo uriInfo;

    @Override
    public Response toResponse(Throwable exception) {
        String path = resolvePath();

        if (exception instanceof WebApplicationException wae) {
            Response original = wae.getResponse();
            int status = original != null ? original.getStatus() : Response.Status.INTERNAL_SERVER_ERROR.getStatusCode();
            Response.StatusType statusInfo = original != null ? original.getStatusInfo()
                    : Response.Status.INTERNAL_SERVER_ERROR;
            String error = statusInfo != null ? statusInfo.getReasonPhrase() : "Error";
            String message = (wae.getMessage() != null && !wae.getMessage().isBlank()) ? wae.getMessage() : error;

            Response.ResponseBuilder builder = Response.status(status)
                    .type(MediaType.APPLICATION_JSON_TYPE)
                    .entity(new ApiErrorJSON(error, message, status, path));
            if (original != null && original.getHeaders() != null) {
                Object wwwAuth = original.getHeaders().getFirst("WWW-Authenticate");
                if (wwwAuth != null) {
                    builder.header("WWW-Authenticate", wwwAuth);
                }
            }
            return builder.build();
        }

        if (isBadRequestException(exception)) {
            int status = Response.Status.BAD_REQUEST.getStatusCode();
            String message = exception.getMessage() != null ? exception.getMessage() : "Invalid request";
            return Response.status(status)
                    .type(MediaType.APPLICATION_JSON_TYPE)
                    .entity(new ApiErrorJSON("Bad Request", message, status, path))
                    .build();
        }

        LOGGER.error("Unhandled exception on path {}", path, exception);
        int status = Response.Status.INTERNAL_SERVER_ERROR.getStatusCode();
        return Response.status(status)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(new ApiErrorJSON("Internal Server Error", "An unexpected internal error occurred", status, path))
                .build();
    }

    private boolean isBadRequestException(Throwable t) {
        if (t instanceof JsonProcessingException
                || t instanceof IllegalArgumentException
                || t instanceof ParseException
                || t instanceof QueryNodeException
                || t instanceof org.apache.lucene.queryparser.flexible.core.QueryNodeException) {
            return true;
        }
        return false;
    }

    private String resolvePath() {
        try {
            if (uriInfo != null) {
                String raw = uriInfo.getPath();
                if (raw != null) {
                    return raw.startsWith("/") ? raw : "/" + raw;
                }
            }
        } catch (Exception ignored) {
        }
        return "/";
    }
}
