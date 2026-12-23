package iped.engine.webapi.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.BadRequestException;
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
import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.AuditLogFilter;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.DocRefJSON;
import iped.engine.webapi.v2.model.DocsV2Request;
import iped.engine.webapi.v2.model.DocsV2Response;
import iped.engine.webapi.v2.model.HitV2JSON;
import iped.engine.webapi.v2.service.FieldProjector;
import iped.engine.webapi.v2.service.FieldProjector.ProjectionTarget;
import iped.engine.webapi.v2.service.SchemaInspector;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;

@Api(value = "Documents v2")
@Path("v2/docs")
public class DocsV2Resource {

    @ApiOperation(value = "Multi-case batch document retrieval with DocValues-first selective field projection", response = DocsV2Response.class)
    @ApiResponses({
            @ApiResponse(code = 400, message = "Invalid request body", response = ApiErrorJSON.class),
            @ApiResponse(code = 404, message = "One or more requested sourceIDs were not found", response = ApiErrorJSON.class)
    })
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public DocsV2Response getDocs(
            @ApiParam(value = "Batch document references and fields to project", required = true) DocsV2Request request,
            @Context ContainerRequestContext requestContext) throws IOException {

        if (request == null || request.getDocs() == null) {
            throw new BadRequestException("Request body with 'docs' array is required");
        }

        if (requestContext != null) {
            requestContext.setProperty(AuditLogFilter.AUDIT_QUERY_PROPERTY, "docs=" + request.getDocs().size());
        }

        if (request.getDocs().isEmpty()) {
            return new DocsV2Response(Collections.emptyList(), Collections.emptyList());
        }

        boolean includeBookmarks = request.getIncludeBookmarks() == null || request.getIncludeBookmarks();

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            List<ProjectionTarget> targets = new ArrayList<>(request.getDocs().size());
            List<DocRefJSON> missing = new ArrayList<>();
            Set<IPEDSource> touchedSources = new LinkedHashSet<>();

            // Validate all source IDs first so unknown sources always return 404
            for (DocRefJSON ref : request.getDocs()) {
                if (ref == null || ref.getSource() == null || ref.getSource().isBlank() || ref.getId() == null) {
                    throw new BadRequestException("Each doc reference must specify non-empty 'source' and 'id'");
                }
                IPEDSource src = Sources.getIPEDSource(ref.getSource());
                touchedSources.add(src);
            }

            int outputIdx = 0;
            for (DocRefJSON ref : request.getDocs()) {
                IPEDSource src = Sources.getIPEDSource(ref.getSource());
                int itemId = ref.getId();
                int luceneId = (itemId >= 0 && itemId <= src.getLastId()) ? src.getLuceneId(itemId) : -1;
                if (luceneId < 0) {
                    missing.add(new DocRefJSON(ref.getSource(), itemId));
                } else {
                    targets.add(new ProjectionTarget(outputIdx++, ref.getSource(), src, itemId, luceneId, null));
                }
            }

            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspect(touchedSources);
            List<HitV2JSON> docs = FieldProjector.project(targets, request.getFields(), includeBookmarks, schema);
            return new DocsV2Response(docs, missing);
        } finally {
            readLock.unlock();
        }
    }
}
