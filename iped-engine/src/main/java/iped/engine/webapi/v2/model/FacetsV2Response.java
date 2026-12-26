package iped.engine.webapi.v2.model;

import java.util.List;
import java.util.Map;

public class FacetsV2Response {

    private long total;
    private Map<String, List<FacetBucketJSON>> facets;

    public FacetsV2Response() {
    }

    public FacetsV2Response(long total, Map<String, List<FacetBucketJSON>> facets) {
        this.total = total;
        this.facets = facets;
    }

    public long getTotal() {
        return total;
    }

    public void setTotal(long total) {
        this.total = total;
    }

    public Map<String, List<FacetBucketJSON>> getFacets() {
        return facets;
    }

    public void setFacets(Map<String, List<FacetBucketJSON>> facets) {
        this.facets = facets;
    }
}
