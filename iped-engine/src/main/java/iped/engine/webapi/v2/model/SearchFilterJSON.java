package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "SearchFilter", description = "Structured filter clause combined with BooleanClause.Occur.FILTER")
@JsonInclude(Include.NON_NULL)
public class SearchFilterJSON {

    @ApiModelProperty(value = "Target field name (supports alias 'length' -> 'size', and virtual fields 'bookmarks', 'selected')", required = true)
    private String field;

    @ApiModelProperty(value = "Filter operator: eq, in, range, exists", allowableValues = "eq,in,range,exists", required = true)
    private String op;

    @ApiModelProperty(value = "Single value for 'eq' or boolean for 'exists' (defaults to true)")
    private Object value;

    @ApiModelProperty(value = "List of values for 'in'")
    private List<Object> values;

    @ApiModelProperty(value = "Lower bound for 'range'")
    private Object min;

    @ApiModelProperty(value = "Upper bound for 'range'")
    private Object max;

    @ApiModelProperty(value = "Whether lower bound is inclusive (default true)")
    private Boolean includeMin;

    @ApiModelProperty(value = "Whether upper bound is inclusive (default true)")
    private Boolean includeMax;

    public SearchFilterJSON() {
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public Object getValue() {
        return value;
    }

    public void setValue(Object value) {
        this.value = value;
    }

    public List<Object> getValues() {
        return values;
    }

    public void setValues(List<Object> values) {
        this.values = values;
    }

    public Object getMin() {
        return min;
    }

    public void setMin(Object min) {
        this.min = min;
    }

    public Object getMax() {
        return max;
    }

    public void setMax(Object max) {
        this.max = max;
    }

    public Boolean getIncludeMin() {
        return includeMin;
    }

    public void setIncludeMin(Boolean includeMin) {
        this.includeMin = includeMin;
    }

    public Boolean getIncludeMax() {
        return includeMax;
    }

    public void setIncludeMax(Boolean includeMax) {
        this.includeMax = includeMax;
    }
}
