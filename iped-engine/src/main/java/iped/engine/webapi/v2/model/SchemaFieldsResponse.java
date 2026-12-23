package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "SchemaFieldsResponse", description = "Consolidated inventory of fields across loaded cases")
@JsonInclude(Include.NON_NULL)
public class SchemaFieldsResponse {

    @ApiModelProperty(value = "List of available fields sorted by name", required = true)
    private List<FieldSchemaJSON> fields;

    public SchemaFieldsResponse() {
    }

    public SchemaFieldsResponse(List<FieldSchemaJSON> fields) {
        this.fields = fields;
    }

    public List<FieldSchemaJSON> getFields() {
        return fields;
    }

    public void setFields(List<FieldSchemaJSON> fields) {
        this.fields = fields;
    }
}
