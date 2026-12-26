package iped.engine.webapi.v2;

import java.io.IOException;
import java.util.Locale;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.HeaderParam;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.TextPageV2Response;
import iped.engine.webapi.v2.service.PreviewV2Service;
import iped.engine.webapi.v2.service.TextExtractionService;

@Api(value = "Document Content & Preview v2")
@Path("v2/sources/{sourceID}/docs/{id}")
public class DocContentV2Resource {

    @ApiOperation(value = "Read paginated extracted text of a document backed by a disk LRU cache", response = TextPageV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid offset or length", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class),
            @ApiResponse(code = 504, message = "Document text extraction timed out", response = ApiErrorJSON.class)
    })
    @GET
    @Path("text")
    @Produces({ MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN + "; charset=UTF-8" })
    public Response getText(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("offset") @DefaultValue("0") long offset,
            @QueryParam("length") @DefaultValue("32768") int length,
            @HeaderParam("Accept") String acceptHeader) throws IOException {

        TextPageV2Response page = TextExtractionService.getTextPage(sourceID, id, offset, length);

        if (prefersPlainText(acceptHeader)) {
            return Response.ok(page.getText(), MediaType.TEXT_PLAIN + "; charset=UTF-8")
                    .header("X-Total-Chars", page.getTotalChars())
                    .header("X-Text-Offset", page.getOffset())
                    .header("X-Text-Length", page.getLength())
                    .header("X-Has-More", page.isHasMore())
                    .build();
        }
        return Response.ok(page, MediaType.APPLICATION_JSON_TYPE).build();
    }

    @ApiOperation(value = "Serve pre-generated preview from iped/view or H2 PreviewRepository with anti-XSS headers")
    @ApiResponses({
            @ApiResponse(code = 404, message = "Source, document, or preview not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("preview")
    public Response getPreview(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id) throws IOException {
        return PreviewV2Service.getPreview(sourceID, id);
    }

    private static boolean prefersPlainText(String acceptHeader) {
        if (acceptHeader == null || acceptHeader.isBlank()) {
            return false;
        }
        String lower = acceptHeader.toLowerCase(Locale.ROOT);
        int plainIdx = lower.indexOf("text/plain");
        if (plainIdx < 0) {
            return false;
        }
        int jsonIdx = lower.indexOf("application/json");
        return jsonIdx < 0 || plainIdx < jsonIdx;
    }
}
