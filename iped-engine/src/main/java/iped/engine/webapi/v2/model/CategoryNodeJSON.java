package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "CategoryNode", description = "Hierarchical category node with item count")
@JsonInclude(Include.NON_NULL)
public class CategoryNodeJSON {

    @ApiModelProperty(value = "Internal category name", required = true)
    private String name;

    @ApiModelProperty(value = "Localized category display name", required = true)
    private String localizedName;

    @ApiModelProperty(value = "Number of items in this category (including descendants for parent nodes)", required = true)
    private long count;

    @ApiModelProperty(value = "Child categories", required = true)
    private List<CategoryNodeJSON> children;

    public CategoryNodeJSON() {
    }

    public CategoryNodeJSON(String name, String localizedName, long count, List<CategoryNodeJSON> children) {
        this.name = name;
        this.localizedName = localizedName;
        this.count = count;
        this.children = children;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getLocalizedName() {
        return localizedName;
    }

    public void setLocalizedName(String localizedName) {
        this.localizedName = localizedName;
    }

    public long getCount() {
        return count;
    }

    public void setCount(long count) {
        this.count = count;
    }

    public List<CategoryNodeJSON> getChildren() {
        return children;
    }

    public void setChildren(List<CategoryNodeJSON> children) {
        this.children = children;
    }
}
