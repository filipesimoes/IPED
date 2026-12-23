package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "DocRef", description = "Reference to an IPED item within a specific source")
@JsonInclude(Include.NON_NULL)
public class DocRefJSON {

    @ApiModelProperty(value = "Source case identifier", required = true)
    private String source;

    @ApiModelProperty(value = "IPED item ID within the source", required = true)
    private Integer id;

    public DocRefJSON() {
    }

    public DocRefJSON(String source, Integer id) {
        this.source = source;
        this.id = id;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }
}
