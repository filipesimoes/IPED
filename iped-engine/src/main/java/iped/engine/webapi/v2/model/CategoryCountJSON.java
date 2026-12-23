package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "CategoryCount", description = "Leaf category item count summary")
@JsonInclude(Include.NON_NULL)
public class CategoryCountJSON {

    @ApiModelProperty(value = "Internal leaf category name", required = true)
    private String name;

    @ApiModelProperty(value = "Localized leaf category display name", required = true)
    private String localizedName;

    @ApiModelProperty(value = "Number of items in this leaf category", required = true)
    private long count;

    public CategoryCountJSON() {
    }

    public CategoryCountJSON(String name, String localizedName, long count) {
        this.name = name;
        this.localizedName = localizedName;
        this.count = count;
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
}
