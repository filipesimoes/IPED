package iped.engine.webapi.v2.model;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class BookmarkInfoV2JSON {

    private String name;
    private long count;
    private Map<String, Integer> countsBySource;
    private String comment;
    private boolean inReport;
    private String color;

    public BookmarkInfoV2JSON() {
    }

    public BookmarkInfoV2JSON(String name, long count, Map<String, Integer> countsBySource, String comment,
            boolean inReport, String color) {
        this.name = name;
        this.count = count;
        this.countsBySource = countsBySource;
        this.comment = comment;
        this.inReport = inReport;
        this.color = color;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public long getCount() {
        return count;
    }

    public void setCount(long count) {
        this.count = count;
    }

    public Map<String, Integer> getCountsBySource() {
        return countsBySource;
    }

    public void setCountsBySource(Map<String, Integer> countsBySource) {
        this.countsBySource = countsBySource;
    }

    public String getComment() {
        return comment;
    }

    public void setComment(String comment) {
        this.comment = comment;
    }

    public boolean isInReport() {
        return inReport;
    }

    public void setInReport(boolean inReport) {
        this.inReport = inReport;
    }

    public String getColor() {
        return color;
    }

    public void setColor(String color) {
        this.color = color;
    }
}
