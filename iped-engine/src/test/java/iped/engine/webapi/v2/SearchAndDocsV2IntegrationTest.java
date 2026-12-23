package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.data.IPEDSource;
import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;

public class SearchAndDocsV2IntegrationTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUp() throws Exception {
        fixture = WebApiV2TestFixture.create(tempFolder.newFolder("search-docs-v2"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testCursorPaginationNoDuplicatesOrOmissionsAcrossSorts() throws Exception {
        List<List<String>> sortVariants = List.of(
                List.of("-size"),
                List.of("-length"),
                List.of("+modified"),
                List.of("+name"),
                List.of("category"),
                List.of("score"));

        for (List<String> sort : sortVariants) {
            Set<String> seen = new HashSet<>();
            String cursor = null;
            Long expectedTotal = null;
            int pages = 0;

            do {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("query", "");
                body.put("sort", sort);
                body.put("limit", 2);
                if (cursor != null) {
                    body.put("cursor", cursor);
                }

                HttpResponse<String> resp = fixture.postJson("/v2/search",
                        WebApiV2TestFixture.MAPPER.writeValueAsString(body), null);
                assertEquals("Sort " + sort + " failed: " + resp.body(), 200, resp.statusCode());

                JsonNode json = WebApiV2TestFixture.MAPPER.readTree(resp.body());
                long total = json.get("total").asLong();
                assertEquals("EQUAL_TO", json.get("totalRelation").asText());
                if (expectedTotal == null) {
                    expectedTotal = total;
                    assertEquals(5L, total); // 3 in caseA + 2 in caseB (treeNode excluded)
                } else {
                    assertEquals(expectedTotal.longValue(), total);
                }

                for (JsonNode hit : json.get("hits")) {
                    String key = hit.get("source").asText() + ":" + hit.get("id").asInt();
                    assertTrue("Duplicate hit " + key + " for sort " + sort, seen.add(key));
                    assertFalse("thumbnail must not be present by default", hit.get("fields").has("thumbnail"));
                    assertFalse("bookmarks must be omitted by default in /v2/search", hit.has("bookmarks"));
                    assertFalse("selected must be omitted by default in /v2/search", hit.has("selected"));
                }

                JsonNode nextCursorNode = json.get("nextCursor");
                cursor = (nextCursorNode != null && !nextCursorNode.isNull()) ? nextCursorNode.asText() : null;
                pages++;
                assertTrue("Pagination loop exceeded expected pages", pages <= 5);
            } while (cursor != null);

            assertEquals("Missing items for sort " + sort, 5, seen.size());
        }
    }

    @Test
    public void testContentBlockJoinQueryAndScore() throws Exception {
        String body = """
                {
                  "query": "secreto",
                  "includeScore": true,
                  "fields": ["name", "size"]
                }
                """;
        HttpResponse<String> resp = fixture.postJson("/v2/search", body, null);
        assertEquals(200, resp.statusCode());
        JsonNode json = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals(3L, json.get("total").asLong());
        for (JsonNode hit : json.get("hits")) {
            assertTrue(hit.get("score").asDouble() > 0.0);
        }
    }

    @Test
    public void testStructuredFiltersAndVirtualBookmarksSelected() throws Exception {
        // 1. Exact MIME filter on tokenized field contentType
        String mimeReq = """
                {
                  "filters": [{"field": "contentType", "op": "eq", "value": "application/pdf"}]
                }
                """;
        HttpResponse<String> mimeResp = fixture.postJson("/v2/search", mimeReq, null);
        assertEquals(200, mimeResp.statusCode());
        assertEquals(2L, WebApiV2TestFixture.MAPPER.readTree(mimeResp.body()).get("total").asLong());

        // 2. Category hierarchical expansion: "Documents" -> PDF Documents + Text Documents (3 items)
        String catReq = """
                {
                  "filters": [{"field": "category", "op": "eq", "value": "Documents"}]
                }
                """;
        HttpResponse<String> catResp = fixture.postJson("/v2/search", catReq, null);
        assertEquals(200, catResp.statusCode());
        assertEquals(3L, WebApiV2TestFixture.MAPPER.readTree(catResp.body()).get("total").asLong());

        // 3. Range filter using alias "length"
        String rangeReq = """
                {
                  "filters": [{"field": "length", "op": "range", "min": 100000, "max": 400000}]
                }
                """;
        HttpResponse<String> rangeResp = fixture.postJson("/v2/search", rangeReq, null);
        assertEquals(200, rangeResp.statusCode());
        assertEquals(2L, WebApiV2TestFixture.MAPPER.readTree(rangeResp.body()).get("total").asLong());

        // 4. Virtual bookmarks & selected filters + includeBookmarks=true
        String bmReq = """
                {
                  "filters": [{"field": "bookmarks", "op": "in", "values": ["Suspeito", "Importante"]}],
                  "includeBookmarks": true
                }
                """;
        HttpResponse<String> bmResp = fixture.postJson("/v2/search", bmReq, null);
        assertEquals(200, bmResp.statusCode());
        JsonNode bmJson = WebApiV2TestFixture.MAPPER.readTree(bmResp.body());
        assertEquals(3L, bmJson.get("total").asLong());
        for (JsonNode hit : bmJson.get("hits")) {
            assertTrue(hit.has("bookmarks"));
            assertTrue(hit.has("selected"));
        }

        String selReq = """
                {
                  "filters": [{"field": "selected", "op": "eq", "value": true}]
                }
                """;
        HttpResponse<String> selResp = fixture.postJson("/v2/search", selReq, null);
        assertEquals(200, selResp.statusCode());
        assertEquals(2L, WebApiV2TestFixture.MAPPER.readTree(selResp.body()).get("total").asLong());

        // 5. Absent dynamic field in filter returns 0 hits (not 400)
        String absentReq = """
                {
                  "filters": [{"field": "nonExistentDynamicMeta", "op": "eq", "value": "abc"}]
                }
                """;
        HttpResponse<String> absentResp = fixture.postJson("/v2/search", absentReq, null);
        assertEquals(200, absentResp.statusCode());
        assertEquals(0L, WebApiV2TestFixture.MAPPER.readTree(absentResp.body()).get("total").asLong());
    }

    @Test
    public void testInvalidSortAndCursorErrors() throws Exception {
        // Unknown sort field -> 400
        HttpResponse<String> badSort = fixture.postJson("/v2/search", "{\"sort\": [\"unknownField\"]}", null);
        assertEquals(400, badSort.statusCode());

        // Non-DocValues sort field (thumbnail) -> 400
        HttpResponse<String> noDvSort = fixture.postJson("/v2/search", "{\"sort\": [\"thumbnail\"]}", null);
        assertEquals(400, noDvSort.statusCode());

        // Valid page 1 cursor, then reuse with different sort -> 400
        HttpResponse<String> page1 = fixture.postJson("/v2/search", "{\"limit\": 2, \"sort\": [\"-size\"]}", null);
        assertEquals(200, page1.statusCode());
        String cursor = WebApiV2TestFixture.MAPPER.readTree(page1.body()).get("nextCursor").asText();
        assertNotNull(cursor);

        HttpResponse<String> mismatch = fixture.postJson("/v2/search",
                "{\"limit\": 2, \"sort\": [\"+size\"], \"cursor\": \"" + cursor + "\"}", null);
        assertEquals(400, mismatch.statusCode());

        // Simulate Sources generation change -> 409 Conflict
        Map<String, IPEDSource> reinit = new LinkedHashMap<>();
        reinit.put("caseA", fixture.sourceA);
        reinit.put("caseB", fixture.sourceB);
        Sources.initFromSources(reinit);

        HttpResponse<String> stale = fixture.postJson("/v2/search",
                "{\"limit\": 2, \"sort\": [\"-size\"], \"cursor\": \"" + cursor + "\"}", null);
        assertEquals(409, stale.statusCode());
    }

    @Test
    public void testMultiCaseDocsBatchWithMissingAndUnknownSource() throws Exception {
        String req = """
                {
                  "docs": [
                    {"source": "caseB", "id": 0},
                    {"source": "caseA", "id": 9999},
                    {"source": "caseA", "id": 0}
                  ],
                  "fields": ["name", "length"]
                }
                """;
        HttpResponse<String> resp = fixture.postJson("/v2/docs", req, null);
        assertEquals(200, resp.statusCode());
        JsonNode json = WebApiV2TestFixture.MAPPER.readTree(resp.body());

        JsonNode docs = json.get("docs");
        assertEquals(2, docs.size());
        // Order preserved: caseB:0 then caseA:0
        assertEquals("caseB", docs.get(0).get("source").asText());
        assertEquals(0, docs.get(0).get("id").asInt());
        assertEquals(307200L, docs.get(0).get("fields").get("size").asLong());
        assertTrue(docs.get(0).has("bookmarks"));
        assertTrue(docs.get(0).has("selected"));

        assertEquals("caseA", docs.get(1).get("source").asText());
        assertEquals(0, docs.get(1).get("id").asInt());
        assertEquals("Relatório_Confidencial.pdf", docs.get(1).get("fields").get("name").asText());

        JsonNode missing = json.get("missing");
        assertEquals(1, missing.size());
        assertEquals("caseA", missing.get(0).get("source").asText());
        assertEquals(9999, missing.get(0).get("id").asInt());

        // Unknown source -> 404
        String badSourceReq = """
                {
                  "docs": [{"source": "doesNotExist", "id": 0}]
                }
                """;
        HttpResponse<String> badResp = fixture.postJson("/v2/docs", badSourceReq, null);
        assertEquals(404, badResp.statusCode());
    }

    @Test
    public void testV1EndpointsBackwardCompatibility() throws Exception {
        assertEquals(200, fixture.get("/sources", null).statusCode());
        assertEquals(200, fixture.get("/categories", null).statusCode());
        assertEquals(200, fixture.get("/search?q=secreto", null).statusCode());
        assertEquals(200, fixture.get("/sources/caseA/docs/0", null).statusCode());
    }
}
