package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.webapi.filter.ApiSecurityConfig;

public class RelationV2IntegrationTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("relation-suite"));
        fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDownClass() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testParentAndAncestorsBottomUp() throws Exception {
        // Doc 2 -> parent 1 -> root 0
        HttpResponse<String> parentResp = fixture.get("/v2/sources/caseA/docs/2/parent?fields=name", null);
        assertEquals(200, parentResp.statusCode());
        JsonNode parentJson = WebApiV2TestFixture.MAPPER.readTree(parentResp.body());
        assertEquals("caseA", parentJson.get("source").asText());
        assertEquals(2, parentJson.get("id").asInt());
        assertEquals(1, parentJson.get("parentId").asInt());
        assertEquals("FolderDocs", parentJson.get("parent").get("fields").get("name").asText());

        // Root item -> 200 OK with parentId: null, parent: null
        HttpResponse<String> rootResp = fixture.get("/v2/sources/caseA/docs/0/parent", null);
        assertEquals(200, rootResp.statusCode());
        JsonNode rootJson = WebApiV2TestFixture.MAPPER.readTree(rootResp.body());
        assertTrue(rootJson.get("parentId").isNull());
        assertTrue(rootJson.get("parent").isNull());

        // Non-existent doc -> 404
        HttpResponse<String> notFound = fixture.get("/v2/sources/caseA/docs/9999/parent", null);
        assertEquals(404, notFound.statusCode());

        // Ancestors of doc 2: [immediateParent=1, root=0]
        HttpResponse<String> ancResp = fixture.get("/v2/sources/caseA/docs/2/ancestors?fields=name", null);
        assertEquals(200, ancResp.statusCode());
        JsonNode ancJson = WebApiV2TestFixture.MAPPER.readTree(ancResp.body());
        JsonNode ancestors = ancJson.get("ancestors");
        assertEquals(2, ancestors.size());
        assertEquals(1, ancestors.get(0).get("id").asInt());
        assertEquals("FolderDocs", ancestors.get(0).get("fields").get("name").asText());
        assertEquals(0, ancestors.get(1).get("id").asInt());
        assertEquals("EvidenceRoot", ancestors.get(1).get("fields").get("name").asText());
    }

    @Test
    public void testChildrenWithCursorPagination() throws Exception {
        // FolderDocs (id=1) has 3 children: 2, 3, 4
        HttpResponse<String> page1 = fixture.get("/v2/sources/caseA/docs/1/children?limit=2&fields=name", null);
        assertEquals(200, page1.statusCode());
        JsonNode p1 = WebApiV2TestFixture.MAPPER.readTree(page1.body());
        assertEquals(3, p1.get("total").asLong());
        assertEquals(2, p1.get("hits").size());
        assertEquals(2, p1.get("hits").get(0).get("id").asInt());
        assertEquals(3, p1.get("hits").get(1).get("id").asInt());
        String cursor = p1.get("nextCursor").asText();
        assertNotNull(cursor);

        HttpResponse<String> page2 = fixture.get("/v2/sources/caseA/docs/1/children?limit=2&cursor=" + cursor, null);
        assertEquals(200, page2.statusCode());
        JsonNode p2 = WebApiV2TestFixture.MAPPER.readTree(page2.body());
        assertEquals(1, p2.get("hits").size());
        assertEquals(4, p2.get("hits").get(0).get("id").asInt());
        assertTrue(p2.get("nextCursor") == null || p2.get("nextCursor").isNull());
    }

    @Test
    public void testDuplicatesCrossCaseScopedAndBlankHash() throws Exception {
        // caseA/2 shares dupHash with caseA/4 and caseB/0 (self excluded)
        HttpResponse<String> allResp = fixture.get("/v2/sources/caseA/docs/2/duplicates?fields=name", null);
        assertEquals(200, allResp.statusCode());
        JsonNode allJson = WebApiV2TestFixture.MAPPER.readTree(allResp.body());
        assertEquals(2, allJson.get("total").asLong());
        Set<String> found = new HashSet<>();
        for (JsonNode hit : allJson.get("hits")) {
            found.add(hit.get("source").asText() + ":" + hit.get("id").asInt());
        }
        assertEquals(Set.of("caseA:4", "caseB:0"), found);

        // Restricted to ?sources=caseB -> only caseB:0
        HttpResponse<String> scopedResp = fixture.get("/v2/sources/caseA/docs/2/duplicates?sources=caseB", null);
        assertEquals(200, scopedResp.statusCode());
        JsonNode scopedJson = WebApiV2TestFixture.MAPPER.readTree(scopedResp.body());
        assertEquals(1, scopedJson.get("total").asLong());
        assertEquals("caseB", scopedJson.get("hits").get(0).get("source").asText());
        assertEquals(0, scopedJson.get("hits").get(0).get("id").asInt());

        // Blank hash item (caseA/6) -> 0 duplicates
        HttpResponse<String> blankResp = fixture.get("/v2/sources/caseA/docs/6/duplicates", null);
        assertEquals(200, blankResp.statusCode());
        assertEquals(0, WebApiV2TestFixture.MAPPER.readTree(blankResp.body()).get("total").asLong());
    }

    @Test
    public void testReferencesAndReferencedBy() throws Exception {
        // caseA/2 references: caseA/3 (linkedItems), caseA/4 & caseB/0 (sharedHashes), caseB/1 (ufed:jumpTargets)
        HttpResponse<String> refResp = fixture.get("/v2/sources/caseA/docs/2/references?fields=name", null);
        assertEquals(200, refResp.statusCode());
        JsonNode refJson = WebApiV2TestFixture.MAPPER.readTree(refResp.body());
        Set<String> refs = new HashSet<>();
        for (JsonNode hit : refJson.get("hits")) {
            refs.add(hit.get("source").asText() + ":" + hit.get("id").asInt());
        }
        assertEquals(Set.of("caseA:3", "caseA:4", "caseB:0", "caseB:1"), refs);

        // caseB/1 (ufed:id = UFED-CaseB-Target-1) is referenced by caseA/2
        HttpResponse<String> refByUfed = fixture.get("/v2/sources/caseB/docs/1/referenced-by", null);
        assertEquals(200, refByUfed.statusCode());
        JsonNode refByUfedJson = WebApiV2TestFixture.MAPPER.readTree(refByUfed.body());
        assertEquals(1, refByUfedJson.get("total").asLong());
        assertEquals("caseA", refByUfedJson.get("hits").get(0).get("source").asText());
        assertEquals(2, refByUfedJson.get("hits").get(0).get("id").asInt());

        // caseA/3 (md5 = h2PreviewHash) is referenced by caseA/2 via linkedItems
        HttpResponse<String> refByHash = fixture.get("/v2/sources/caseA/docs/3/referenced-by", null);
        assertEquals(200, refByHash.statusCode());
        JsonNode refByHashJson = WebApiV2TestFixture.MAPPER.readTree(refByHash.body());
        assertEquals(1, refByHashJson.get("total").asLong());
        assertEquals("caseA", refByHashJson.get("hits").get(0).get("source").asText());
        assertEquals(2, refByHashJson.get("hits").get(0).get("id").asInt());

        // Item with no outgoing references (caseA/6) -> 0 hits (never bare MUST_NOT matching everything)
        HttpResponse<String> noRefs = fixture.get("/v2/sources/caseA/docs/6/references", null);
        assertEquals(200, noRefs.statusCode());
        assertEquals(0, WebApiV2TestFixture.MAPPER.readTree(noRefs.body()).get("total").asLong());
    }
}
