package iped.engine.webapi.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Constants, error codes, version negotiation, and JSON-RPC 2.0 / MCP envelope helpers.
 */
public final class McpProtocol {

    public static final String JSONRPC_VERSION = "2.0";

    public static final String VERSION_2025_06_18 = "2025-06-18";
    public static final String VERSION_2025_03_26 = "2025-03-26";
    public static final String VERSION_2024_11_05 = "2024-11-05";

    public static final String DEFAULT_PROTOCOL_VERSION = VERSION_2025_06_18;
    public static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version";

    public static final String SERVER_NAME = "iped-mcp-server";

    // Standard JSON-RPC 2.0 error codes
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    private McpProtocol() {
    }

    /**
     * Negotiates the MCP protocol version:
     * <ul>
     *   <li>{@code 2025-06-18} when client requests {@code 2025-06-18} or newer (or omits version)</li>
     *   <li>{@code 2025-03-26} when client requests {@code 2025-03-26} (or between 2025-03-26 and 2025-06-18)</li>
     *   <li>{@code 2024-11-05} for backwards compatibility with older clients</li>
     * </ul>
     */
    public static String negotiateProtocolVersion(String requested) {
        if (requested == null || requested.isBlank()) {
            return VERSION_2025_06_18;
        }
        String trimmed = requested.trim();
        if (trimmed.compareTo(VERSION_2025_06_18) >= 0) {
            return VERSION_2025_06_18;
        }
        if (trimmed.compareTo(VERSION_2025_03_26) >= 0) {
            return VERSION_2025_03_26;
        }
        return VERSION_2024_11_05;
    }

    public static boolean isSupportedProtocolVersion(String version) {
        if (version == null) {
            return false;
        }
        String trimmed = version.trim();
        return VERSION_2025_06_18.equals(trimmed)
                || VERSION_2025_03_26.equals(trimmed)
                || VERSION_2024_11_05.equals(trimmed);
    }

    public static ObjectNode successResponse(ObjectMapper mapper, JsonNode id, JsonNode result) {
        ObjectNode resp = mapper.createObjectNode();
        resp.put("jsonrpc", JSONRPC_VERSION);
        resp.set("id", id != null ? id : NullNode.getInstance());
        resp.set("result", result != null ? result : mapper.createObjectNode());
        return resp;
    }

    public static ObjectNode errorResponse(ObjectMapper mapper, JsonNode id, int code, String message) {
        ObjectNode resp = mapper.createObjectNode();
        resp.put("jsonrpc", JSONRPC_VERSION);
        resp.set("id", id != null ? id : NullNode.getInstance());
        ObjectNode err = mapper.createObjectNode();
        err.put("code", code);
        err.put("message", message != null ? message : "Unknown error");
        resp.set("error", err);
        return resp;
    }

    public static ObjectNode toolSuccess(ObjectMapper mapper, String jsonText) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode content = mapper.createArrayNode();
        ObjectNode textItem = mapper.createObjectNode();
        textItem.put("type", "text");
        textItem.put("text", jsonText != null ? jsonText : "");
        content.add(textItem);
        result.set("content", content);
        result.put("isError", false);
        return result;
    }

    public static ObjectNode toolError(ObjectMapper mapper, String errorMessage) {
        ObjectNode result = mapper.createObjectNode();
        ArrayNode content = mapper.createArrayNode();
        ObjectNode textItem = mapper.createObjectNode();
        textItem.put("type", "text");
        textItem.put("text", errorMessage != null && !errorMessage.isBlank() ? errorMessage : "Tool execution failed");
        content.add(textItem);
        result.set("content", content);
        result.put("isError", true);
        return result;
    }

    /**
     * Protocol-level JSON-RPC error mapped directly to a JSON-RPC {@code error} object.
     */
    public static final class McpRpcException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int code;

        public McpRpcException(int code, String message) {
            super(message);
            this.code = code;
        }

        public McpRpcException(int code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public int getCode() {
            return code;
        }
    }
}
