package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.webapi.filter.ApiSecurityConfig;

public class WebApiHardeningIntegrationTest {

    private static final String TEST_TOKEN = "super-secret-iped-token-123";
    private static final String ALLOWED_ORIGIN = "https://ui.iped.local";

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUp() throws Exception {
        fixture = WebApiV2TestFixture.create(tempFolder.newFolder("hardening-v2"));
        ApiSecurityConfig config = new ApiSecurityConfig(
                TEST_TOKEN,
                true, // readOnly = true
                Set.of(ALLOWED_ORIGIN),
                500);
        fixture.startServer(config);
    }

    @AfterClass
    public static void tearDown() {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testBearerAuthenticationAndHealthExemption() throws Exception {
        // Health endpoints are exempt from auth
        HttpResponse<String> healthV2 = fixture.get("/v2/health", null);
        assertEquals(200, healthV2.statusCode());
        JsonNode healthJson = WebApiV2TestFixture.MAPPER.readTree(healthV2.body());
        assertEquals("ok", healthJson.get("status").asText());
        assertTrue(healthJson.get("readOnly").asBoolean());
        assertTrue(healthJson.get("authEnabled").asBoolean());
        assertEquals(2, healthJson.get("sourcesLoaded").asInt());

        assertEquals(200, fixture.get("/health", null).statusCode());

        // Missing token -> 401 with standardized ApiErrorJSON
        HttpResponse<String> noAuth = fixture.get("/v2/stats", null);
        assertEquals(401, noAuth.statusCode());
        assertTrue(noAuth.headers().firstValue("WWW-Authenticate").orElse("").contains("Bearer"));
        JsonNode err = WebApiV2TestFixture.MAPPER.readTree(noAuth.body());
        assertEquals(401, err.get("status").asInt());
        assertEquals("Unauthorized", err.get("error").asText());
        assertEquals("/v2/stats", err.get("path").asText());

        // Wrong token -> 401
        HttpResponse<String> wrongAuth = fixture.get("/v2/stats",
                Map.of("Authorization", "Bearer wrong-token"));
        assertEquals(401, wrongAuth.statusCode());

        // Valid token -> 200
        HttpResponse<String> okAuth = fixture.get("/v2/stats",
                Map.of("Authorization", "Bearer " + TEST_TOKEN));
        assertEquals(200, okAuth.statusCode());
    }

    @Test
    public void testReadOnlyModeBlocksMutationsAllowsReadPosts() throws Exception {
        Map<String, String> auth = Map.of("Authorization", "Bearer " + TEST_TOKEN);

        // Read-only POST endpoints MUST succeed
        HttpResponse<String> searchResp = fixture.postJson("/v2/search", "{\"limit\": 5}", auth);
        assertEquals(200, searchResp.statusCode());

        HttpResponse<String> docsResp = fixture.postJson("/v2/docs",
                "{\"docs\": [{\"source\": \"caseA\", \"id\": 0}]}", auth);
        assertEquals(200, docsResp.statusCode());

        HttpResponse<String> v1BatchResp = fixture.postJson("/sources/caseA/docs/batch", "[0]", auth);
        assertEquals(200, v1BatchResp.statusCode());

        // Mutating endpoints MUST return 403 Forbidden with ApiErrorJSON
        HttpResponse<String> addSourceResp = fixture.postJson("/sources",
                "{\"id\": \"caseC\", \"path\": \"/tmp/caseC\"}", auth);
        assertEquals(403, addSourceResp.statusCode());
        JsonNode err = WebApiV2TestFixture.MAPPER.readTree(addSourceResp.body());
        assertEquals(403, err.get("status").asInt());
        assertEquals("Forbidden", err.get("error").asText());

        HttpResponse<String> addBookmarkResp = fixture.postJson("/sources/caseA/bookmarks/TestBm", "", auth);
        assertEquals(403, addBookmarkResp.statusCode());

        HttpResponse<String> selectResp = fixture.postJson("/sources/caseA/selection", "[0]", auth);
        assertEquals(403, selectResp.statusCode());
    }

    @Test
    public void testCorsPreflightAndResponseHeaders() throws Exception {
        // Preflight OPTIONS from allowed origin -> 204 with CORS headers (no auth required)
        HttpResponse<String> preflight = fixture.options("/v2/search", Map.of(
                "Origin", ALLOWED_ORIGIN,
                "Access-Control-Request-Method", "POST"));
        assertEquals(204, preflight.statusCode());
        assertEquals(ALLOWED_ORIGIN, preflight.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertTrue(preflight.headers().firstValue("Access-Control-Allow-Headers").orElse("").contains("Authorization"));

        // Preflight from disallowed origin -> 403
        HttpResponse<String> blockedPreflight = fixture.options("/v2/search", Map.of(
                "Origin", "https://evil.example",
                "Access-Control-Request-Method", "POST"));
        assertEquals(403, blockedPreflight.statusCode());

        // Normal authenticated request from allowed origin includes CORS headers
        HttpResponse<String> resp = fixture.get("/v2/health", Map.of("Origin", ALLOWED_ORIGIN));
        assertEquals(200, resp.statusCode());
        assertEquals(ALLOWED_ORIGIN, resp.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    }
}
