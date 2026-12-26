package iped.engine.webapi.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.webapi.v2.model.AncestorsV2Response;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.ParentDocV2Response;
import iped.engine.webapi.v2.model.SearchV2Response;
import iped.engine.webapi.v2.service.RelationV2Service;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

@Api(value = "Relations v2")
@Path("v2/sources/{sourceID}/docs/{id}")
public class RelationV2Resource {

    @ApiOperation(value = "List direct children of a document (PARENTID:<id>)", response = SearchV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid limit, sort, or cursor", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("children")
    @Produces(MediaType.APPLICATION_JSON)
    public SearchV2Response getChildren(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("limit") Integer limit,
            @QueryParam("cursor") String cursor,
            @QueryParam("sort") List<String> sort,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        return RelationV2Service.getChildren(sourceID, id, limit, cursor, parseCsvList(sort), parseCsvList(fields),
                includeBookmarks);
    }

    @ApiOperation(value = "Get immediate parent of a document via PARENTID DocValues", response = ParentDocV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("parent")
    @Produces(MediaType.APPLICATION_JSON)
    public ParentDocV2Response getParent(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks) throws IOException {
        return RelationV2Service.getParent(sourceID, id, parseCsvList(fields), includeBookmarks);
    }

    @ApiOperation(value = "Get ancestor chain of a document ordered bottom-up [immediateParent, ..., root]", response = AncestorsV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("ancestors")
    @Produces(MediaType.APPLICATION_JSON)
    public AncestorsV2Response getAncestors(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks) throws IOException {
        return RelationV2Service.getAncestors(sourceID, id, parseCsvList(fields), includeBookmarks);
    }

    @ApiOperation(value = "List items sharing the same hash across loaded sources", response = SearchV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid limit, sort, or cursor", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("duplicates")
    @Produces(MediaType.APPLICATION_JSON)
    public SearchV2Response getDuplicates(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("sources") List<String> sources,
            @QueryParam("limit") Integer limit,
            @QueryParam("cursor") String cursor,
            @QueryParam("sort") List<String> sort,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        return RelationV2Service.getDuplicates(sourceID, id, parseCsvList(sources), limit, cursor, parseCsvList(sort),
                parseCsvList(fields), includeBookmarks);
    }

    @ApiOperation(value = "List items referenced by this document (linkedItems, sharedHashes, ufed:jumpTargets, ufed:file_id)", response = SearchV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid limit, sort, or cursor", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("references")
    @Produces(MediaType.APPLICATION_JSON)
    public SearchV2Response getReferences(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("sources") List<String> sources,
            @QueryParam("limit") Integer limit,
            @QueryParam("cursor") String cursor,
            @QueryParam("sort") List<String> sort,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        return RelationV2Service.getReferences(sourceID, id, parseCsvList(sources), limit, cursor, parseCsvList(sort),
                parseCsvList(fields), includeBookmarks);
    }

    @ApiOperation(value = "List items that reference this document", response = SearchV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid limit, sort, or cursor", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Source or document not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("referenced-by")
    @Produces(MediaType.APPLICATION_JSON)
    public SearchV2Response getReferencedBy(
            @ApiParam(value = "Source ID", required = true) @PathParam("sourceID") String sourceID,
            @ApiParam(value = "Document ID", required = true) @PathParam("id") int id,
            @QueryParam("sources") List<String> sources,
            @QueryParam("limit") Integer limit,
            @QueryParam("cursor") String cursor,
            @QueryParam("sort") List<String> sort,
            @QueryParam("fields") List<String> fields,
            @QueryParam("includeBookmarks") @DefaultValue("false") boolean includeBookmarks)
            throws IOException, ParseException, QueryNodeException {
        return RelationV2Service.getReferencedBy(sourceID, id, parseCsvList(sources), limit, cursor, parseCsvList(sort),
                parseCsvList(fields), includeBookmarks);
    }

    private static List<String> parseCsvList(List<String> rawParams) {
        if (rawParams == null || rawParams.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (String param : rawParams) {
            if (param != null && !param.isBlank()) {
                for (String part : param.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) {
                        out.add(trimmed);
                    }
                }
            }
        }
        return out.isEmpty() ? null : out;
    }
}
