package iped.engine.webapi.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import iped.engine.Version;
import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.v2.WebApiV2TestFixture;
import iped.engine.webapi.v2.service.TextExtractionService;

public class McpHttpIntegrationTest {

    private static final ObjectMapper MAPPER = WebApiV2TestFixture.MAPPER;
    private static final String TEST_TOKEN = "mcp-secret-token-456";
    private static final String ALLOWED_ORIGIN = "https://inspector.mcp.local";

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("mcp-http-suite"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDownClass() {
        TextExtractionService.resetForTesting();
        if (fixture != null) {
            fixture.close();
        }
    }

    @Before
    public void setUp() {
        TextExtractionService.resetForTesting();
    }

    @After
    public void tearDown() {
        TextExtractionService.resetForTesting();
    }

    @Test
    public void testInitializeVersionNegotiationNotificationsPingAnd405() throws Exception {
        // 1. Version negotiation: 2025-06-18, future 2026-01-01, 2025-03-26, 2024-11-05
        assertInitializeVersion("2025-06-18", "2025-06-18");
        assertInitializeVersion("2026-01-01", "2025-06-18");
        assertInitializeVersion("2025-03-26", "2025-03-26");
        assertInitializeVersion("2024-11-05", "2024-11-05");

        // 2. notifications/initialized -> 202 Accepted with empty body
        HttpResponse<String> notifResp = fixture.postJson("/mcp",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", null);
        assertEquals(202, notifResp.statusCode());
        assertTrue(notifResp.body() == null || notifResp.body().isEmpty());

        // notifications/cancelled -> 202 Accepted with empty body
        HttpResponse<String> cancelResp = fixture.postJson("/mcp",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":99}}", null);
        assertEquals(202, cancelResp.statusCode());
        assertTrue(cancelResp.body() == null || cancelResp.body().isEmpty());

        // 3. ping -> 200 OK with empty object result
        HttpResponse<String> pingResp = fixture.postJson("/mcp",
                "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"ping\"}", null);
        assertEquals(200, pingResp.statusCode());
        assertEquals("2025-06-18", pingResp.headers().firstValue(McpProtocol.HEADER_PROTOCOL_VERSION).orElse(""));
        JsonNode pingJson = MAPPER.readTree(pingResp.body());
        assertEquals(10, pingJson.get("id").asInt());
        assertTrue(pingJson.get("result").isObject());
        assertEquals(0, pingJson.get("result").size());

        // 4. GET /mcp and DELETE /mcp -> 405 Method Not Allowed
        HttpResponse<String> getResp = fixture.get("/mcp", null);
        assertEquals(405, getResp.statusCode());
        assertEquals("POST", getResp.headers().firstValue("Allow").orElse(""));

        HttpResponse<String> delResp = fixture.delete("/mcp", null);
        assertEquals(405, delResp.statusCode());
        assertEquals("POST", delResp.headers().firstValue("Allow").orElse(""));
    }

    @Test
    public void testAllTenReadOnlyToolsEndToEnd() throws Exception {
        // tools/list returns 15 tools when readOnly == false
        JsonNode listRes = rpcSuccess("tools/list", null);
        JsonNode tools = listRes.get("tools");
        assertTrue(tools.isArray());
        assertEquals(15, tools.size());
        for (JsonNode t : tools) {
            assertTrue(t.has("name"));
            assertTrue(t.has("inputSchema"));
            assertTrue(t.has("annotations"));
        }

        // 1. iped_get_case_stats
        JsonNode stats = callToolSuccess("iped_get_case_stats", "{\"topCategories\": 10}");
        assertEquals(2, stats.get("totalSources").asInt());
        assertEquals(9L, stats.get("totalItems").asLong());
        assertEquals(2, stats.get("sources").size());

        // 2. iped_list_fields (filter + onlyIndexedOrDocValues + per-source)
        JsonNode fields = callToolSuccess("iped_list_fields",
                "{\"sourceID\":\"caseA\",\"nameFilter\":\"risk\",\"onlyIndexedOrDocValues\":true}");
        assertEquals(1, fields.get("totalFields").asInt());
        JsonNode riskField = fields.get("fields").get(0);
        assertEquals("riskScore", riskField.get("name").asText());
        assertTrue(riskField.get("sortable").asBoolean());
        assertTrue(riskField.get("facetable").asBoolean());

        // 3. iped_get_category_tree
        JsonNode catTree = callToolSuccess("iped_get_category_tree", "{\"sourceID\":\"caseA\",\"nonEmptyOnly\":true}");
        assertEquals("Categories", catTree.get("name").asText());
        assertTrue(catTree.get("children").size() >= 1);

        // 4. iped_search with filters + cursor pagination
        Set<String> seenKeys = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            String args = cursor == null
                    ? "{\"sort\":[\"-size\"],\"limit\":2,\"fields\":[\"name\",\"size\"],\"includeBookmarks\":true}"
                    : "{\"sort\":[\"-size\"],\"limit\":2,\"fields\":[\"name\",\"size\"],\"includeBookmarks\":true,\"cursor\":\""
                            + cursor + "\"}";
            JsonNode page = callToolSuccess("iped_search", args);
            assertEquals(9L, page.get("total").asLong());
            for (JsonNode hit : page.get("hits")) {
                String key = hit.get("source").asText() + ":" + hit.get("id").asInt();
                assertTrue("Duplicate hit in MCP pagination: " + key, seenKeys.add(key));
            }
            JsonNode nc = page.get("nextCursor");
            cursor = (nc != null && !nc.isNull()) ? nc.asText() : null;
            pages++;
            assertTrue(pages <= 6);
        } while (cursor != null);
        assertEquals(9, seenKeys.size());

        // Explicit binary field in iped_search -> isError: true
        JsonNode binErr = callToolRaw("iped_search", "{\"fields\":[\"name\",\"thumbnail\"]}");
        assertTrue(binErr.get("isError").asBoolean());
        assertTrue(binErr.get("content").get(0).get("text").asText().contains("binary"));

        // 5. iped_aggregate_facets
        JsonNode facets = callToolSuccess("iped_aggregate_facets",
                "{\"facets\":[{\"field\":\"ext\",\"limit\":10},{\"field\":\"bookmarks\",\"limit\":10}]}");
        assertEquals(9L, facets.get("total").asLong());
        assertTrue(facets.get("facets").get("ext").size() >= 2);
        assertTrue(facets.get("facets").get("bookmarks").size() >= 2);

        // 6. iped_get_documents (omitted fields -> all non-binary fields + missing ref)
        JsonNode docs = callToolSuccess("iped_get_documents",
                "{\"docs\":[{\"source\":\"caseA\",\"id\":2},{\"source\":\"caseA\",\"id\":9999}]}");
        assertEquals(1, docs.get("docs").size());
        assertEquals(1, docs.get("missing").size());
        JsonNode doc2Fields = docs.get("docs").get(0).get("fields");
        assertEquals("Chat_Report.txt", doc2Fields.get("name").asText());
        assertTrue(doc2Fields.has("riskScore"));
        assertTrue(doc2Fields.has("extraAuthor"));
        assertFalse(doc2Fields.has("thumbnail"));

        // 7. iped_read_document_text (paginated + LRU cache hit)
        JsonNode textP1 = callToolSuccess("iped_read_document_text",
                "{\"sourceID\":\"caseA\",\"id\":2,\"offset\":0,\"length\":200}");
        assertEquals("caseA", textP1.get("source").asText());
        assertEquals(2, textP1.get("id").asInt());
        assertEquals(200, textP1.get("length").asInt());
        assertTrue(textP1.get("hasMore").asBoolean());
        assertEquals(200L, textP1.get("nextOffset").asLong());
        assertTrue(textP1.get("text").asText().contains("Linha 0000"));
        assertEquals(1L, TextExtractionService.getParseCount());

        JsonNode textP2 = callToolSuccess("iped_read_document_text",
                "{\"sourceID\":\"caseA\",\"id\":2,\"offset\":200,\"length\":200}");
        assertEquals(200L, textP2.get("offset").asLong());
        assertEquals(1L, TextExtractionService.getParseCount());
        assertEquals(1L, TextExtractionService.getCacheHitCount());

        // 8. iped_read_document_preview (textual HTML, binary PDF, blocked symlink, unavailable)
        JsonNode htmlPrev = callToolSuccess("iped_read_document_preview",
                "{\"sourceID\":\"caseA\",\"id\":2,\"offset\":0,\"length\":256}");
        assertTrue(htmlPrev.get("available").asBoolean());
        assertTrue(htmlPrev.get("textual").asBoolean());
        assertEquals("text/html", htmlPrev.get("mediaType").asText());
        assertTrue(htmlPrev.get("text").asText().contains("Preview Chat HTML"));

        JsonNode pdfPrev = callToolSuccess("iped_read_document_preview",
                "{\"sourceID\":\"caseA\",\"id\":3}");
        assertTrue(pdfPrev.get("available").asBoolean());
        assertFalse(pdfPrev.get("textual").asBoolean());
        assertEquals("application/pdf", pdfPrev.get("mediaType").asText());
        assertTrue(pdfPrev.get("message").asText().contains("iped_read_document_text"));

        JsonNode symlinkPrev = callToolSuccess("iped_read_document_preview",
                "{\"sourceID\":\"caseA\",\"id\":5}");
        assertFalse(symlinkPrev.get("available").asBoolean());
        assertFalse(symlinkPrev.get("textual").asBoolean());
        assertFalse(symlinkPrev.toString().contains("TOP SECRET"));

        JsonNode missingPrev = callToolSuccess("iped_read_document_preview",
                "{\"sourceID\":\"caseA\",\"id\":6}");
        assertFalse(missingPrev.get("available").asBoolean());
        assertTrue(missingPrev.get("message").asText().contains("iped_read_document_text"));

        // 9. iped_get_document_relations
        JsonNode parent = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseA\",\"id\":2,\"relation\":\"parent\"}");
        assertEquals(1, parent.get("parentId").asInt());

        JsonNode ancestors = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseA\",\"id\":2,\"relation\":\"ancestors\"}");
        assertEquals(2, ancestors.get("ancestors").size());

        JsonNode children = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseA\",\"id\":1,\"relation\":\"children\"}");
        assertEquals(3L, children.get("total").asLong());

        JsonNode duplicates = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseA\",\"id\":2,\"relation\":\"duplicates\"}");
        assertEquals(2L, duplicates.get("total").asLong()); // caseA/4 + caseB/0

        JsonNode references = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseA\",\"id\":2,\"relation\":\"references\"}");
        assertTrue(references.get("total").asLong() >= 2L);

        JsonNode referencedBy = callToolSuccess("iped_get_document_relations",
                "{\"sourceID\":\"caseB\",\"id\":1,\"relation\":\"referenced_by\"}");
        assertEquals(1L, referencedBy.get("total").asLong());

        // 10. iped_list_bookmarks
        JsonNode bms = callToolSuccess("iped_list_bookmarks", "{}");
        assertTrue(bms.get("totalBookmarks").asInt() >= 2);
    }

    @Test
    public void testResourcesTemplatesAndPrompts() throws Exception {
        JsonNode resList = rpcSuccess("resources/list", null);
        assertEquals(4, resList.get("resources").size());

        JsonNode tplList = rpcSuccess("resources/templates/list", null);
        assertEquals(1, tplList.get("resourceTemplates").size());
        assertEquals(McpResources.TEMPLATE_DOC_TEXT,
                tplList.get("resourceTemplates").get(0).get("uriTemplate").asText());

        for (String uri : new String[] { McpResources.URI_CASE_STATS, McpResources.URI_SCHEMA_FIELDS,
                McpResources.URI_CATEGORIES_TREE, McpResources.URI_BOOKMARKS }) {
            JsonNode read = rpcSuccess("resources/read", "{\"uri\":\"" + uri + "\"}");
            JsonNode content = read.get("contents").get(0);
            assertEquals(uri, content.get("uri").asText());
            assertEquals("application/json", content.get("mimeType").asText());
            assertNotNull(MAPPER.readTree(content.get("text").asText()));
        }

        JsonNode docTextRes = rpcSuccess("resources/read", "{\"uri\":\"iped://sources/caseA/docs/2/text\"}");
        JsonNode textContent = docTextRes.get("contents").get(0);
        assertEquals("text/plain", textContent.get("mimeType").asText());
        String txt = textContent.get("text").asText();
        assertTrue(txt.contains("totalChars:"));
        assertTrue(txt.contains("hasMore: true"));
        assertTrue(txt.contains("Linha 0000"));

        JsonNode promptList = rpcSuccess("prompts/list", null);
        assertEquals(1, promptList.get("prompts").size());
        assertEquals(McpPrompts.PROMPT_FORENSIC_QUERY_GUIDE, promptList.get("prompts").get(0).get("name").asText());

        JsonNode promptGet = rpcSuccess("prompts/get",
                "{\"name\":\"iped_forensic_query_guide\",\"arguments\":{\"investigationGoal\":\"Find financial contracts\"}}");
        String promptText = promptGet.get("messages").get(0).get("content").get("text").asText();
        assertTrue(promptText.contains("Find financial contracts"));
        assertTrue(promptText.contains("ufed:"));
        assertTrue(promptText.contains("bookmarks"));
    }

    @Test
    public void testBookmarkMutationToolsFullLifecycle() throws Exception {
        // 1. Create bookmark with comment, color, inReport
        JsonNode created = callToolSuccess("iped_create_bookmark",
                "{\"name\":\"McpTag\",\"comment\":\"Initial note\",\"color\":\"#FF3366\",\"inReport\":true}");
        assertEquals("McpTag", created.get("name").asText());
        assertEquals("Initial note", created.get("comment").asText());
        assertEquals("#FF3366", created.get("color").asText());
        assertTrue(created.get("inReport").asBoolean());

        // 2. Update comment
        JsonNode updated = callToolSuccess("iped_update_bookmark_comment",
                "{\"name\":\"McpTag\",\"comment\":\"Updated via MCP\"}");
        assertEquals("Updated via MCP", updated.get("comment").asText());

        // 3. Add and remove specific items
        JsonNode addedItems = callToolSuccess("iped_update_bookmark_items",
                "{\"name\":\"McpTag\",\"action\":\"add\",\"docs\":[{\"source\":\"caseA\",\"id\":2},{\"source\":\"caseB\",\"id\":0}]}");
        assertEquals(2L, addedItems.get("modified").asLong());
        assertEquals(2L, addedItems.get("count").asLong());

        JsonNode removedItems = callToolSuccess("iped_update_bookmark_items",
                "{\"name\":\"McpTag\",\"action\":\"remove\",\"docs\":[{\"source\":\"caseB\",\"id\":0}]}");
        assertEquals(1L, removedItems.get("modified").asLong());
        assertEquals(1L, removedItems.get("count").asLong());

        // 4. Apply query add & remove
        JsonNode appliedAdd = callToolSuccess("iped_apply_bookmark_query",
                "{\"name\":\"McpTag\",\"action\":\"add\",\"query\":\"ext:txt\"}");
        assertEquals(3L, appliedAdd.get("matched").asLong());
        assertEquals(3L, appliedAdd.get("count").asLong());

        JsonNode appliedRem = callToolSuccess("iped_apply_bookmark_query",
                "{\"name\":\"McpTag\",\"action\":\"remove\",\"query\":\"ext:txt\",\"sources\":[\"caseB\"]}");
        assertEquals(1L, appliedRem.get("matched").asLong());
        assertEquals(2L, appliedRem.get("count").asLong());

        // 5. Delete bookmark
        JsonNode deleted = callToolSuccess("iped_delete_bookmark", "{\"name\":\"McpTag\"}");
        assertTrue(deleted.get("deleted").asBoolean());

        // Second delete -> isError: true
        JsonNode delAgain = callToolRaw("iped_delete_bookmark", "{\"name\":\"McpTag\"}");
        assertTrue(delAgain.get("isError").asBoolean());
    }

    @Test
    public void testReadOnlyModeHidesAndBlocksBookmarkMutations() throws Exception {
        fixture.startServer(new ApiSecurityConfig(null, true, Collections.emptySet(), 1000));
        try {
            // POST /mcp must pass ReadOnlyFilter
            JsonNode listRes = rpcSuccess("tools/list", null);
            JsonNode tools = listRes.get("tools");
            assertEquals(10, tools.size());
            Set<String> names = new HashSet<>();
            for (JsonNode t : tools) {
                names.add(t.get("name").asText());
            }
            assertFalse(names.contains("iped_create_bookmark"));
            assertFalse(names.contains("iped_delete_bookmark"));
            assertFalse(names.contains("iped_update_bookmark_comment"));
            assertFalse(names.contains("iped_update_bookmark_items"));
            assertFalse(names.contains("iped_apply_bookmark_query"));

            // Direct calls to all 5 mutating tools must return isError: true and not alter state
            Map<String, String> mutatingCalls = new LinkedHashMap<>();
            mutatingCalls.put("iped_create_bookmark", "{\"name\":\"ShouldNotExist\"}");
            mutatingCalls.put("iped_delete_bookmark", "{\"name\":\"Suspeito\"}");
            mutatingCalls.put("iped_update_bookmark_comment", "{\"name\":\"Suspeito\",\"comment\":\"hacked\"}");
            mutatingCalls.put("iped_update_bookmark_items",
                    "{\"name\":\"Suspeito\",\"action\":\"add\",\"docs\":[{\"source\":\"caseA\",\"id\":0}]}");
            mutatingCalls.put("iped_apply_bookmark_query",
                    "{\"name\":\"Suspeito\",\"action\":\"add\",\"query\":\"*\"}");

            for (Map.Entry<String, String> entry : mutatingCalls.entrySet()) {
                JsonNode res = callToolRaw(entry.getKey(), entry.getValue());
                assertTrue("Expected isError=true for " + entry.getKey(), res.get("isError").asBoolean());
                assertTrue(res.get("content").get(0).get("text").asText().contains("--read-only"));
            }

            assertFalse(Sources.multiSource.getMultiBookmarks().getBookmarkSet().contains("ShouldNotExist"));
            assertTrue(Sources.multiSource.getMultiBookmarks().getBookmarkSet().contains("Suspeito"));
        } finally {
            fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
        }
    }

    @Test
    public void testBearerAuthAndCorsPreflightForMcp() throws Exception {
        fixture.startServer(new ApiSecurityConfig(TEST_TOKEN, false, Set.of(ALLOWED_ORIGIN), 1000));
        try {
            String pingBody = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";

            // No token -> 401
            assertEquals(401, fixture.postJson("/mcp", pingBody, null).statusCode());

            // Wrong token -> 401
            assertEquals(401, fixture.postJson("/mcp", pingBody,
                    Map.of("Authorization", "Bearer wrong")).statusCode());

            // Valid token + CORS origin -> 200 + exposed MCP-Protocol-Version
            HttpResponse<String> ok = fixture.postJson("/mcp", pingBody,
                    Map.of("Authorization", "Bearer " + TEST_TOKEN, "Origin", ALLOWED_ORIGIN));
            assertEquals(200, ok.statusCode());
            assertEquals(ALLOWED_ORIGIN, ok.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertTrue(ok.headers().firstValue("Access-Control-Expose-Headers").orElse("")
                    .contains(McpProtocol.HEADER_PROTOCOL_VERSION));

            // Preflight OPTIONS /mcp -> 204 allowing MCP-Protocol-Version and Mcp-Session-Id
            HttpResponse<String> preflight = fixture.options("/mcp", Map.of(
                    "Origin", ALLOWED_ORIGIN,
                    "Access-Control-Request-Method", "POST",
                    "Access-Control-Request-Headers", "Authorization, Content-Type, MCP-Protocol-Version"));
            assertEquals(204, preflight.statusCode());
            String allowHeaders = preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("");
            assertTrue(allowHeaders.contains("MCP-Protocol-Version"));
            assertTrue(allowHeaders.contains("Mcp-Session-Id"));
            assertTrue(preflight.headers().firstValue("Access-Control-Expose-Headers").orElse("")
                    .contains("MCP-Protocol-Version"));
        } finally {
            fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
        }
    }

    @Test
    public void testJsonRpcErrorsBatchAndDomainErrors() throws Exception {
        // -32700 Parse error
        HttpResponse<String> parseErr = fixture.postJson("/mcp", "{malformed json", null);
        assertEquals(200, parseErr.statusCode());
        assertEquals(McpProtocol.PARSE_ERROR, MAPPER.readTree(parseErr.body()).get("error").get("code").asInt());

        // -32600 Invalid Request (bad jsonrpc, missing method, empty batch)
        assertRpcErrorCode("{\"jsonrpc\":\"1.0\",\"id\":1,\"method\":\"ping\"}", McpProtocol.INVALID_REQUEST);
        assertRpcErrorCode("{\"jsonrpc\":\"2.0\",\"id\":2}", McpProtocol.INVALID_REQUEST);
        assertRpcErrorCode("[]", McpProtocol.INVALID_REQUEST);

        // -32601 Method not found (unknown method, unknown resource, unknown prompt)
        assertRpcErrorCode("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"unknown/method\"}",
                McpProtocol.METHOD_NOT_FOUND);
        assertRpcErrorCode(
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"resources/read\",\"params\":{\"uri\":\"iped://does/not/exist\"}}",
                McpProtocol.METHOD_NOT_FOUND);
        assertRpcErrorCode(
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"prompts/get\",\"params\":{\"name\":\"no_such_prompt\"}}",
                McpProtocol.METHOD_NOT_FOUND);

        // -32602 Invalid params (unknown tool, non-object arguments)
        assertRpcErrorCode(
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"no_such_tool\",\"arguments\":{}}}",
                McpProtocol.INVALID_PARAMS);
        assertRpcErrorCode(
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"iped_search\",\"arguments\":[1,2]}}",
                McpProtocol.INVALID_PARAMS);

        // JSON-RPC Batch: mixed requests + notification -> array of 2 responses
        String mixedBatch = "["
                + "{\"jsonrpc\":\"2.0\",\"id\":101,\"method\":\"ping\"},"
                + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"},"
                + "{\"jsonrpc\":\"2.0\",\"id\":102,\"method\":\"tools/call\",\"params\":{\"name\":\"iped_list_bookmarks\",\"arguments\":{}}}"
                + "]";
        HttpResponse<String> batchResp = fixture.postJson("/mcp", mixedBatch, null);
        assertEquals(200, batchResp.statusCode());
        JsonNode batchJson = MAPPER.readTree(batchResp.body());
        assertTrue(batchJson.isArray());
        assertEquals(2, batchJson.size());
        assertEquals(101, batchJson.get(0).get("id").asInt());
        assertEquals(102, batchJson.get(1).get("id").asInt());

        // Notification-only batch -> 202 Accepted with empty body
        String notifBatch = "[{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}]";
        HttpResponse<String> notifBatchResp = fixture.postJson("/mcp", notifBatch, null);
        assertEquals(202, notifBatchResp.statusCode());
        assertTrue(notifBatchResp.body() == null || notifBatchResp.body().isEmpty());

        // Domain errors -> isError: true
        JsonNode badLucene = callToolRaw("iped_search", "{\"query\":\"name:(\"}");
        assertTrue(badLucene.get("isError").asBoolean());

        JsonNode badSource = callToolRaw("iped_read_document_text", "{\"sourceID\":\"unknownCase\",\"id\":0}");
        assertTrue(badSource.get("isError").asBoolean());

        JsonNode badLimit = callToolRaw("iped_search", "{\"limit\":500}");
        assertTrue(badLimit.get("isError").asBoolean());

        // Stale cursor (409 Conflict) -> isError: true
        JsonNode p1 = callToolSuccess("iped_search", "{\"limit\":2,\"sort\":[\"-size\"]}");
        String staleCursor = p1.get("nextCursor").asText();
        Map<String, IPEDSource> reinit = new LinkedHashMap<>();
        reinit.put("caseA", fixture.sourceA);
        reinit.put("caseB", fixture.sourceB);
        Sources.initFromSources(reinit);
        JsonNode staleRes = callToolRaw("iped_search",
                "{\"limit\":2,\"sort\":[\"-size\"],\"cursor\":\"" + staleCursor + "\"}");
        assertTrue(staleRes.get("isError").asBoolean());

        // Text extraction timeout (504) -> isError: true
        TextExtractionService.setTimeoutMillisOverrideForTesting(100L);
        TextExtractionService.setCustomExtractorForTesting((src, item, writer, deadline) -> Thread.sleep(1500L));
        JsonNode timeoutRes = callToolRaw("iped_read_document_text", "{\"sourceID\":\"caseA\",\"id\":3}");
        assertTrue(timeoutRes.get("isError").asBoolean());
        assertTrue(timeoutRes.get("content").get(0).get("text").asText().toLowerCase().contains("timed out"));
    }

    // ---- Helpers ----

    private void assertInitializeVersion(String requested, String expectedNegotiated) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\""
                + requested + "\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1.0\"}}}";
        HttpResponse<String> resp = fixture.postJson("/mcp", body, null);
        assertEquals(200, resp.statusCode());
        assertEquals(expectedNegotiated, resp.headers().firstValue(McpProtocol.HEADER_PROTOCOL_VERSION).orElse(""));
        JsonNode json = MAPPER.readTree(resp.body());
        JsonNode res = json.get("result");
        assertEquals(expectedNegotiated, res.get("protocolVersion").asText());
        assertEquals(McpProtocol.SERVER_NAME, res.get("serverInfo").get("name").asText());
        assertEquals(Version.APP_VERSION, res.get("serverInfo").get("version").asText());
        assertTrue(res.get("capabilities").has("tools"));
        assertTrue(res.get("capabilities").has("resources"));
        assertTrue(res.get("capabilities").has("prompts"));
        assertFalse(res.get("instructions").asText().isBlank());
    }

    private JsonNode rpcSuccess(String method, String paramsJson) throws Exception {
        String body = paramsJson == null
                ? "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\"}"
                : "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
        HttpResponse<String> resp = fixture.postJson("/mcp", body, null);
        assertEquals("Unexpected HTTP status for " + method + ": " + resp.body(), 200, resp.statusCode());
        JsonNode json = MAPPER.readTree(resp.body());
        assertFalse("Unexpected JSON-RPC error: " + resp.body(), json.has("error"));
        return json.get("result");
    }

    private JsonNode callToolRaw(String toolName, String argsJson) throws Exception {
        String params = "{\"name\":\"" + toolName + "\",\"arguments\":" + (argsJson != null ? argsJson : "{}") + "}";
        return rpcSuccess("tools/call", params);
    }

    private JsonNode callToolSuccess(String toolName, String argsJson) throws Exception {
        JsonNode res = callToolRaw(toolName, argsJson);
        assertFalse("Tool " + toolName + " returned isError=true: " + res, res.path("isError").asBoolean());
        assertFalse("structuredContent should not be duplicated on the wire", res.has("structuredContent"));
        String text = res.get("content").get(0).get("text").asText();
        return MAPPER.readTree(text);
    }

    private void assertRpcErrorCode(String body, int expectedCode) throws Exception {
        HttpResponse<String> resp = fixture.postJson("/mcp", body, null);
        assertEquals(200, resp.statusCode());
        JsonNode json = MAPPER.readTree(resp.body());
        assertTrue("Expected JSON-RPC error for body: " + body, json.has("error"));
        assertEquals(expectedCode, json.get("error").get("code").asInt());
    }
}
