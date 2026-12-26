package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class FacetRangeJSON {

    private String label;
    private Object min;
    private Object max;
    private Boolean includeMin;
    private Boolean includeMax;

    public FacetRangeJSON() {
    }

    public FacetRangeJSON(String label, Object min, Object max, Boolean includeMin, Boolean includeMax) {
        this.label = label;
        this.min = min;
        this.max = max;
        this.includeMin = includeMin;
        this.includeMax = includeMax;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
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
