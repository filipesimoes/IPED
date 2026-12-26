package iped.engine.webapi.v2;

import java.io.IOException;

import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.webapi.filter.AuditLogFilter;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.BookmarkApplyQueryV2Request;
import iped.engine.webapi.v2.model.BookmarkCommentV2Request;
import iped.engine.webapi.v2.model.BookmarkCreateV2Request;
import iped.engine.webapi.v2.model.BookmarkInfoV2JSON;
import iped.engine.webapi.v2.model.BookmarkItemsV2Request;
import iped.engine.webapi.v2.model.BookmarkMutationV2Response;
import iped.engine.webapi.v2.model.BookmarksListV2Response;
import iped.engine.webapi.v2.service.BookmarksV2Service;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

@Api(value = "Bookmarks v2")
@Path("v2/bookmarks")
public class BookmarksV2Resource {

    @ApiOperation(value = "List all bookmarks with item counts, per-source counts, comments, report flag, and color", response = BookmarksListV2Response.class)
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public BookmarksListV2Response listBookmarks() {
        return BookmarksV2Service.listBookmarks();
    }

    @ApiOperation(value = "Create a bookmark across all or specified sources", response = BookmarkInfoV2JSON.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid bookmark name", response = ApiErrorJSON.class),
            @ApiResponse(code = 403, message = "Server is in read-only mode", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sources were not found", response = ApiErrorJSON.class)
    })
    @POST
    @Path("{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response createBookmark(
            @ApiParam(value = "Bookmark name", required = true) @PathParam("name") String name,
            @ApiParam(value = "Optional creation metadata") BookmarkCreateV2Request request) {
        BookmarkInfoV2JSON info = BookmarksV2Service.createBookmark(name, request);
        return Response.status(Response.Status.CREATED).entity(info).build();
    }

    @ApiOperation(value = "Delete a bookmark from all loaded sources")
    @ApiResponses({
            @ApiResponse(code = 403, message = "Server is in read-only mode", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Bookmark not found", response = ApiErrorJSON.class)
    })
    @DELETE
    @Path("{name}")
    public Response deleteBookmark(
            @ApiParam(value = "Bookmark name", required = true) @PathParam("name") String name) {
        BookmarksV2Service.deleteBookmark(name);
        return Response.noContent().build();
    }

    @ApiOperation(value = "Update comment for an existing bookmark", response = BookmarkInfoV2JSON.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid request body", response = ApiErrorJSON.class),
            @ApiResponse(code = 403, message = "Server is in read-only mode", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "Bookmark not found", response = ApiErrorJSON.class)
    })
    @PUT
    @Path("{name}/comment")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public BookmarkInfoV2JSON updateComment(
            @ApiParam(value = "Bookmark name", required = true) @PathParam("name") String name,
            @ApiParam(value = "Comment payload", required = true) BookmarkCommentV2Request request) {
        return BookmarksV2Service.updateComment(name, request);
    }

    @ApiOperation(value = "Add or remove a batch of document references from a bookmark", response = BookmarkMutationV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid action or document list", response = ApiErrorJSON.class),
            @ApiResponse(code = 403, message = "Server is in read-only mode", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more referenced sources were not found", response = ApiErrorJSON.class)
    })
    @PUT
    @Path("{name}/items")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public BookmarkMutationV2Response mutateItems(
            @ApiParam(value = "Bookmark name", required = true) @PathParam("name") String name,
            @ApiParam(value = "Batch item mutation payload", required = true) BookmarkItemsV2Request request) {
        return BookmarksV2Service.mutateItems(name, request);
    }

    @ApiOperation(value = "Bulk add or remove a bookmark for all items matching a query with a single state save", response = BookmarkMutationV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid query, filter, or action", response = ApiErrorJSON.class),
            @ApiResponse(code = 403, message = "Server is in read-only mode", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sources were not found", response = ApiErrorJSON.class)
    })
    @POST
    @Path("{name}/apply-query")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public BookmarkMutationV2Response applyQuery(
            @ApiParam(value = "Bookmark name", required = true) @PathParam("name") String name,
            @ApiParam(value = "Query and action payload", required = true) BookmarkApplyQueryV2Request request,
            @Context ContainerRequestContext requestContext)
            throws IOException, ParseException, QueryNodeException {

        if (requestContext != null && request != null) {
            String summary = "bookmark=" + name + " action=" + request.getAction()
                    + " q=" + (request.getQuery() != null && !request.getQuery().isBlank() ? request.getQuery() : "*");
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, summary);
        }
        return BookmarksV2Service.applyQuery(name, request);
    }
}
