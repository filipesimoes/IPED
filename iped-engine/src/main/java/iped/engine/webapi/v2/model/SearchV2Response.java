package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "SearchV2Response", description = "Paginated top-K search response")
@JsonInclude(Include.NON_NULL)
public class SearchV2Response {

    @ApiModelProperty(value = "Total matching items (exact when includeTotal is true, lower bound otherwise)")
    private Long total;

    @ApiModelProperty(value = "Relation of total to actual match count: EQUAL_TO or GREATER_THAN_OR_EQUAL_TO")
    private String totalRelation;

    @ApiModelProperty(value = "Projected hits for the current page", required = true)
    private List<HitV2JSON> hits;

    @ApiModelProperty(value = "Opaque cursor for fetching the next page, or null when on the last page")
    @JsonInclude(Include.ALWAYS)
    private String nextCursor;

    public SearchV2Response() {
    }

    public SearchV2Response(Long total, String totalRelation, List<HitV2JSON> hits, String nextCursor) {
        this.total = total;
        this.totalRelation = totalRelation;
        this.hits = hits;
        this.nextCursor = nextCursor;
    }

    public Long getTotal() {
        return total;
    }

    public void setTotal(Long total) {
        this.total = total;
    }

    public String getTotalRelation() {
        return totalRelation;
    }

    public void setTotalRelation(String totalRelation) {
        this.totalRelation = totalRelation;
    }

    public List<HitV2JSON> getHits() {
        return hits;
    }

    public void setHits(List<HitV2JSON> hits) {
        this.hits = hits;
    }

    public String getNextCursor() {
        return nextCursor;
    }

    public void setNextCursor(String nextCursor) {
        this.nextCursor = nextCursor;
    }
}
