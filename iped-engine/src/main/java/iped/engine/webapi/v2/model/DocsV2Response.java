package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "DocsV2Response", description = "Multi-case batch document retrieval response")
@JsonInclude(Include.NON_NULL)
public class DocsV2Response {

    @ApiModelProperty(value = "Projected documents found, preserving request order", required = true)
    private List<HitV2JSON> docs;

    @ApiModelProperty(value = "Document references whose IDs did not exist in the specified valid sources", required = true)
    private List<DocRefJSON> missing;

    public DocsV2Response() {
    }

    public DocsV2Response(List<HitV2JSON> docs, List<DocRefJSON> missing) {
        this.docs = docs;
        this.missing = missing;
    }

    public List<HitV2JSON> getDocs() {
        return docs;
    }

    public void setDocs(List<HitV2JSON> docs) {
        this.docs = docs;
    }

    public List<DocRefJSON> getMissing() {
        return missing;
    }

    public void setMissing(List<DocRefJSON> missing) {
        this.missing = missing;
    }
}
