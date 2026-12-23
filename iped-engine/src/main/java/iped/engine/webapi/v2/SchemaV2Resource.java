package iped.engine.webapi.v2;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.v2.model.ApiErrorJSON;
import iped.engine.webapi.v2.model.FieldSchemaJSON;
import iped.engine.webapi.v2.model.SchemaFieldsResponse;
import iped.engine.webapi.v2.service.SchemaInspector;

@Api(value = "Schema v2")
@Path("v2/schema")
public class SchemaV2Resource {

    @ApiOperation(value = "Discover consolidated field schema across loaded cases or a single source", response = SchemaFieldsResponse.class)
    @ApiResponses({
            @ApiResponse(code = 404, message = "Requested sourceID not found", response = ApiErrorJSON.class)
    })
    @GET
    @Path("fields")
    @Produces(MediaType.APPLICATION_JSON)
    public SchemaFieldsResponse getFields(
            @ApiParam(value = "Optional sourceID to restrict schema inspection to a single case") @QueryParam("sourceID") String sourceID) {

        ReentrantReadWriteLock.ReadLock readLock = Sources.readLock();
        readLock.lock();
        try {
            if (sourceID != null && !sourceID.isBlank()) {
                IPEDSource src = Sources.getIPEDSource(sourceID);
                List<FieldSchemaJSON> fields = SchemaInspector.listFields(List.of(src));
                return new SchemaFieldsResponse(fields);
            }
            IPEDMultiSource multi = Sources.multiSource;
            if (multi == null || multi.getAtomicSources().isEmpty()) {
                return new SchemaFieldsResponse(Collections.emptyList());
            }
            List<FieldSchemaJSON> fields = SchemaInspector.listFields(multi.getAtomicSources());
            return new SchemaFieldsResponse(fields);
        } finally {
            readLock.unlock();
        }
    }
}
