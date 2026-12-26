package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class FacetSpecJSON {

    private String field;
    private Integer limit;
    private String sort;
    private String scale;
    private List<FacetRangeJSON> ranges;

    public FacetSpecJSON() {
    }

    public FacetSpecJSON(String field, Integer limit, String sort, String scale, List<FacetRangeJSON> ranges) {
        this.field = field;
        this.limit = limit;
        this.sort = sort;
        this.scale = scale;
        this.ranges = ranges;
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public Integer getLimit() {
        return limit;
    }

    public void setLimit(Integer limit) {
        this.limit = limit;
    }

    public String getSort() {
        return sort;
    }

    public void setSort(String sort) {
        this.sort = sort;
    }

    public String getScale() {
        return scale;
    }

    public void setScale(String scale) {
        this.scale = scale;
    }

    public List<FacetRangeJSON> getRanges() {
        return ranges;
    }

    public void setRanges(List<FacetRangeJSON> ranges) {
        this.ranges = ranges;
    }
}
