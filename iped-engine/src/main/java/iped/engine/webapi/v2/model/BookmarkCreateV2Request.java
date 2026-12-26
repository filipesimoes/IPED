package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class BookmarkCreateV2Request {

    private String comment;
    private Boolean inReport;
    private List<String> sources;

    public BookmarkCreateV2Request() {
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public Boolean getInReport() {
        return inReport;
    }

    public void setInReport(Boolean inReport) {
        this.inReport = inReport;
    }

    public List<String> getSources() {
        return sources;
    }

    public void setSources(List<String> sources) {
        this.sources = sources;
    }
}
