package iped.engine.webapi.v2.model;

import java.util.Map;

public class BookmarkMutationV2Response {

    private String name;
    private String action;
    private long matched;
    private long modified;
    private long count;
    private Map<String, Integer> countsBySource;

    public BookmarkMutationV2Response() {
    }

    public BookmarkMutationV2Response(String name, String action, long matched, long modified, long count,
            Map<String, Integer> countsBySource) {
        this.name = name;
        this.action = action;
        this.matched = matched;
        this.modified = modified;
        this.count = count;
        this.countsBySource = countsBySource;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public long getMatched() {
        return matched;
    }

    public void setMatched(long matched) {
        this.matched = matched;
    }

    public long getModified() {
        return modified;
    }

    public void setModified(long modified) {
        this.modified = modified;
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
}
