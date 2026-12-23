package iped.engine.webapi.v2.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "SourceStats", description = "Summary statistics for a loaded IPED case")
@JsonInclude(Include.NON_NULL)
public class SourceStatsJSON {

    @ApiModelProperty(value = "Source case identifier", required = true)
    private String id;

    @ApiModelProperty(value = "Filesystem path to the case directory", required = true)
    private String path;

    @ApiModelProperty(value = "Total number of indexed items (excluding synthetic tree nodes)", required = true)
    private int totalItems;

    @ApiModelProperty(value = "Evidence UUIDs present in this case", required = true)
    private List<String> evidenceUUIDs;

    @ApiModelProperty(value = "Lucene text analyzer version used to index this case", required = true)
    private int analyzerVersion;

    @ApiModelProperty(value = "Whether a Neo4j graph database directory exists in this case", required = true)
    private boolean hasNeo4j;

    @ApiModelProperty(value = "Whether an OCR results database file exists in this case", required = true)
    private boolean hasOcrDb;

    @ApiModelProperty(value = "Whether this case is an IPED report", required = true)
    private boolean isReport;

    public SourceStatsJSON() {
    }

    public SourceStatsJSON(String id, String path, int totalItems, List<String> evidenceUUIDs, int analyzerVersion,
            boolean hasNeo4j, boolean hasOcrDb, boolean isReport) {
        this.id = id;
        this.path = path;
        this.totalItems = totalItems;
        this.evidenceUUIDs = evidenceUUIDs;
        this.analyzerVersion = analyzerVersion;
        this.hasNeo4j = hasNeo4j;
        this.hasOcrDb = hasOcrDb;
        this.isReport = isReport;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public int getTotalItems() {
        return totalItems;
    }

    public void setTotalItems(int totalItems) {
        this.totalItems = totalItems;
    }

    public List<String> getEvidenceUUIDs() {
        return evidenceUUIDs;
    }

    public void setEvidenceUUIDs(List<String> evidenceUUIDs) {
        this.evidenceUUIDs = evidenceUUIDs;
    }

    public int getAnalyzerVersion() {
        return analyzerVersion;
    }

    public void setAnalyzerVersion(int analyzerVersion) {
        this.analyzerVersion = analyzerVersion;
    }

    public boolean isHasNeo4j() {
        return hasNeo4j;
    }

    public void setHasNeo4j(boolean hasNeo4j) {
        this.hasNeo4j = hasNeo4j;
    }

    public boolean isHasOcrDb() {
        return hasOcrDb;
    }

    public void setHasOcrDb(boolean hasOcrDb) {
        this.hasOcrDb = hasOcrDb;
    }

    public boolean isReport() {
        return isReport;
    }

    public void setReport(boolean isReport) {
        this.isReport = isReport;
    }
}
