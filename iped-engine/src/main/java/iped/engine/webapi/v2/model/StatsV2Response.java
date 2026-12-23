package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "StatsV2Response", description = "Aggregated statistics across all loaded IPED cases")
@JsonInclude(Include.NON_NULL)
public class StatsV2Response {

    @ApiModelProperty(value = "Number of loaded cases", required = true)
    private int totalSources;

    @ApiModelProperty(value = "Total items across all loaded cases", required = true)
    private long totalItems;

    @ApiModelProperty(value = "Total distinct bookmarks across all loaded cases", required = true)
    private int totalBookmarks;

    @ApiModelProperty(value = "Total selected/checked items across all loaded cases", required = true)
    private long totalSelected;

    @ApiModelProperty(value = "Per-source summary statistics", required = true)
    private List<SourceStatsJSON> sources;

    @ApiModelProperty(value = "Top leaf categories ranked by item count", required = true)
    private List<CategoryCountJSON> topCategories;

    public StatsV2Response() {
    }

    public StatsV2Response(int totalSources, long totalItems, int totalBookmarks, long totalSelected,
            List<SourceStatsJSON> sources, List<CategoryCountJSON> topCategories) {
        this.totalSources = totalSources;
        this.totalItems = totalItems;
        this.totalBookmarks = totalBookmarks;
        this.totalSelected = totalSelected;
        this.sources = sources;
        this.topCategories = topCategories;
    }

    public int getTotalSources() {
        return totalSources;
    }

    public void setTotalSources(int totalSources) {
        this.totalSources = totalSources;
    }

    public long getTotalItems() {
        return totalItems;
    }

    public void setTotalItems(long totalItems) {
        this.totalItems = totalItems;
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

    public List<SourceStatsJSON> getSources() {
        return sources;
    }

    public void setSources(List<SourceStatsJSON> sources) {
        this.sources = sources;
    }

    public List<CategoryCountJSON> getTopCategories() {
        return topCategories;
    }

    public void setTopCategories(List<CategoryCountJSON> topCategories) {
        this.topCategories = topCategories;
    }
}
