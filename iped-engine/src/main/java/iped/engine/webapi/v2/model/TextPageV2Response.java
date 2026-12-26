package iped.engine.webapi.v2.model;

public class TextPageV2Response {

    private String source;
    private int id;
    private long offset;
    private int length;
    private long totalChars;
    private boolean hasMore;
    private String text;

    public TextPageV2Response() {
    }

    public TextPageV2Response(String source, int id, long offset, int length, long totalChars, boolean hasMore,
            String text) {
        this.source = source;
        this.id = id;
        this.offset = offset;
        this.length = length;
        this.totalChars = totalChars;
        this.hasMore = hasMore;
        this.text = text;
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

    public long getOffset() {
        return offset;
    }

    public void setOffset(long offset) {
        this.offset = offset;
    }

    public int getLength() {
        return length;
    }

    public void setLength(int length) {
        this.length = length;
    }

    public long getTotalChars() {
        return totalChars;
    }

    public void setTotalChars(long totalChars) {
        this.totalChars = totalChars;
    }

    public boolean isHasMore() {
        return hasMore;
    }

    public void setHasMore(boolean hasMore) {
        this.hasMore = hasMore;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }
}
