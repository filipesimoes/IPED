package iped.engine.webapi.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.engine.webapi.mcp.McpProtocol.McpRpcException;

/**
 * MCP Prompts provider exposing forensic Lucene query guidance for IPED investigations.
 */
final class McpPrompts {

    static final String PROMPT_FORENSIC_QUERY_GUIDE = "iped_forensic_query_guide";

    private final ObjectMapper mapper;

    McpPrompts(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    ObjectNode listPrompts() {
        ObjectNode arg = mapper.createObjectNode();
        arg.put("name", "investigationGoal");
        arg.put("description",
                "Optional description of the forensic investigation objective to tailor search recommendations.");
        arg.put("required", false);

        ObjectNode prompt = mapper.createObjectNode();
        prompt.put("name", PROMPT_FORENSIC_QUERY_GUIDE);
        prompt.put("title", "IPED Forensic Query & Investigation Guide");
        prompt.put("description",
                "Practical guide to IPED Lucene query syntax, essential forensic fields, structured filters, special character escaping, and recommended investigation workflow.");
        prompt.set("arguments", mapper.createArrayNode().add(arg));

        ObjectNode result = mapper.createObjectNode();
        result.set("prompts", mapper.createArrayNode().add(prompt));
        return result;
    }

    ObjectNode getPrompt(JsonNode params) {
        if (params == null || !params.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "prompts/get requires a JSON object 'params'");
        }
        JsonNode nameNode = params.get("name");
        if (nameNode == null || !nameNode.isTextual() || nameNode.asText().isBlank()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, "prompts/get requires a non-empty string 'name'");
        }
        String name = nameNode.asText().trim();
        if (!PROMPT_FORENSIC_QUERY_GUIDE.equals(name)) {
            throw new McpRpcException(McpProtocol.METHOD_NOT_FOUND, "Prompt not found: '" + name + "'");
        }

        String goal = null;
        JsonNode argsNode = params.get("arguments");
        if (argsNode != null && !argsNode.isNull()) {
            if (!argsNode.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_PARAMS, "Field 'arguments' must be a JSON object");
            }
            JsonNode goalNode = argsNode.get("investigationGoal");
            if (goalNode != null && !goalNode.isNull()) {
                if (!goalNode.isTextual()) {
                    throw new McpRpcException(McpProtocol.INVALID_PARAMS,
                            "Argument 'investigationGoal' must be a string");
                }
                goal = goalNode.asText().trim();
            }
        }

        String guideText = buildGuideText(goal);

        ObjectNode content = mapper.createObjectNode();
        content.put("type", "text");
        content.put("text", guideText);

        ObjectNode message = mapper.createObjectNode();
        message.put("role", "user");
        message.set("content", content);

        ObjectNode result = mapper.createObjectNode();
        result.put("description",
                "Practical guide to IPED Lucene syntax, structured filters, and forensic investigation workflow.");
        ArrayNode messages = mapper.createArrayNode();
        messages.add(message);
        result.set("messages", messages);
        return result;
    }

    private static String buildGuideText(String investigationGoal) {
        StringBuilder sb = new StringBuilder();
        sb.append("# IPED Forensic Query & Investigation Guide\n\n");
        if (investigationGoal != null && !investigationGoal.isEmpty()) {
            sb.append("## Investigation Goal\n");
            sb.append(investigationGoal).append("\n\n");
        }
        sb.append("""
                ## 1. Recommended Investigation Workflow
                1. **Discover case scope first**: Call `iped_get_case_stats` and `iped_get_category_tree` (or read `iped://case/stats` and `iped://categories/tree`) to see loaded `sourceID`s, item counts, and populated categories.
                2. **Inspect available schema**: Call `iped_list_fields` (optionally with `nameFilter` such as `"ufed:"`, `"email:"`, `"regex:"`, or `"hash"`) to confirm exact field names and which fields are `sortable` and `facetable`.
                3. **Profile before paging**: Use `iped_aggregate_facets` on `category`, `ext`, `contentType`, `bookmarks`, or dynamic metadata fields to measure distributions without loading documents.
                4. **Search with selective projection**: Call `iped_search` combining concise `query` terms with structured `filters`, small `fields` lists, `sort`, and `cursor` pagination (`nextCursor`).
                5. **Inspect evidence in depth**: Use `iped_get_documents` (omitting `fields` to retrieve all non-binary metadata), `iped_get_document_relations` (`parent`, `ancestors`, `children`, `duplicates`, `references`, `referenced_by`), `iped_read_document_preview` (for textual previews), and paginated `iped_read_document_text` (`offset`/`length`/`nextOffset`).

                ## 2. Essential IPED Fields
                - **Identity & Hierarchy**: `id`, `parentId` (alias conceptually `PARENTID`), `parentIds`, `evidenceUUID`, `hasChildren`, `isDir`, `subitem`, `carved`, `deleted`
                - **File & Classification**: `name`, `path`, `ext`, `type`, `category`, `contentType`, `size` (alias `length`)
                - **Cryptographic Hashes**: `hash`, `md5`, `sha-1`, `sha-256`
                - **Timestamps (ISO-8601 UTC)**: `created`, `modified`, `accessed`, `changed`, `timeStamp`, `timeEvent`
                - **Domain-Specific Prefixes**: `ufed:*` (mobile extractions: chats, calls, contacts, locations), `email:*` (RFC822/PST/OST headers & participants), `regex:*` (e.g. `regex:MONEY`, CPF/CNPJ, emails, URLs)

                ## 3. `query` (Lucene Text) vs. `filters` (Structured Clauses)
                - Use **`query`** for full-text content searches, phrases (`"wire transfer"`), boolean logic (`AND`, `OR`, `NOT`), proximity (`"contract payment"~5`), and wildcards (`invoice*.pdf`).
                - Use **`filters`** for exact metadata constraints, numeric/date ranges, and virtual fields:
                  - Operators: `eq`, `in`, `range` (`min`, `max`, `includeMin`, `includeMax`), `exists`.
                  - Category hierarchy expansion: `{"field": "category", "op": "eq", "value": "Documents"}` automatically matches descendant categories.
                  - Virtual fields **`bookmarks`** (`eq`, `in`, `exists`) and **`selected`** (`eq`, `exists`) work **only** in `filters` and `iped_aggregate_facets` (not inside raw Lucene `query` text).
                  - Field names in `filters` do **not** require Lucene escaping (e.g. `"field": "ufed:from"`, `"field": "sha-256"`).

                ## 4. Escaping Lucene Special Characters in `query`
                Lucene reserved characters are: `+ - && || ! ( ) { } [ ] ^ " ~ * ? : \\ /`
                - Escape colons and hyphens inside field names when writing raw Lucene `query` strings:
                  - `ufed\\:from:alice` (instead of `ufed:from:alice`)
                  - `email\\:subject:"confidential report"`
                  - `sha\\-256:0123456789abcdef...`
                - Wrap paths, MIME types, or values containing spaces/slashes/colons in double quotes or escape special characters:
                  - `contentType:"application/pdf"`
                  - `path:"/Users/Alice/Documents"`
                """);
        return sb.toString();
    }
}
