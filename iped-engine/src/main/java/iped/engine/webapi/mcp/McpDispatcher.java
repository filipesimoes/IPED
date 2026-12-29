package iped.engine.webapi.mcp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.engine.Version;
import iped.engine.webapi.mcp.McpProtocol.McpRpcException;

/**
 * Shared thread-safe JSON-RPC 2.0 / MCP dispatcher used by both Streamable HTTP ({@link McpResource})
 * and STDIO ({@link McpStdioServer}) transports.
 */
public final class McpDispatcher {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpDispatcher.class);

    private static final String SERVER_INSTRUCTIONS = "IPED Digital Forensics MCP Server. "
            + "Inspect case scope before searching: start with iped_get_case_stats, iped_get_category_tree, "
            + "and iped_list_fields (or resources iped://case/stats, iped://categories/tree, iped://schema/fields) "
            + "to discover loaded sourceIDs, populated categories, and sortable/facetable fields. "
            + "Use iped_aggregate_facets to profile distributions, iped_search with structured filters and minimal "
            + "field projection for top-K retrieval, and paginated iped_read_document_text / iped_read_document_preview "
            + "to inspect item content. Refer to prompt iped_forensic_query_guide for IPED Lucene syntax details.";

    public record DispatchOutcome(String responseJson, String negotiatedProtocolVersion, String auditSummary) {
    }

    private final ObjectMapper mapper;
    private final McpTools tools;
    private final McpResources resources;
    private final McpPrompts prompts;

    public static McpDispatcher createDefault() {
        return new McpDispatcher(new ObjectMapper());
    }

    public McpDispatcher(ObjectMapper mapper) {
        this.mapper = mapper != null ? mapper : new ObjectMapper();
        this.tools = new McpTools(this.mapper);
        this.resources = new McpResources(this.mapper, this.tools);
        this.prompts = new McpPrompts(this.mapper);
    }

    public DispatchOutcome dispatch(String rawPayload) {
        if (rawPayload == null || rawPayload.isBlank()) {
            return errorOutcome(null, McpProtocol.PARSE_ERROR, "Parse error: empty JSON payload", "mcp=parse_error");
        }

        JsonNode root;
        try {
            root = mapper.readTree(rawPayload);
        } catch (JsonProcessingException e) {
            return errorOutcome(null, McpProtocol.PARSE_ERROR,
                    "Parse error: malformed JSON (" + e.getOriginalMessage() + ")", "mcp=parse_error");
        }

        if (root == null) {
            return errorOutcome(null, McpProtocol.PARSE_ERROR, "Parse error: empty JSON payload", "mcp=parse_error");
        }

        if (root.isArray()) {
            return dispatchBatch((ArrayNode) root);
        }
        if (root.isObject()) {
            SingleResult single = dispatchSingleObject((ObjectNode) root);
            if (single.response() == null) {
                return new DispatchOutcome(null, single.negotiatedVersion(), single.auditSummary());
            }
            return new DispatchOutcome(serializeCompact(single.response()), single.negotiatedVersion(),
                    single.auditSummary());
        }

        return errorOutcome(null, McpProtocol.INVALID_REQUEST,
                "Invalid Request: JSON-RPC message must be an object or array", "mcp=invalid_request");
    }

    private DispatchOutcome dispatchBatch(ArrayNode batch) {
        if (batch.isEmpty()) {
            return errorOutcome(null, McpProtocol.INVALID_REQUEST,
                    "Invalid Request: empty JSON-RPC batch array", "mcp=batch[0]");
        }

        ArrayNode responses = mapper.createArrayNode();
        String negotiatedVersion = null;
        for (JsonNode elem : batch) {
            if (elem == null || !elem.isObject()) {
                responses.add(McpProtocol.errorResponse(mapper, null, McpProtocol.INVALID_REQUEST,
                        "Invalid Request: batch element must be a JSON object"));
                continue;
            }
            SingleResult single = dispatchSingleObject((ObjectNode) elem);
            if (single.negotiatedVersion() != null) {
                negotiatedVersion = single.negotiatedVersion();
            }
            if (single.response() != null) {
                responses.add(single.response());
            }
        }

        String summary = "mcp=batch[" + batch.size() + "]";
        if (responses.isEmpty()) {
            return new DispatchOutcome(null, negotiatedVersion, summary);
        }
        return new DispatchOutcome(serializeCompact(responses), negotiatedVersion, summary);
    }

    private SingleResult dispatchSingleObject(ObjectNode msg) {
        boolean hasId = msg.has("id");
        JsonNode id = hasId ? msg.get("id") : null;

        if (hasId && id != null && !id.isTextual() && !id.isNumber() && !id.isNull()) {
            return new SingleResult(
                    McpProtocol.errorResponse(mapper, null, McpProtocol.INVALID_REQUEST,
                            "Invalid Request: 'id' must be a string, number, or null"),
                    null, "mcp=invalid_request");
        }

        JsonNode jsonrpcNode = msg.get("jsonrpc");
        if (jsonrpcNode == null || !jsonrpcNode.isTextual()
                || !McpProtocol.JSONRPC_VERSION.equals(jsonrpcNode.asText())) {
            return new SingleResult(
                    McpProtocol.errorResponse(mapper, id, McpProtocol.INVALID_REQUEST,
                            "Invalid Request: 'jsonrpc' must be \"2.0\""),
                    null, "mcp=invalid_request");
        }

        JsonNode methodNode = msg.get("method");
        if (methodNode == null || !methodNode.isTextual() || methodNode.asText().isBlank()) {
            return new SingleResult(
                    McpProtocol.errorResponse(mapper, id, McpProtocol.INVALID_REQUEST,
                            "Invalid Request: missing or non-string 'method'"),
                    null, "mcp=invalid_request");
        }

        String method = methodNode.asText().trim();
        JsonNode params = msg.get("params");

        // Notifications (messages without an 'id' member) must never emit a JSON-RPC response
        if (!hasId) {
            if ("notifications/initialized".equals(method) || "notifications/cancelled".equals(method)) {
                return new SingleResult(null, null, "mcp=" + method);
            }
            return new SingleResult(null, null, "mcp=" + method);
        }

        String auditSummary = buildAuditSummary(method, params);
        try {
            return switch (method) {
                case "initialize" -> handleInitialize(id, params);
                case "ping" -> new SingleResult(McpProtocol.successResponse(mapper, id, mapper.createObjectNode()),
                        null, auditSummary);
                case "tools/list" -> new SingleResult(McpProtocol.successResponse(mapper, id, tools.listTools()),
                        null, auditSummary);
                case "tools/call" -> new SingleResult(McpProtocol.successResponse(mapper, id, tools.callTool(params)),
                        null, auditSummary);
                case "resources/list" -> new SingleResult(
                        McpProtocol.successResponse(mapper, id, resources.listResources()), null, auditSummary);
                case "resources/templates/list" -> new SingleResult(
                        McpProtocol.successResponse(mapper, id, resources.listResourceTemplates()), null, auditSummary);
                case "resources/read" -> new SingleResult(
                        McpProtocol.successResponse(mapper, id, resources.readResource(params)), null, auditSummary);
                case "prompts/list" -> new SingleResult(
                        McpProtocol.successResponse(mapper, id, prompts.listPrompts()), null, auditSummary);
                case "prompts/get" -> new SingleResult(
                        McpProtocol.successResponse(mapper, id, prompts.getPrompt(params)), null, auditSummary);
                default -> new SingleResult(
                        McpProtocol.errorResponse(mapper, id, McpProtocol.METHOD_NOT_FOUND,
                                "Method not found: '" + method + "'"),
                        null, auditSummary);
            };
        } catch (McpRpcException e) {
            return new SingleResult(McpProtocol.errorResponse(mapper, id, e.getCode(), e.getMessage()),
                    null, auditSummary);
        } catch (Throwable t) {
            LOGGER.error("Unhandled internal error dispatching MCP method '{}'", method, t);
            return new SingleResult(
                    McpProtocol.errorResponse(mapper, id, McpProtocol.INTERNAL_ERROR, "Internal server error"),
                    null, auditSummary);
        }
    }

    private SingleResult handleInitialize(JsonNode id, JsonNode params) {
        String requestedVersion = null;
        if (params != null && !params.isNull()) {
            if (!params.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, "initialize 'params' must be a JSON object");
            }
            JsonNode verNode = params.get("protocolVersion");
            if (verNode != null && !verNode.isNull()) {
                if (!verNode.isTextual()) {
                    throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                            "initialize 'protocolVersion' must be a string");
                }
                requestedVersion = verNode.asText();
            }
        }

        String negotiated = McpProtocol.negotiateProtocolVersion(requestedVersion);

        ObjectNode capabilities = mapper.createObjectNode();
        ObjectNode toolsCap = mapper.createObjectNode();
        toolsCap.put("listChanged", false);
        capabilities.set("tools", toolsCap);

        ObjectNode resourcesCap = mapper.createObjectNode();
        resourcesCap.put("subscribe", false);
        resourcesCap.put("listChanged", false);
        capabilities.set("resources", resourcesCap);

        ObjectNode promptsCap = mapper.createObjectNode();
        promptsCap.put("listChanged", false);
        capabilities.set("prompts", promptsCap);

        ObjectNode serverInfo = mapper.createObjectNode();
        serverInfo.put("name", McpProtocol.SERVER_NAME);
        serverInfo.put("version", Version.APP_VERSION);

        ObjectNode result = mapper.createObjectNode();
        result.put("protocolVersion", negotiated);
        result.set("capabilities", capabilities);
        result.set("serverInfo", serverInfo);
        result.put("instructions", SERVER_INSTRUCTIONS);

        return new SingleResult(McpProtocol.successResponse(mapper, id, result), negotiated, "mcp=initialize");
    }

    private String buildAuditSummary(String method, JsonNode params) {
        if ("tools/call".equals(method)) {
            return tools.buildAuditSummary(params);
        }
        if ("resources/read".equals(method) && params != null && params.hasNonNull("uri")) {
            return "mcp=resources/read uri=" + params.get("uri").asText().replace('\r', ' ').replace('\n', ' ').trim();
        }
        if ("prompts/get".equals(method) && params != null && params.hasNonNull("name")) {
            return "mcp=prompts/get name=" + params.get("name").asText().replace('\r', ' ').replace('\n', ' ').trim();
        }
        return "mcp=" + method;
    }

    private DispatchOutcome errorOutcome(JsonNode id, int code, String message, String auditSummary) {
        ObjectNode err = McpProtocol.errorResponse(mapper, id, code, message);
        return new DispatchOutcome(serializeCompact(err), null, auditSummary);
    }

    private String serializeCompact(JsonNode node) {
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize JSON-RPC response", e);
        }
    }

    private record SingleResult(ObjectNode response, String negotiatedVersion, String auditSummary) {
    }
}
