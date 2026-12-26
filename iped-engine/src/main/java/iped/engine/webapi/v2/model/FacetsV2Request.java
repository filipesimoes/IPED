package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class FacetsV2Request {

    private String query;
    private List<SearchFilterJSON> filters;
    private List<String> sources;
    private List<FacetSpecJSON> facets;

    public FacetsV2Request() {
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public List<SearchFilterJSON> getFilters() {
        return filters;
    }

    public void setFilters(List<SearchFilterJSON> filters) {
        this.filters = filters;
    }

    public List<String> getSources() {
        return sources;
    }

    public void setSources(List<String> sources) {
        this.sources = sources;
    }

    public List<FacetSpecJSON> getFacets() {
        return facets;
    }

    public void setFacets(List<FacetSpecJSON> facets) {
        this.facets = facets;
    }
}
