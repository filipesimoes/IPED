package iped.engine.webapi.mcp;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.ws.rs.BadRequestException;
import javax.ws.rs.WebApplicationException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.engine.webapi.Main;
import iped.engine.webapi.mcp.McpProtocol.McpRpcException;
import iped.engine.webapi.v2.model.BookmarkApplyQueryV2Request;
import iped.engine.webapi.v2.model.BookmarkCommentV2Request;
import iped.engine.webapi.v2.model.BookmarkCreateV2Request;
import iped.engine.webapi.v2.model.BookmarkInfoV2JSON;
import iped.engine.webapi.v2.model.BookmarkItemsV2Request;
import iped.engine.webapi.v2.model.BookmarkMutationV2Response;
import iped.engine.webapi.v2.model.BookmarksListV2Response;
import iped.engine.webapi.v2.model.CategoryNodeJSON;
import iped.engine.webapi.v2.model.DocsV2Request;
import iped.engine.webapi.v2.model.DocsV2Response;
import iped.engine.webapi.v2.model.FacetSpecJSON;
import iped.engine.webapi.v2.model.FacetsV2Request;
import iped.engine.webapi.v2.model.FacetsV2Response;
import iped.engine.webapi.v2.model.SearchV2Request;
import iped.engine.webapi.v2.model.SearchV2Response;
import iped.engine.webapi.v2.model.StatsV2Response;
import iped.engine.webapi.v2.model.TextPageV2Response;
import iped.engine.webapi.v2.service.BookmarksV2Service;
import iped.engine.webapi.v2.service.CategoriesV2Service;
import iped.engine.webapi.v2.service.DocsV2Service;
import iped.engine.webapi.v2.service.FacetsV2Service;
import iped.engine.webapi.v2.service.PreviewV2Service;
import iped.engine.webapi.v2.service.PreviewV2Service.PreviewReadResult;
import iped.engine.webapi.v2.service.RelationV2Service;
import iped.engine.webapi.v2.service.SchemaInspector;
import iped.engine.webapi.v2.service.SchemaInspector.FieldSchemaInfo;
import iped.engine.webapi.v2.service.SearchV2Service;
import iped.engine.webapi.v2.service.StatsV2Service;
import iped.engine.webapi.v2.service.TextExtractionService;
import iped.exception.ParseException;
import iped.exception.QueryNodeException;

/**
 * Registry and in-process executor for all 15 IPED MCP tools (10 read-only + 5 bookmark mutations).
 */
final class McpTools {

    static final int DEFAULT_TOP_CATEGORIES = 15;
    static final int MAX_TOP_CATEGORIES = 200;

    static final int DEFAULT_SEARCH_LIMIT = 25;
    static final int MAX_SEARCH_LIMIT = 100;

    static final int DEFAULT_FACET_LIMIT = 20;
    static final int MAX_FACET_LIMIT = 200;

    static final int MAX_DOCS_BATCH = 100;

    static final int DEFAULT_TEXT_LENGTH = 16_384;
    static final int MAX_TEXT_LENGTH = 65_536;

    @FunctionalInterface
    private interface ToolHandler {
        Object execute(ObjectNode args) throws Exception;
    }

    private record ToolDef(String name, String title, String description, boolean mutating,
            ObjectNode inputSchema, ObjectNode annotations, ToolHandler handler) {
    }

    private final ObjectMapper mapper;
    private final ObjectMapper lenientMapper;
    private final Map<String, ToolDef> tools = new LinkedHashMap<>();

    McpTools(ObjectMapper mapper) {
        this.mapper = mapper;
        this.lenientMapper = mapper.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        registerAllTools();
    }

    ObjectNode listTools() {
        boolean readOnly = Main.getSecurityConfig().isReadOnly();
        ArrayNode arr = mapper.createArrayNode();
        for (ToolDef def : tools.values()) {
            if (readOnly && def.mutating()) {
                continue;
            }
            ObjectNode t = mapper.createObjectNode();
            t.put("name", def.name());
            t.put("title", def.title());
            t.put("description", def.description());
            t.set("inputSchema", def.inputSchema());
            t.set("annotations", def.annotations());
            arr.add(t);
        }
        ObjectNode out = mapper.createObjectNode();
        out.set("tools", arr);
        return out;
    }

    String buildAuditSummary(JsonNode params) {
        if (params == null || !params.isObject()) {
            return "mcp=tools/call";
        }
        String toolName = params.path("name").asText("");
        if (toolName.isBlank()) {
            return "mcp=tools/call";
        }
        StringBuilder sb = new StringBuilder("mcp=tools/call tool=").append(sanitizeAuditToken(toolName));
        JsonNode args = params.get("arguments");
        if (args != null && args.isObject()) {
            if (args.hasNonNull("query") && !args.get("query").asText().isBlank()) {
                sb.append(" q=").append(sanitizeAuditToken(args.get("query").asText()));
            }
            if (args.hasNonNull("sourceID") && !args.get("sourceID").asText().isBlank()) {
                sb.append(" source=").append(sanitizeAuditToken(args.get("sourceID").asText()));
            }
            if (args.hasNonNull("id") && args.get("id").isIntegralNumber()) {
                sb.append(" id=").append(args.get("id").asInt());
            }
            if (args.hasNonNull("relation") && !args.get("relation").asText().isBlank()) {
                sb.append(" rel=").append(sanitizeAuditToken(args.get("relation").asText()));
            }
            if (args.hasNonNull("docs") && args.get("docs").isArray()) {
                sb.append(" docs=").append(args.get("docs").size());
            }
            if (args.hasNonNull("name") && !args.get("name").asText().isBlank()) {
                sb.append(" bookmark=").append(sanitizeAuditToken(args.get("name").asText()));
            }
            if (args.hasNonNull("action") && !args.get("action").asText().isBlank()) {
                sb.append(" action=").append(sanitizeAuditToken(args.get("action").asText()));
            }
        }
        return sb.toString();
    }

    ObjectNode callTool(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "tools/call requires a JSON object 'params'");
        }
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual() || nameNode.asText().isBlank()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "tools/call requires a non-empty string 'name'");
        }
        String toolName = nameNode.asText().trim();
        ToolDef def = tools.get(toolName);
        if (def == null) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Unknown tool: '" + toolName + "'");
        }

        JsonNode rawArgs = params.get("arguments");
        ObjectNode args;
        if (rawArgs == null || rawArgs.isNull()) {
            args = mapper.createObjectNode();
        } else if (rawArgs.isObject()) {
            args = (ObjectNode) rawArgs;
        } else {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                    "Field 'arguments' in tools/call must be a JSON object");
        }

        if (def.mutating() && Main.getSecurityConfig().isReadOnly()) {
            return McpProtocol.toolError(mapper,
                    "Server is running in --read-only mode; mutating tool '" + toolName + "' is disabled.");
        }

        try {
            Object resultObj = def.handler().execute(args);
            String jsonText = mapper.writeValueAsString(resultObj);
            return McpProtocol.toolSuccess(mapper, jsonText);
        } catch (McpRpcException e) {
            throw e;
        } catch (ParseException | QueryNodeException
                | org.apache.lucene.queryparser.flexible.core.QueryNodeException e) {
            return McpProtocol.toolError(mapper, "Invalid Lucene query syntax: " + extractMessage(e));
        } catch (WebApplicationException e) {
            return McpProtocol.toolError(mapper, extractMessage(e));
        } catch (IllegalArgumentException e) {
            return McpProtocol.toolError(mapper, extractMessage(e));
        } catch (IOException e) {
            throw new McpRpcException(McpProtocol.INTERNAL_ERROR, "I/O error executing tool '" + toolName + "': "
                    + extractMessage(e), e);
        } catch (Exception e) {
            throw new McpRpcException(McpProtocol.INTERNAL_ERROR, "Unexpected error executing tool '" + toolName
                    + "': " + extractMessage(e), e);
        }
    }

    /**
     * Builds the MCP field schema payload shared between {@code iped_list_fields} and {@code iped://schema/fields}.
     */
    ObjectNode buildFieldSchemaPayload(String sourceID, String nameFilter, boolean onlyIndexedOrDocValues) {
        Map<String, FieldSchemaInfo> schema = SchemaInspector.inspectSourceOrAll(sourceID);
        String needle = (nameFilter != null && !nameFilter.isBlank())
                ? nameFilter.trim().toLowerCase(Locale.ROOT)
                : null;

        ArrayNode fieldsArr = mapper.createArrayNode();
        for (FieldSchemaInfo info : schema.values()) {
            if (needle != null && !info.name.toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            if (onlyIndexedOrDocValues && !(info.indexed || info.hasDocValues || info.hasPoints)) {
                continue;
            }
            ObjectNode f = mapper.createObjectNode();
            f.put("name", info.name);
            f.set("types", mapper.createArrayNode().add(info.type));
            f.put("indexed", info.indexed);
            f.put("stored", info.stored);
            f.put("docValues", info.hasDocValues);
            f.put("hasPoints", info.hasPoints);
            f.put("multiValued", info.multivalued);
            f.put("sortable", SchemaInspector.isSortable(info));
            f.put("facetable", SchemaInspector.isFacetable(info));
            fieldsArr.add(f);
        }

        ObjectNode payload = mapper.createObjectNode();
        payload.put("totalFields", fieldsArr.size());
        payload.set("fields", fieldsArr);
        return payload;
    }

    private void registerAllTools() {
        // 1. iped_get_case_stats
        register(new ToolDef(
                "iped_get_case_stats",
                "Get IPED Case Statistics",
                "Return summary statistics for all loaded IPED cases: loaded sources (id, path, totalItems, evidenceUUIDs, analyzerVersion, hasNeo4j, hasOcrDb, report), global item/selected/bookmark totals, and top leaf categories.",
                false,
                McpSchemaBuilder.object(mapper)
                        .intProp("topCategories", "Maximum number of top leaf categories to return (default 15, range 0..200)",
                                0, MAX_TOP_CATEGORIES, DEFAULT_TOP_CATEGORIES)
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Get Case Statistics", true, false, true),
                this::execGetCaseStats));

        // 2. iped_list_fields
        register(new ToolDef(
                "iped_list_fields",
                "List Indexed/Metadata Fields",
                "Inspect available Lucene and metadata fields across loaded cases (or a specific sourceID), including types, indexed, stored, docValues, multiValued, sortable, and facetable flags.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("sourceID", "Optional sourceID to inspect fields for a single case")
                        .stringProp("nameFilter", "Optional case-insensitive substring filter for field names (e.g. 'ufed:', 'email:', 'hash')")
                        .boolProp("onlyIndexedOrDocValues", "If true, return only indexed, point-indexed, or DocValues fields (default false)", false)
                        .build(),
                McpSchemaBuilder.annotations(mapper, "List Fields", true, false, true),
                this::execListFields));

        // 3. iped_get_category_tree
        register(new ToolDef(
                "iped_get_category_tree",
                "Get Category Tree",
                "Return the hierarchical IPED category tree with precomputed item counts. By default prunes empty branches (count == 0) to save context tokens.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("sourceID", "Optional sourceID to return the category tree for a single case")
                        .boolProp("nonEmptyOnly", "If true, prune category branches with zero items (default true)", true)
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Get Category Tree", true, false, true),
                this::execGetCategoryTree));

        // 4. iped_search
        register(new ToolDef(
                "iped_search",
                "Search IPED Cases",
                "Execute top-K Lucene search across loaded IPED cases with structured filters (eq/in/range/exists, including virtual fields 'bookmarks' and 'selected'), sorting, opaque cursor pagination, and selective field projection.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("query", "IPED Lucene query syntax (empty or omitted matches all items)")
                        .stringArrayProp("sources", "Optional list of sourceIDs to restrict the search")
                        .arrayProp("filters", "Optional structured filter clauses combined with AND",
                                McpSchemaBuilder.searchFilterItemSchema(mapper), null, null)
                        .stringArrayProp("fields", "Fields to project per hit (binary fields are disallowed; defaults to name, path, type, category, size, modified, hash)")
                        .stringArrayProp("sort", "Sort specifications such as ['-size'], ['+modified'], ['score', 'doc']")
                        .intProp("limit", "Maximum hits per page (default 25, max min(100, server maxSearchLimit))",
                                1, MAX_SEARCH_LIMIT, DEFAULT_SEARCH_LIMIT)
                        .stringProp("cursor", "Opaque cursor returned by previous page's nextCursor")
                        .boolProp("includeScore", "Include Lucene relevance score per hit", null)
                        .boolProp("includeTotal", "Compute exact total hit count (default true)", true)
                        .boolProp("includeBookmarks", "Include bookmarks and selected status per hit (default false)", false)
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Search Cases", true, false, true),
                this::execSearch));

        // 5. iped_aggregate_facets
        register(new ToolDef(
                "iped_aggregate_facets",
                "Aggregate DocValues Facets",
                "Compute exact DocValues facet counts, numeric auto-scales, or custom range buckets for a query without loading stored documents.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("query", "Optional IPED Lucene query syntax")
                        .arrayProp("filters", "Optional structured filter clauses",
                                McpSchemaBuilder.searchFilterItemSchema(mapper), null, null)
                        .stringArrayProp("sources", "Optional list of sourceIDs to restrict aggregation")
                        .arrayProp("facets", "Non-empty list of facet specifications (field, limit default 20 / max 200, sort, scale, ranges)",
                                McpSchemaBuilder.facetSpecItemSchema(mapper), 1, null)
                        .required("facets")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Aggregate Facets", true, false, true),
                this::execAggregateFacets));

        // 6. iped_get_documents
        register(new ToolDef(
                "iped_get_documents",
                "Get Documents by Reference",
                "Retrieve metadata for up to 100 documents by {source, id} references. When 'fields' is omitted, returns all non-binary metadata fields of each document; binary fields are never returned.",
                false,
                McpSchemaBuilder.object(mapper)
                        .arrayProp("docs", "List of {source, id} document references (max 100 per call)",
                                McpSchemaBuilder.docRefItemSchema(mapper), 1, MAX_DOCS_BATCH)
                        .stringArrayProp("fields", "Optional fields to project; when omitted, projects all non-binary fields")
                        .boolProp("includeBookmarks", "Include bookmarks and selected status per document (default true)", true)
                        .required("docs")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Get Documents", true, false, true),
                this::execGetDocuments));

        // 7. iped_read_document_text
        register(new ToolDef(
                "iped_read_document_text",
                "Read Document Extracted Text",
                "Read a paginated character slice of a document's extracted text backed by IPED's LRU disk text cache and parse timeout.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("sourceID", "Source case ID")
                        .intProp("id", "IPED item ID within the source", 0, null, null)
                        .intProp("offset", "Zero-based character offset (default 0)", 0, null, 0)
                        .intProp("length", "Maximum characters to read (default 16384, range 1..65536)",
                                1, MAX_TEXT_LENGTH, DEFAULT_TEXT_LENGTH)
                        .required("sourceID", "id")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Read Document Text", true, false, true),
                this::execReadDocumentText));

        // 8. iped_read_document_preview
        register(new ToolDef(
                "iped_read_document_preview",
                "Read Document Preview",
                "Read a paginated character slice of a pre-generated textual preview (text/*, application/xhtml+xml, application/json, application/xml). If the preview is binary (e.g. PDF/media) or unavailable, reports the detected mediaType and advises using iped_read_document_text.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("sourceID", "Source case ID")
                        .intProp("id", "IPED item ID within the source", 0, null, null)
                        .intProp("offset", "Zero-based character offset (default 0)", 0, null, 0)
                        .intProp("length", "Maximum characters to read (default 16384, range 1..65536)",
                                1, MAX_TEXT_LENGTH, DEFAULT_TEXT_LENGTH)
                        .required("sourceID", "id")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Read Document Preview", true, false, true),
                this::execReadDocumentPreview));

        // 9. iped_get_document_relations
        register(new ToolDef(
                "iped_get_document_relations",
                "Get Document Relations",
                "Navigate relational links of a document: immediate parent, bottom-up ancestor chain, direct children, hash duplicates, outgoing references, or incoming referenced_by items.",
                false,
                McpSchemaBuilder.object(mapper)
                        .stringProp("sourceID", "Source case ID")
                        .intProp("id", "IPED item ID within the source", 0, null, null)
                        .enumProp("relation", "Relation type to traverse",
                                "parent", "ancestors", "children", "duplicates", "references", "referenced_by")
                        .stringArrayProp("sources", "Optional target sourceIDs for cross-case relations (duplicates, references, referenced_by)")
                        .stringArrayProp("fields", "Optional fields to project per related item (binary fields disallowed)")
                        .stringArrayProp("sort", "Optional sort specifications for paginated relations")
                        .intProp("limit", "Maximum items per page for paginated relations (default 25, max min(100, maxSearchLimit))",
                                1, MAX_SEARCH_LIMIT, DEFAULT_SEARCH_LIMIT)
                        .stringProp("cursor", "Opaque cursor for paginated relations")
                        .boolProp("includeBookmarks", "Include bookmarks and selected status per related item (default false)", false)
                        .required("sourceID", "id", "relation")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Get Document Relations", true, false, true),
                this::execGetDocumentRelations));

        // 10. iped_list_bookmarks
        register(new ToolDef(
                "iped_list_bookmarks",
                "List Bookmarks",
                "List all bookmarks across loaded cases with item counts, per-source counts, comments, colors, and inReport flags.",
                false,
                McpSchemaBuilder.object(mapper).build(),
                McpSchemaBuilder.annotations(mapper, "List Bookmarks", true, false, true),
                args -> BookmarksV2Service.listBookmarks()));

        // 11. iped_create_bookmark (mutating)
        register(new ToolDef(
                "iped_create_bookmark",
                "Create Bookmark",
                "Create a bookmark across all or specified loaded cases, optionally setting comment, hex color (#RRGGBB), and inReport flag.",
                true,
                McpSchemaBuilder.object(mapper)
                        .stringProp("name", "Bookmark name")
                        .stringProp("comment", "Optional bookmark comment")
                        .stringProp("color", "Optional hex color in '#RRGGBB' format (e.g. '#FF0000')")
                        .boolProp("inReport", "Whether the bookmark is included in generated reports", null)
                        .stringArrayProp("sources", "Optional list of sourceIDs where the bookmark should be created")
                        .required("name")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Create Bookmark", false, false, true),
                this::execCreateBookmark));

        // 12. iped_delete_bookmark (mutating)
        register(new ToolDef(
                "iped_delete_bookmark",
                "Delete Bookmark",
                "Delete an existing bookmark from all loaded cases.",
                true,
                McpSchemaBuilder.object(mapper)
                        .stringProp("name", "Name of the bookmark to delete")
                        .required("name")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Delete Bookmark", false, true, false),
                this::execDeleteBookmark));

        // 13. iped_update_bookmark_comment (mutating)
        register(new ToolDef(
                "iped_update_bookmark_comment",
                "Update Bookmark Comment",
                "Update the comment text of an existing bookmark across all loaded cases where it exists.",
                true,
                McpSchemaBuilder.object(mapper)
                        .stringProp("name", "Bookmark name")
                        .stringProp("comment", "New comment text (may be empty string to clear)")
                        .required("name", "comment")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Update Bookmark Comment", false, false, true),
                this::execUpdateBookmarkComment));

        // 14. iped_update_bookmark_items (mutating)
        register(new ToolDef(
                "iped_update_bookmark_items",
                "Update Bookmark Items",
                "Add or remove a batch of {source, id} documents from a bookmark.",
                true,
                McpSchemaBuilder.object(mapper)
                        .stringProp("name", "Bookmark name")
                        .enumProp("action", "Mutation action: 'add' or 'remove'", "add", "remove")
                        .arrayProp("docs", "List of {source, id} document references",
                                McpSchemaBuilder.docRefItemSchema(mapper), 1, null)
                        .required("name", "action", "docs")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Update Bookmark Items", false, false, true),
                this::execUpdateBookmarkItems));

        // 15. iped_apply_bookmark_query (mutating)
        register(new ToolDef(
                "iped_apply_bookmark_query",
                "Apply Bookmark by Query",
                "Bulk add or remove a bookmark for all items matching a Lucene query and optional structured filters.",
                true,
                McpSchemaBuilder.object(mapper)
                        .stringProp("name", "Bookmark name")
                        .enumProp("action", "Mutation action: 'add' or 'remove'", "add", "remove")
                        .stringProp("query", "Optional IPED Lucene query syntax (empty matches all items)")
                        .arrayProp("filters", "Optional structured filter clauses",
                                McpSchemaBuilder.searchFilterItemSchema(mapper), null, null)
                        .stringArrayProp("sources", "Optional list of sourceIDs to restrict bulk mutation")
                        .required("name", "action")
                        .build(),
                McpSchemaBuilder.annotations(mapper, "Apply Bookmark Query", false, false, true),
                this::execApplyBookmarkQuery));
    }

    private void register(ToolDef def) {
        tools.put(def.name(), def);
    }

    // ---- Tool Execution Handlers ----

    private StatsV2Response execGetCaseStats(ObjectNode args) {
        int topCategories = optionalInt(args, "topCategories", DEFAULT_TOP_CATEGORIES);
        if (topCategories < 0 || topCategories > MAX_TOP_CATEGORIES) {
            throw new BadRequestException("Parameter 'topCategories' must be between 0 and " + MAX_TOP_CATEGORIES);
        }
        return StatsV2Service.getStats(topCategories);
    }

    private ObjectNode execListFields(ObjectNode args) {
        String sourceID = optionalString(args, "sourceID");
        String nameFilter = optionalString(args, "nameFilter");
        boolean onlyIndexedOrDocValues = optionalBoolean(args, "onlyIndexedOrDocValues", false);
        return buildFieldSchemaPayload(sourceID, nameFilter, onlyIndexedOrDocValues);
    }

    private CategoryNodeJSON execGetCategoryTree(ObjectNode args) {
        String sourceID = optionalString(args, "sourceID");
        boolean nonEmptyOnly = optionalBoolean(args, "nonEmptyOnly", true);
        return CategoriesV2Service.getTree(sourceID, nonEmptyOnly);
    }

    private SearchV2Response execSearch(ObjectNode args) throws IOException, ParseException, QueryNodeException {
        SearchV2Request req = convertArgs(args, SearchV2Request.class);
        int effectiveMax = Math.min(MAX_SEARCH_LIMIT, Main.getSecurityConfig().getMaxSearchLimit());
        int defaultLimit = Math.min(DEFAULT_SEARCH_LIMIT, effectiveMax);
        int limit = req.getLimit() != null ? req.getLimit() : defaultLimit;
        if (limit < 1 || limit > effectiveMax) {
            throw new BadRequestException("Parameter 'limit' must be between 1 and " + effectiveMax);
        }
        req.setLimit(limit);

        if (req.getFields() != null && !req.getFields().isEmpty()) {
            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspectSourceOrAll(null);
            DocsV2Service.validateNoBinaryFields(req.getFields(), schema);
        }
        return SearchV2Service.execute(req);
    }

    private FacetsV2Response execAggregateFacets(ObjectNode args)
            throws IOException, ParseException, QueryNodeException {
        FacetsV2Request req = convertArgs(args, FacetsV2Request.class);
        List<FacetSpecJSON> specs = req.getFacets();
        if (specs == null || specs.isEmpty()) {
            throw new BadRequestException("Parameter 'facets' must be a non-empty array");
        }
        for (FacetSpecJSON spec : specs) {
            if (spec == null || spec.getField() == null || spec.getField().isBlank()) {
                throw new BadRequestException("Each facet entry must specify a non-empty 'field'");
            }
            int limit = spec.getLimit() != null ? spec.getLimit() : DEFAULT_FACET_LIMIT;
            if (limit < 1 || limit > MAX_FACET_LIMIT) {
                throw new BadRequestException(
                        "Facet 'limit' must be between 1 and " + MAX_FACET_LIMIT + " for field '" + spec.getField() + "'");
            }
            spec.setLimit(limit);
        }
        return FacetsV2Service.compute(req);
    }

    private DocsV2Response execGetDocuments(ObjectNode args) throws IOException {
        DocsV2Request req = convertArgs(args, DocsV2Request.class);
        if (req.getIncludeBookmarks() == null) {
            req.setIncludeBookmarks(Boolean.TRUE);
        }
        return DocsV2Service.getDocs(req, MAX_DOCS_BATCH, true, true);
    }

    private ObjectNode execReadDocumentText(ObjectNode args) throws IOException {
        String sourceID = requireString(args, "sourceID");
        int id = requireInt(args, "id");
        long offset = optionalLong(args, "offset", 0L);
        int length = optionalInt(args, "length", DEFAULT_TEXT_LENGTH);
        if (offset < 0L) {
            throw new BadRequestException("Parameter 'offset' must be >= 0");
        }
        if (length < 1 || length > MAX_TEXT_LENGTH) {
            throw new BadRequestException("Parameter 'length' must be between 1 and " + MAX_TEXT_LENGTH);
        }
        TextPageV2Response page = TextExtractionService.getTextPage(sourceID, id, offset, length);
        ObjectNode out = mapper.createObjectNode();
        out.put("source", page.getSource());
        out.put("id", page.getId());
        out.put("offset", page.getOffset());
        out.put("length", page.getLength());
        out.put("totalChars", page.getTotalChars());
        out.put("hasMore", page.isHasMore());
        if (page.isHasMore()) {
            out.put("nextOffset", page.getOffset() + page.getLength());
        }
        out.put("text", page.getText());
        return out;
    }

    private PreviewReadResult execReadDocumentPreview(ObjectNode args) throws IOException {
        String sourceID = requireString(args, "sourceID");
        int id = requireInt(args, "id");
        long offset = optionalLong(args, "offset", 0L);
        int length = optionalInt(args, "length", DEFAULT_TEXT_LENGTH);
        if (offset < 0L) {
            throw new BadRequestException("Parameter 'offset' must be >= 0");
        }
        if (length < 1 || length > MAX_TEXT_LENGTH) {
            throw new BadRequestException("Parameter 'length' must be between 1 and " + MAX_TEXT_LENGTH);
        }
        return PreviewV2Service.readTextPreviewPage(sourceID, id, offset, length);
    }

    private Object execGetDocumentRelations(ObjectNode args)
            throws IOException, ParseException, QueryNodeException {
        String sourceID = requireString(args, "sourceID");
        int id = requireInt(args, "id");
        String relation = requireString(args, "relation").toLowerCase(Locale.ROOT);
        List<String> sources = optionalStringList(args, "sources");
        List<String> fields = optionalStringList(args, "fields");
        List<String> sort = optionalStringList(args, "sort");
        String cursor = optionalString(args, "cursor");
        boolean includeBookmarks = optionalBoolean(args, "includeBookmarks", false);

        if (fields != null && !fields.isEmpty()) {
            Map<String, FieldSchemaInfo> schema = SchemaInspector.inspectSourceOrAll(null);
            DocsV2Service.validateNoBinaryFields(fields, schema);
        }

        int effectiveMax = Math.min(MAX_SEARCH_LIMIT, Main.getSecurityConfig().getMaxSearchLimit());
        int defaultLimit = Math.min(DEFAULT_SEARCH_LIMIT, effectiveMax);
        Integer limit = args.hasNonNull("limit") ? optionalInt(args, "limit", defaultLimit) : defaultLimit;
        if (limit < 1 || limit > effectiveMax) {
            throw new BadRequestException("Parameter 'limit' must be between 1 and " + effectiveMax);
        }

        return switch (relation) {
            case "parent" -> RelationV2Service.getParent(sourceID, id, fields, includeBookmarks);
            case "ancestors" -> RelationV2Service.getAncestors(sourceID, id, fields, includeBookmarks);
            case "children" -> RelationV2Service.getChildren(sourceID, id, limit, cursor, sort, fields, includeBookmarks);
            case "duplicates" -> RelationV2Service.getDuplicates(sourceID, id, sources, limit, cursor, sort, fields,
                    includeBookmarks);
            case "references" -> RelationV2Service.getReferences(sourceID, id, sources, limit, cursor, sort, fields,
                    includeBookmarks);
            case "referenced_by" -> RelationV2Service.getReferencedBy(sourceID, id, sources, limit, cursor, sort, fields,
                    includeBookmarks);
            default -> throw new BadRequestException("Invalid relation '" + relation
                    + "'. Expected one of: parent, ancestors, children, duplicates, references, referenced_by");
        };
    }

    private BookmarkInfoV2JSON execCreateBookmark(ObjectNode args) {
        String name = requireString(args, "name");
        BookmarkCreateV2Request req = convertArgs(args, BookmarkCreateV2Request.class);
        return BookmarksV2Service.createBookmark(name, req);
    }

    private ObjectNode execDeleteBookmark(ObjectNode args) {
        String name = requireString(args, "name");
        BookmarksV2Service.deleteBookmark(name);
        ObjectNode out = mapper.createObjectNode();
        out.put("deleted", true);
        out.put("name", name);
        return out;
    }

    private BookmarkInfoV2JSON execUpdateBookmarkComment(ObjectNode args) {
        String name = requireString(args, "name");
        JsonNode commentNode = args.get("comment");
        if (commentNode == null || !commentNode.isTextual()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter 'comment' must be a string");
        }
        BookmarkCommentV2Request req = new BookmarkCommentV2Request();
        req.setComment(commentNode.asText());
        return BookmarksV2Service.updateComment(name, req);
    }

    private BookmarkMutationV2Response execUpdateBookmarkItems(ObjectNode args) {
        String name = requireString(args, "name");
        BookmarkItemsV2Request req = convertArgs(args, BookmarkItemsV2Request.class);
        return BookmarksV2Service.mutateItems(name, req);
    }

    private BookmarkMutationV2Response execApplyBookmarkQuery(ObjectNode args)
            throws IOException, ParseException, QueryNodeException {
        String name = requireString(args, "name");
        BookmarkApplyQueryV2Request req = convertArgs(args, BookmarkApplyQueryV2Request.class);
        return BookmarksV2Service.applyQuery(name, req);
    }

    // ---- Argument Parsing Helpers ----

    private <T> T convertArgs(ObjectNode args, Class<T> targetType) {
        try {
            return lenientMapper.treeToValue(args, targetType);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                    "Invalid tool arguments structure: " + extractMessage(e), e);
        }
    }

    private static String requireString(ObjectNode args, String field) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Missing required string parameter '" + field + "'");
        }
        if (!n.isTextual()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be a string");
        }
        String val = n.asText().trim();
        if (val.isEmpty()) {
            throw new BadRequestException("Parameter '" + field + "' must not be blank");
        }
        return val;
    }

    private static String optionalString(ObjectNode args, String field) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isTextual()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be a string");
        }
        return n.asText();
    }

    private static int requireInt(ObjectNode args, String field) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Missing required integer parameter '" + field + "'");
        }
        if (!n.isIntegralNumber() || !n.canConvertToInt()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be an integer");
        }
        return n.asInt();
    }

    private static int optionalInt(ObjectNode args, String field, int defaultVal) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            return defaultVal;
        }
        if (!n.isIntegralNumber() || !n.canConvertToInt()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be an integer");
        }
        return n.asInt();
    }

    private static long optionalLong(ObjectNode args, String field, long defaultVal) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            return defaultVal;
        }
        if (!n.isIntegralNumber() || !n.canConvertToLong()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be an integer");
        }
        return n.asLong();
    }

    private static boolean optionalBoolean(ObjectNode args, String field, boolean defaultVal) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            return defaultVal;
        }
        if (!n.isBoolean()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Parameter '" + field + "' must be a boolean");
        }
        return n.asBoolean();
    }

    private static List<String> optionalStringList(ObjectNode args, String field) {
        JsonNode n = args.get(field);
        if (n == null || n.isNull()) {
            return null;
        }
        if (!n.isArray()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                    "Parameter '" + field + "' must be an array of strings");
        }
        if (n.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>(n.size());
        for (JsonNode elem : n) {
            if (elem == null || !elem.isTextual()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                        "Every item in '" + field + "' must be a string");
            }
            out.add(elem.asText());
        }
        return out;
    }

    private static String extractMessage(Throwable t) {
        if (t == null) {
            return "Unknown error";
        }
        String msg = t.getMessage();
        if (msg != null && !msg.isBlank()) {
            return msg;
        }
        if (t.getCause() != null && t.getCause().getMessage() != null && !t.getCause().getMessage().isBlank()) {
            return t.getCause().getMessage();
        }
        return t.getClass().getSimpleName();
    }

    private static String sanitizeAuditToken(String raw) {
        return raw.replace('\r', ' ').replace('\n', ' ').trim();
    }
}
