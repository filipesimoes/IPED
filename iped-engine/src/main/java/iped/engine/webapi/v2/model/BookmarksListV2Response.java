package iped.engine.webapi.v2.model;

import java.util.List;

public class BookmarksListV2Response {

    private int totalBookmarks;
    private long totalSelected;
    private List<BookmarkInfoV2JSON> bookmarks;

    public BookmarksListV2Response() {
    }

    public BookmarksListV2Response(int totalBookmarks, long totalSelected, List<BookmarkInfoV2JSON> bookmarks) {
        this.totalBookmarks = totalBookmarks;
        this.totalSelected = totalSelected;
        this.bookmarks = bookmarks;
    }

    public int getTotalBookmarks() {
        return totalBookmarks;
    }

    public void setTotalBookmarks(int totalBookmarks) {
        this.totalBookmarks = totalBookmarks;
    }

    public long getTotalSelected() {
        return totalSelected;
    }

    public void setTotalSelected(long totalSelected) {
        this.totalSelected = totalSelected;
    }

    public List<BookmarkInfoV2JSON> getBookmarks() {
        return bookmarks;
    }

    public void setBookmarks(List<BookmarkInfoV2JSON> bookmarks) {
        this.bookmarks = bookmarks;
    }
}
