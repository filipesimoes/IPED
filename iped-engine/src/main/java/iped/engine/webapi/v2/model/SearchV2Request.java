package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "SearchV2Request", description = "Top-K search request with structured filters, sorting, cursor pagination and field projection")
@JsonInclude(Include.NON_NULL)
public class SearchV2Request {

    @ApiModelProperty(value = "Lucene/IPED query syntax (default empty string matching all items)")
    private String query;

    @ApiModelProperty(value = "Optional list of sourceIDs to restrict search; if empty, searches all loaded sources")
    private List<String> sources;

    @ApiModelProperty(value = "Optional structured filter clauses combined as BooleanClause.Occur.FILTER")
    private List<SearchFilterJSON> filters;

    @ApiModelProperty(value = "Fields to return per hit (default: name, path, type, category, size, modified, hash)")
    private List<String> fields;

    @ApiModelProperty(value = "Sort clauses such as '-size', '+modified', 'score', 'doc'")
    private List<String> sort;

    @ApiModelProperty(value = "Maximum number of hits per page (default 50)")
    private Integer limit;

    @ApiModelProperty(value = "Opaque Base64URL cursor returned by previous page's nextCursor")
    private String cursor;

    @ApiModelProperty(value = "Whether to compute and include relevance score (default true when sorting by score, false otherwise)")
    private Boolean includeScore;

    @ApiModelProperty(value = "Whether to compute exact total hits (default true)")
    private Boolean includeTotal;

    @ApiModelProperty(value = "Whether to include bookmarks and selected status per hit (default false)")
    private Boolean includeBookmarks;

    public SearchV2Request() {
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public List<String> getSources() {
        return sources;
    }

    public void setSources(List<String> sources) {
        this.sources = sources;
    }

    public List<SearchFilterJSON> getFilters() {
        return filters;
    }

    public void setFilters(List<SearchFilterJSON> filters) {
        this.filters = filters;
    }

    public List<String> getFields() {
        return fields;
    }

    public void setFields(List<String> fields) {
        this.fields = fields;
    }

    public List<String> getSort() {
        return sort;
    }

    public void setSort(List<String> sort) {
        this.sort = sort;
    }

    public Integer getLimit() {
        return limit;
    }

    public void setLimit(Integer limit) {
        this.limit = limit;
    }

    public String getCursor() {
        return cursor;
    }

    public void setCursor(String cursor) {
        this.cursor = cursor;
    }

    public Boolean getIncludeScore() {
        return includeScore;
    }

    public void setIncludeScore(Boolean includeScore) {
        this.includeScore = includeScore;
    }

    public Boolean getIncludeTotal() {
        return includeTotal;
    }

    public void setIncludeTotal(Boolean includeTotal) {
        this.includeTotal = includeTotal;
    }

    public Boolean getIncludeBookmarks() {
        return includeBookmarks;
    }

    public void setIncludeBookmarks(Boolean includeBookmarks) {
        this.includeBookmarks = includeBookmarks;
    }
}
