package iped.engine.webapi.v2.model;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "HitV2", description = "Projected document hit returned by /v2/search or /v2/docs")
@JsonInclude(Include.NON_NULL)
public class HitV2JSON {

    @ApiModelProperty(value = "Source case identifier", required = true)
    private String source;

    @ApiModelProperty(value = "IPED item ID within the source", required = true)
    private int id;

    @ApiModelProperty(value = "Lucene relevance score (present only when includeScore is true)")
    private Float score;

    @ApiModelProperty(value = "Projected fields map with native JSON value types", required = true)
    private Map<String, Object> fields;

    @ApiModelProperty(value = "List of bookmark names assigned to the item (present when includeBookmarks is true)")
    private List<String> bookmarks;

    @ApiModelProperty(value = "Whether the item is currently selected/checked (present when includeBookmarks is true)")
    private Boolean selected;

    public HitV2JSON() {
    }

    public HitV2JSON(String source, int id, Float score, Map<String, Object> fields, List<String> bookmarks,
            Boolean selected) {
        this.source = source;
        this.id = id;
        this.score = score;
        this.fields = fields;
        this.bookmarks = bookmarks;
        this.selected = selected;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public Float getScore() {
        return score;
    }

    public void setScore(Float score) {
        this.score = score;
    }

    public Map<String, Object> getFields() {
        return fields;
    }

    public void setFields(Map<String, Object> fields) {
        this.fields = fields;
    }

    public List<String> getBookmarks() {
        return bookmarks;
    }

    public void setBookmarks(List<String> bookmarks) {
        this.bookmarks = bookmarks;
    }

    public Boolean getSelected() {
        return selected;
    }

    public void setSelected(Boolean selected) {
        this.selected = selected;
    }
}
