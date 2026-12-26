package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class FacetBucketJSON {

    private Object value;
    private String label;
    private long count;
    private Object min;
    private Object max;

    public FacetBucketJSON() {
    }

    public FacetBucketJSON(Object value, long count) {
        this(value, null, count, null, null);
    }

    public FacetBucketJSON(Object value, String label, long count) {
        this(value, label, count, null, null);
    }

    public FacetBucketJSON(Object value, String label, long count, Object min, Object max) {
        this.value = value;
        this.label = label;
        this.count = count;
        this.min = min;
        this.max = max;
    }

    public Object getValue() {
        return value;
    }

    public void setValue(Object value) {
        this.value = value;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public long getCount() {
        return count;
    }

    public void setCount(long count) {
        this.count = count;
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
}
