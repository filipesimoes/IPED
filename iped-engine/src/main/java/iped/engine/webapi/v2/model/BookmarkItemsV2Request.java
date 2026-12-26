package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class BookmarkItemsV2Request {

    private List<DocRefJSON> docs;
    private String action;

    public BookmarkItemsV2Request() {
    }

    public List<DocRefJSON> getDocs() {
        return docs;
    }

    public void setDocs(List<DocRefJSON> docs) {
        this.docs = docs;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }
}
