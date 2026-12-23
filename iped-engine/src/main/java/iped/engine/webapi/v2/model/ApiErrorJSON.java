package iped.engine.webapi.v2.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;

@ApiModel(value = "ApiError", description = "Standardized JSON error response")
@JsonInclude(Include.NON_NULL)
public class ApiErrorJSON {

    @ApiModelProperty(value = "Short error identifier or HTTP reason phrase", required = true)
    private String error;

    @ApiModelProperty(value = "Human-readable error message", required = true)
    private String message;

    @ApiModelProperty(value = "HTTP status code", required = true)
    private int status;

    @ApiModelProperty(value = "Request path that triggered the error")
    private String path;

    public ApiErrorJSON() {
    }

    public ApiErrorJSON(String error, String message, int status, String path) {
        this.error = error;
        this.message = message;
        this.status = status;
        this.path = path;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public int getStatus() {
        return status;
    }

    public void setStatus(int status) {
        this.status = status;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }
}
