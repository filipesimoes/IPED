package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Collections;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.webapi.Sources;
import iped.engine.webapi.filter.ApiSecurityConfig;

public class BookmarksV2IntegrationTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("bookmarks-suite"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDownClass() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testListAndCommentAndNegativeOneRegression() throws Exception {
        // List existing bookmarks
        HttpResponse<String> listResp = fixture.get("/v2/bookmarks", null);
        assertEquals(200, listResp.statusCode());
        JsonNode listJson = WebApiV2TestFixture.MAPPER.readTree(listResp.body());
        assertTrue(listJson.get("totalBookmarks").asInt() >= 2);

        // Update comment on existing bookmark that exists ONLY on caseA (Suspeito)
        HttpResponse<String> updResp = fixture.putJson("/v2/bookmarks/Suspeito/comment",
                "{\"comment\":\"Atualizado via API v2\"}", null);
        assertEquals(200, updResp.statusCode());
        JsonNode updJson = WebApiV2TestFixture.MAPPER.readTree(updResp.body());
        assertEquals("Atualizado via API v2", updJson.get("comment").asText());
        assertEquals(2, updJson.get("countsBySource").get("caseA").asInt());

        // Regression check: updating comment on caseA-only bookmark must NOT pollute bookmarkId == -1 on caseB
        assertNull(Sources.multiSource.getMultiBookmarks().getBookmarkComment("NonExistentBookmarkName"));

        // Updating comment on non-existent bookmark -> 404
        HttpResponse<String> missingResp = fixture.putJson("/v2/bookmarks/NaoExiste/comment",
                "{\"comment\":\"fail\"}", null);
        assertEquals(404, missingResp.statusCode());
    }

    @Test
    public void testCrudItemsAndApplyQueryNoOrphans() throws Exception {
        // 1. apply-query with 0 matches must NOT create an orphan bookmark
        HttpResponse<String> zeroMatch = fixture.postJson("/v2/bookmarks/OrphanCheck/apply-query",
                "{\"query\":\"name:definitely_no_such_item_xyz\",\"action\":\"add\"}", null);
        assertEquals(200, zeroMatch.statusCode());
        JsonNode zeroJson = WebApiV2TestFixture.MAPPER.readTree(zeroMatch.body());
        assertEquals(0, zeroJson.get("matched").asLong());
        assertEquals(0, zeroJson.get("modified").asLong());
        assertFalse(Sources.multiSource.getMultiBookmarks().getBookmarkSet().contains("OrphanCheck"));

        // 2. apply-query with matches across both cases (ext:txt -> caseA/2, caseA/4, caseB/0)
        HttpResponse<String> addBulk = fixture.postJson("/v2/bookmarks/BulkTxt/apply-query",
                "{\"query\":\"ext:txt\",\"action\":\"add\"}", null);
        assertEquals(200, addBulk.statusCode());
        JsonNode addJson = WebApiV2TestFixture.MAPPER.readTree(addBulk.body());
        assertEquals(3, addJson.get("matched").asLong());
        assertEquals(3, addJson.get("modified").asLong());
        assertEquals(3, addJson.get("count").asLong());
        assertEquals(2, addJson.get("countsBySource").get("caseA").asInt());
        assertEquals(1, addJson.get("countsBySource").get("caseB").asInt());

        // 3. apply-query remove on caseB only
        HttpResponse<String> remBulk = fixture.postJson("/v2/bookmarks/BulkTxt/apply-query",
                "{\"query\":\"ext:txt\",\"sources\":[\"caseB\"],\"action\":\"remove\"}", null);
        assertEquals(200, remBulk.statusCode());
        JsonNode remJson = WebApiV2TestFixture.MAPPER.readTree(remBulk.body());
        assertEquals(1, remJson.get("matched").asLong());
        assertEquals(1, remJson.get("modified").asLong());
        assertEquals(2, remJson.get("count").asLong());

        // 4. Create explicit bookmark + batch /items add/remove + delete
        HttpResponse<String> createResp = fixture.postJson("/v2/bookmarks/ManualTag",
                "{\"comment\":\"Criado manualmente\",\"inReport\":true}", null);
        assertEquals(201, createResp.statusCode());
        JsonNode created = WebApiV2TestFixture.MAPPER.readTree(createResp.body());
        assertEquals("Criado manualmente", created.get("comment").asText());
        assertTrue(created.get("inReport").asBoolean());

        HttpResponse<String> itemsResp = fixture.putJson("/v2/bookmarks/ManualTag/items",
                "{\"action\":\"add\",\"docs\":[{\"source\":\"caseA\",\"id\":3},{\"source\":\"caseB\",\"id\":1}]}",
                null);
        assertEquals(200, itemsResp.statusCode());
        assertEquals(2, WebApiV2TestFixture.MAPPER.readTree(itemsResp.body()).get("modified").asLong());

        HttpResponse<String> delResp = fixture.delete("/v2/bookmarks/ManualTag", null);
        assertEquals(204, delResp.statusCode());

        HttpResponse<String> delAgain = fixture.delete("/v2/bookmarks/ManualTag", null);
        assertEquals(404, delAgain.statusCode());
    }

    @Test
    public void testBookmarksBlockedInReadOnlyMode() throws Exception {
        fixture.startServer(new ApiSecurityConfig(null, true, Collections.emptySet(), 1000));
        try {
            // GET is allowed
            assertEquals(200, fixture.get("/v2/bookmarks", null).statusCode());
            // Mutations are blocked with 403
            assertEquals(403, fixture.postJson("/v2/bookmarks/Blocked", "{}", null).statusCode());
            assertEquals(403, fixture.putJson("/v2/bookmarks/Suspeito/comment", "{\"comment\":\"x\"}", null).statusCode());
            assertEquals(403, fixture.postJson("/v2/bookmarks/Suspeito/apply-query",
                    "{\"query\":\"*\",\"action\":\"add\"}", null).statusCode());
            assertEquals(403, fixture.delete("/v2/bookmarks/Suspeito", null).statusCode());
        } finally {
            fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
        }
    }
}
