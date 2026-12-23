package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "DocsV2Request", description = "Multi-case batch document retrieval request with field projection")
@JsonInclude(Include.NON_NULL)
public class DocsV2Request {

    @ApiModelProperty(value = "List of {source, id} references to fetch", required = true)
    private List<DocRefJSON> docs;

    @ApiModelProperty(value = "Fields to return per document (default: name, path, type, category, size, modified, hash)")
    private List<String> fields;

    @ApiModelProperty(value = "Whether to include bookmarks and selected status per document (default true)")
    private Boolean includeBookmarks;

    public DocsV2Request() {
    }

    public List<DocRefJSON> getDocs() {
        return docs;
    }

    public void setDocs(List<DocRefJSON> docs) {
        this.docs = docs;
    }

    public List<String> getFields() {
        return fields;
    }

    public void setFields(List<String> fields) {
        this.fields = fields;
    }

    public Boolean getIncludeBookmarks() {
        return includeBookmarks;
    }

    public void setIncludeBookmarks(Boolean includeBookmarks) {
        this.includeBookmarks = includeBookmarks;
    }
}
