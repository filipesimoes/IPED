package iped.engine.webapi.mcp;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.ws.rs.NotFoundException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.engine.webapi.mcp.McpProtocol.McpRpcException;
import iped.engine.webapi.v2.model.BookmarksListV2Response;
import iped.engine.webapi.v2.model.CategoryNodeJSON;
import iped.engine.webapi.v2.model.StatsV2Response;
import iped.engine.webapi.v2.model.TextPageV2Response;
import iped.engine.webapi.v2.service.BookmarksV2Service;
import iped.engine.webapi.v2.service.CategoriesV2Service;
import iped.engine.webapi.v2.service.StatsV2Service;
import iped.engine.webapi.v2.service.TextExtractionService;

/**
 * MCP Resources and Resource Templates provider backed in-process by IPED Web API v2 services.
 */
final class McpResources {

    static final String URI_CASE_STATS = "iped://case/stats";
    static final String URI_SCHEMA_FIELDS = "iped://schema/fields";
    static final String URI_CATEGORIES_TREE = "iped://categories/tree";
    static final String URI_BOOKMARKS = "iped://bookmarks";
    static final String TEMPLATE_DOC_TEXT = "iped://sources/{sourceID}/docs/{id}/text";

    private static final Pattern DOC_TEXT_PATTERN = Pattern.compile("^iped://sources/([^/]+)/docs/([0-9]+)/text$");

    private final ObjectMapper mapper;
    private final McpTools tools;

    McpResources(ObjectMapper mapper, McpTools tools) {
        this.mapper = mapper;
        this.tools = tools;
    }

    ObjectNode listResources() {
        ArrayNode resources = mapper.createArrayNode();
        resources.add(resourceDef(URI_CASE_STATS, "case-stats", "IPED Case Statistics",
                "General statistics, loaded sources, and top leaf categories for all loaded IPED cases.",
                "application/json"));
        resources.add(resourceDef(URI_SCHEMA_FIELDS, "schema-fields", "IPED Field Schema",
                "Consolidated catalog of indexed, stored, sortable, and facetable fields across loaded cases.",
                "application/json"));
        resources.add(resourceDef(URI_CATEGORIES_TREE, "categories-tree", "IPED Category Tree",
                "Hierarchical tree of non-empty forensic categories with precomputed item counts.",
                "application/json"));
        resources.add(resourceDef(URI_BOOKMARKS, "bookmarks", "IPED Bookmarks",
                "Current list of bookmarks across loaded cases with item counts and metadata.",
                "application/json"));

        ObjectNode result = mapper.createObjectNode();
        result.set("resources", resources);
        return result;
    }

    ObjectNode listResourceTemplates() {
        ArrayNode templates = mapper.createArrayNode();
        ObjectNode docText = mapper.createObjectNode();
        docText.put("uriTemplate", TEMPLATE_DOC_TEXT);
        docText.put("name", "document-text");
        docText.put("title", "IPED Document Extracted Text");
        docText.put("description",
                "First page (offset=0, length=16384) of extracted plain text for a document, prefixed with a header showing totalChars and hasMore.");
        docText.put("mimeType", "text/plain");
        templates.add(docText);

        ObjectNode result = mapper.createObjectNode();
        result.set("resourceTemplates", templates);
        return result;
    }

    ObjectNode readResource(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "resources/read requires a JSON object 'params'");
        }
        JsonNode uriNode = params.get("uri");
        if (uriNode == null || !uriNode.isTextual() || uriNode.asText().isBlank()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "resources/read requires a non-empty string 'uri'");
        }
        String uri = uriNode.asText().trim();

        try {
            if (URI_CASE_STATS.equals(uri)) {
                StatsV2Response stats = StatsV2Service.getStats(McpTools.DEFAULT_TOP_CATEGORIES);
                return singleContent(uri, "application/json", mapper.writeValueAsString(stats));
            }
            if (URI_SCHEMA_FIELDS.equals(uri)) {
                ObjectNode fields = tools.buildFieldSchemaPayload(null, null, false);
                return singleContent(uri, "application/json", mapper.writeValueAsString(fields));
            }
            if (URI_CATEGORIES_TREE.equals(uri)) {
                CategoryNodeJSON tree = CategoriesV2Service.getTree(null, true);
                return singleContent(uri, "application/json", mapper.writeValueAsString(tree));
            }
            if (URI_BOOKMARKS.equals(uri)) {
                BookmarksListV2Response bookmarks = BookmarksV2Service.listBookmarks();
                return singleContent(uri, "application/json", mapper.writeValueAsString(bookmarks));
            }

            Matcher m = DOC_TEXT_PATTERN.matcher(uri);
            if (m.matches()) {
                String sourceID = URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
                int id;
                try {
                    id = Integer.parseInt(m.group(2));
                } catch (NumberFormatException e) {
                    throw new McpRpcException(McpProtocol.METHOD_NOT_FOUND, "Resource not found: " + uri);
                }
                TextPageV2Response page = TextExtractionService.getTextPage(sourceID, id, 0L,
                        McpTools.DEFAULT_TEXT_LENGTH);
                StringBuilder sb = new StringBuilder();
                sb.append("source: ").append(page.getSource())
                        .append(" | id: ").append(page.getId())
                        .append(" | offset: ").append(page.getOffset())
                        .append(" | length: ").append(page.getLength())
                        .append(" | totalChars: ").append(page.getTotalChars())
                        .append(" | hasMore: ").append(page.isHasMore());
                if (page.isHasMore()) {
                    sb.append(" | nextOffset: ").append(page.getOffset() + page.getLength());
                }
                sb.append("\n---\n");
                sb.append(page.getText() != null ? page.getText() : "");
                return singleContent(uri, "text/plain", sb.toString());
            }

            throw new McpRpcException(McpProtocol.METHOD_NOT_FOUND, "Resource not found: " + uri);
        } catch (NotFoundException e) {
            throw new McpRpcException(McpProtocol.METHOD_NOT_FOUND,
                    e.getMessage() != null ? e.getMessage() : ("Resource not found: " + uri), e);
        } catch (McpRpcException e) {
            throw e;
        } catch (IOException e) {
            throw new McpRpcException(McpProtocol.INTERNAL_ERROR,
                    "Failed to read resource '" + uri + "': " + e.getMessage(), e);
        }
    }

    private ObjectNode resourceDef(String uri, String name, String title, String description, String mimeType) {
        ObjectNode node = mapper.createObjectNode();
        node.put("uri", uri);
        node.put("name", name);
        node.put("title", title);
        node.put("description", description);
        node.put("mimeType", mimeType);
        return node;
    }

    private ObjectNode singleContent(String uri, String mimeType, String text) {
        ObjectNode item = mapper.createObjectNode();
        item.put("uri", uri);
        item.put("mimeType", mimeType);
        item.put("text", text);
        ObjectNode result = mapper.createObjectNode();
        result.set("contents", mapper.createArrayNode().add(item));
        return result;
    }
}
