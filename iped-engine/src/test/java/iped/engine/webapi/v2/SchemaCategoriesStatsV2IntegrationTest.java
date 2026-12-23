package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.properties.ExtraProperties;

public class SchemaCategoriesStatsV2IntegrationTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUp() throws Exception {
        fixture = WebApiV2TestFixture.create(tempFolder.newFolder("schema-cat-stats-v2"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testSchemaFieldsGlobalAndPerSource() throws Exception {
        HttpResponse<String> resp = fixture.get("/v2/schema/fields", null);
        assertEquals(200, resp.statusCode());

        JsonNode root = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        JsonNode fields = root.get("fields");
        assertNotNull(fields);
        assertTrue(fields.isArray());

        Map<String, JsonNode> byName = new HashMap<>();
        for (JsonNode f : fields) {
            byName.put(f.get("name").asText(), f);
        }

        assertEquals("long", byName.get("size").get("type").asText());
        assertTrue(byName.get("size").get("hasDocValues").asBoolean());
        assertTrue(byName.get("size").get("hasPoints").asBoolean());

        assertEquals("date", byName.get("modified").get("type").asText());
        assertEquals("binary", byName.get("thumbnail").get("type").asText());
        assertFalse(byName.get("thumbnail").get("hasDocValues").asBoolean());

        assertEquals("geo", byName.get(ExtraProperties.LOCATIONS).get("type").asText());
        assertTrue(byName.get(ExtraProperties.LOCATIONS).get("hasDocValues").asBoolean());
        assertTrue(byName.get(ExtraProperties.LOCATIONS).get("multivalued").asBoolean());
        assertFalse("Internal geo_ssdv_* must not leak",
                byName.containsKey("geo_ssdv_" + ExtraProperties.LOCATIONS));

        // Per-source filter: caseB has no thumbnail or locations
        HttpResponse<String> respB = fixture.get("/v2/schema/fields?sourceID=caseB", null);
        assertEquals(200, respB.statusCode());
        Map<String, JsonNode> byNameB = new HashMap<>();
        for (JsonNode f : WebApiV2TestFixture.MAPPER.readTree(respB.body()).get("fields")) {
            byNameB.put(f.get("name").asText(), f);
        }
        assertFalse(byNameB.containsKey("thumbnail"));
        assertFalse(byNameB.containsKey(ExtraProperties.LOCATIONS));

        // Unknown source -> 404
        assertEquals(404, fixture.get("/v2/schema/fields?sourceID=unknown", null).statusCode());
    }

    @Test
    public void testCategoriesTreeGlobalAndPerSource() throws Exception {
        HttpResponse<String> resp = fixture.get("/v2/categories/tree", null);
        assertEquals(200, resp.statusCode());

        JsonNode root = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals("Categories", root.get("name").asText());
        assertTrue(root.get("children").isArray());
        assertTrue(root.get("children").size() >= 2);

        HttpResponse<String> respA = fixture.get("/v2/categories/tree?sourceID=caseA", null);
        assertEquals(200, respA.statusCode());
        assertEquals("Categories", WebApiV2TestFixture.MAPPER.readTree(respA.body()).get("name").asText());
    }

    @Test
    public void testStatsAndTopLeafCategories() throws Exception {
        HttpResponse<String> resp = fixture.get("/v2/stats?topCategories=5", null);
        assertEquals(200, resp.statusCode());

        JsonNode json = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals(2, json.get("totalSources").asInt());
        assertEquals(5L, json.get("totalItems").asLong());
        assertEquals(2, json.get("totalBookmarks").asInt());
        assertEquals(2L, json.get("totalSelected").asLong());

        Map<String, JsonNode> sourcesById = new HashMap<>();
        for (JsonNode s : json.get("sources")) {
            sourcesById.put(s.get("id").asText(), s);
        }
        assertTrue(sourcesById.get("caseA").get("hasNeo4j").asBoolean());
        assertTrue(sourcesById.get("caseA").get("hasOcrDb").asBoolean());
        assertFalse(sourcesById.get("caseA").get("report").asBoolean());

        assertFalse(sourcesById.get("caseB").get("hasNeo4j").asBoolean());
        assertFalse(sourcesById.get("caseB").get("hasOcrDb").asBoolean());
        assertTrue(sourcesById.get("caseB").get("report").asBoolean());

        // topCategories must ONLY contain leaf categories (no synthetic root "Categories" or parent "Documents")
        JsonNode topCats = json.get("topCategories");
        assertTrue(topCats.isArray());
        assertEquals(3, topCats.size());
        for (JsonNode c : topCats) {
            String name = c.get("name").asText();
            assertFalse("Root node must not appear in topCategories", "Categories".equals(name));
            assertFalse("Parent aggregator node must not appear in topCategories", "Documents".equals(name));
        }
    }

    @Test
    public void testSwaggerExposesV2AndBearerAuth() throws Exception {
        HttpResponse<String> resp = fixture.get("/swagger.json", null);
        assertEquals(200, resp.statusCode());
        JsonNode swagger = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        JsonNode paths = swagger.get("paths");
        assertNotNull(paths);
        assertTrue(paths.has("/v2/search"));
        assertTrue(paths.has("/v2/docs"));
        assertTrue(paths.has("/v2/schema/fields"));
        assertTrue(paths.has("/v2/categories/tree"));
        assertTrue(paths.has("/v2/stats"));
        assertTrue(paths.has("/v2/health"));
        assertTrue(swagger.has("securityDefinitions"));
        assertTrue(swagger.get("securityDefinitions").has("bearerAuth"));
    }
}
