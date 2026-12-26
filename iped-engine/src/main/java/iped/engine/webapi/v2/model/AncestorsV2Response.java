package iped.engine.webapi.v2.model;

import java.util.List;

public class AncestorsV2Response {

    private String source;
    private int id;
    private List<HitV2JSON> ancestors;

    public AncestorsV2Response() {
    }

    public AncestorsV2Response(String source, int id, List<HitV2JSON> ancestors) {
        this.source = source;
        this.id = id;
        this.ancestors = ancestors;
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

    public List<HitV2JSON> getAncestors() {
        return ancestors;
    }

    public void setAncestors(List<HitV2JSON> ancestors) {
        this.ancestors = ancestors;
    }
}
