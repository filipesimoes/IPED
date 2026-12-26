package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class BookmarkCommentV2Request {

    private String comment;

    public BookmarkCommentV2Request() {
    }

    public BookmarkCommentV2Request(String comment) {
        this.comment = comment;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }
}
