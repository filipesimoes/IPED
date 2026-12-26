package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.ALWAYS)
public class ParentDocV2Response {

    private String source;
    private int id;
    private Integer parentId;
    private HitV2JSON parent;

    public ParentDocV2Response() {
    }

    public ParentDocV2Response(String source, int id, Integer parentId, HitV2JSON parent) {
        this.source = source;
        this.id = id;
        this.parentId = parentId;
        this.parent = parent;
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

    public Integer getParentId() {
        return parentId;
    }

    public void setParentId(Integer parentId) {
        this.parentId = parentId;
    }

    public HitV2JSON getParent() {
        return parent;
    }

    public void setParent(HitV2JSON parent) {
        this.parent = parent;
    }
}
