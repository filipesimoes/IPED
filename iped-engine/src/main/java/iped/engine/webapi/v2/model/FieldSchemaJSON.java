package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "FieldSchema", description = "Metadata describing an indexed/stored field in loaded cases")
@JsonInclude(Include.NON_NULL)
public class FieldSchemaJSON {

    @ApiModelProperty(value = "Canonical field name", required = true)
    private String name;

    @ApiModelProperty(value = "Normalized data type: string, int, long, float, double, date, geo, binary", allowableValues = "string,int,long,float,double,date,geo,binary", required = true)
    private String type;

    @ApiModelProperty(value = "Whether the field can hold multiple values per document", required = true)
    private boolean multivalued;

    @ApiModelProperty(value = "Whether the field has Lucene DocValues (supports sorting and fast projection)", required = true)
    private boolean hasDocValues;

    @ApiModelProperty(value = "Whether the field has Lucene PointValues (supports fast numeric/geo range queries)", required = true)
    private boolean hasPoints;

    @ApiModelProperty(value = "Whether the field is indexed for full-text/term queries", required = true)
    private boolean indexed;

    @ApiModelProperty(value = "Whether the field value is stored in Lucene StoredFields", required = true)
    private boolean stored;

    public FieldSchemaJSON() {
    }

    public FieldSchemaJSON(String name, String type, boolean multivalued, boolean hasDocValues, boolean hasPoints,
            boolean indexed, boolean stored) {
        this.name = name;
        this.type = type;
        this.multivalued = multivalued;
        this.hasDocValues = hasDocValues;
        this.hasPoints = hasPoints;
        this.indexed = indexed;
        this.stored = stored;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public boolean isMultivalued() {
        return multivalued;
    }

    public void setMultivalued(boolean multivalued) {
        this.multivalued = multivalued;
    }

    public boolean isHasDocValues() {
        return hasDocValues;
    }

    public void setHasDocValues(boolean hasDocValues) {
        this.hasDocValues = hasDocValues;
    }

    public boolean isHasPoints() {
        return hasPoints;
    }

    public void setHasPoints(boolean hasPoints) {
        this.hasPoints = hasPoints;
    }

    public boolean isIndexed() {
        return indexed;
    }

    public void setIndexed(boolean indexed) {
        this.indexed = indexed;
    }

    public boolean isStored() {
        return stored;
    }

    public void setStored(boolean stored) {
        this.stored = stored;
    }
}
