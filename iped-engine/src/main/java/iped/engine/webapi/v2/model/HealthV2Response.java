package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "HealthV2Response", description = "Service health and runtime configuration status")
@JsonInclude(Include.NON_NULL)
public class HealthV2Response {

    @ApiModelProperty(value = "Service health status (e.g. 'ok')", required = true)
    private String status;

    @ApiModelProperty(value = "IPED application version", required = true)
    private String version;

    @ApiModelProperty(value = "Number of currently loaded cases", required = true)
    private int sourcesLoaded;

    @ApiModelProperty(value = "Whether --read-only mode is enabled", required = true)
    private boolean readOnly;

    @ApiModelProperty(value = "Whether Bearer token authentication is enabled", required = true)
    private boolean authEnabled;

    @ApiModelProperty(value = "Server uptime in milliseconds", required = true)
    private long uptimeMs;

    public HealthV2Response() {
    }

    public HealthV2Response(String status, String version, int sourcesLoaded, boolean readOnly, boolean authEnabled,
            long uptimeMs) {
        this.status = status;
        this.version = version;
        this.sourcesLoaded = sourcesLoaded;
        this.readOnly = readOnly;
        this.authEnabled = authEnabled;
        this.uptimeMs = uptimeMs;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public int getSourcesLoaded() {
        return sourcesLoaded;
    }

    public void setSourcesLoaded(int sourcesLoaded) {
        this.sourcesLoaded = sourcesLoaded;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    public boolean isAuthEnabled() {
        return authEnabled;
    }

    public void setAuthEnabled(boolean authEnabled) {
        this.authEnabled = authEnabled;
    }

    public long getUptimeMs() {
        return uptimeMs;
    }

    public void setUptimeMs(long uptimeMs) {
        this.uptimeMs = uptimeMs;
    }
}
