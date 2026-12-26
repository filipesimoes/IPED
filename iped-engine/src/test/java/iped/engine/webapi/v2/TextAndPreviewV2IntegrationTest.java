package iped.engine.webapi.v2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;

import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.v2.service.TextExtractionService;

public class TextAndPreviewV2IntegrationTest {

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("text-preview-suite"));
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
    public void testTextPaginationAndLruCacheHitWithoutReparse() throws Exception {
        // First request: cache miss -> invokes parser once
        HttpResponse<String> p1 = fixture.get("/v2/sources/caseA/docs/2/text?offset=0&length=200", null);
        assertEquals(200, p1.statusCode());
        JsonNode j1 = WebApiV2TestFixture.MAPPER.readTree(p1.body());
        assertEquals("caseA", j1.get("source").asText());
        assertEquals(2, j1.get("id").asInt());
        assertEquals(0, j1.get("offset").asLong());
        assertEquals(200, j1.get("length").asInt());
        assertTrue(j1.get("totalChars").asLong() > 100_000L);
        assertTrue(j1.get("hasMore").asBoolean());
        assertTrue(j1.get("text").asText().contains("Linha 0000"));
        assertEquals(1, TextExtractionService.getParseCount());
        assertEquals(0, TextExtractionService.getCacheHitCount());

        // Second request (different page across 64K block boundary): cache hit -> parser NOT re-invoked
        HttpResponse<String> p2 = fixture.get("/v2/sources/caseA/docs/2/text?offset=70000&length=250", null);
        assertEquals(200, p2.statusCode());
        JsonNode j2 = WebApiV2TestFixture.MAPPER.readTree(p2.body());
        assertEquals(70000, j2.get("offset").asLong());
        assertEquals(250, j2.get("length").asInt());
        assertTrue(j2.get("text").asText().contains("Linha "));
        assertEquals(1, TextExtractionService.getParseCount());
        assertEquals(1, TextExtractionService.getCacheHitCount());

        // Accept: text/plain negotiation
        HttpResponse<String> plain = fixture.get("/v2/sources/caseA/docs/2/text?offset=0&length=50",
                Map.of("Accept", "text/plain"));
        assertEquals(200, plain.statusCode());
        assertTrue(plain.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
        assertEquals(50, plain.body().length());
        assertTrue(plain.headers().firstValue("X-Total-Chars").isPresent());
        assertEquals("true", plain.headers().firstValue("X-Has-More").orElse(""));
        assertEquals(1, TextExtractionService.getParseCount());
        assertEquals(2, TextExtractionService.getCacheHitCount());
    }

    @Test
    public void testPersistentTextCacheRehydrationAcrossRestart() throws Exception {
        Path persistentDir = tempFolder.newFolder("persistent-text-cache").toPath();
        ApiSecurityConfig persistentCfg = new ApiSecurityConfig(null, false, Collections.emptySet(), 1000,
                persistentDir, 64, 30);
        fixture.startServer(persistentCfg);
        try {
            HttpResponse<String> first = fixture.get("/v2/sources/caseA/docs/3/text?offset=0&length=100", null);
            assertEquals(200, first.statusCode());
            assertTrue(WebApiV2TestFixture.MAPPER.readTree(first.body()).get("text").asText()
                    .contains("Documento curto"));
            assertEquals(1, TextExtractionService.getParseCount());

            // Simulate server restart by resetting in-memory cache instance (persistent dir stays on disk)
            TextExtractionService.resetForTesting();
            HttpResponse<String> afterRestart = fixture.get("/v2/sources/caseA/docs/3/text?offset=0&length=100", null);
            assertEquals(200, afterRestart.statusCode());
            assertTrue(WebApiV2TestFixture.MAPPER.readTree(afterRestart.body()).get("text").asText()
                    .contains("Documento curto"));
            // Rehydrated from persistentDir without re-invoking parser!
            assertEquals(0, TextExtractionService.getParseCount());
            assertEquals(1, TextExtractionService.getCacheHitCount());
        } finally {
            fixture.startServer(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
        }
    }

    @Test
    public void testTextTimeoutReturns504AndDoesNotCache() throws Exception {
        TextExtractionService.setTimeoutMillisOverrideForTesting(120L);
        TextExtractionService.setCustomExtractorForTesting((src, item, writer, deadlineNanos) -> {
            writer.append("partial text before timeout");
            Thread.sleep(2000L);
        });

        HttpResponse<String> resp = fixture.get("/v2/sources/caseA/docs/3/text?offset=0&length=100", null);
        assertEquals(504, resp.statusCode());
        JsonNode err = WebApiV2TestFixture.MAPPER.readTree(resp.body());
        assertEquals(504, err.get("status").asInt());

        // Now restore real extractor and verify nothing partial was cached
        TextExtractionService.setCustomExtractorForTesting(null);
        TextExtractionService.setTimeoutMillisOverrideForTesting(-1L);
        HttpResponse<String> ok = fixture.get("/v2/sources/caseA/docs/3/text?offset=0&length=100", null);
        assertEquals(200, ok.statusCode());
        assertTrue(WebApiV2TestFixture.MAPPER.readTree(ok.body()).get("text").asText().contains("Documento curto"));
        assertFalse(WebApiV2TestFixture.MAPPER.readTree(ok.body()).get("text").asText().contains("partial text"));
    }

    @Test
    public void testPreviewFromViewDirH2RepoSecurityHeadersAndSymlinkBlock() throws Exception {
        // 1. Preview from iped/view (HTML)
        HttpResponse<byte[]> viewResp = fixture.getBytes("/v2/sources/caseA/docs/2/preview", null);
        assertEquals(200, viewResp.statusCode());
        assertTrue(viewResp.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        String csp = viewResp.headers().firstValue("Content-Security-Policy").orElse("");
        assertTrue("Expected sandbox allow-scripts in CSP: " + csp, csp.contains("sandbox allow-scripts"));
        assertFalse("Must NOT contain allow-same-origin in CSP: " + csp, csp.contains("allow-same-origin"));
        assertTrue("Expected chat.js sha256 hash in CSP: " + csp, csp.contains("'sha256-"));
        assertEquals("nosniff", viewResp.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertTrue(new String(viewResp.body(), StandardCharsets.UTF_8).contains("Preview Chat HTML"));

        // 2. Preview from H2 PreviewRepository (PDF)
        HttpResponse<byte[]> h2Resp = fixture.getBytes("/v2/sources/caseA/docs/3/preview", null);
        assertEquals(200, h2Resp.statusCode());
        assertEquals("application/pdf", h2Resp.headers().firstValue("Content-Type").orElse(""));
        assertEquals("nosniff", h2Resp.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertTrue(new String(h2Resp.body(), StandardCharsets.UTF_8).startsWith("%PDF-1.4"));

        // 3. Symlink escaping iped/view root -> blocked (404, never leaks outside file)
        HttpResponse<byte[]> symlinkResp = fixture.getBytes("/v2/sources/caseA/docs/5/preview", null);
        assertEquals(404, symlinkResp.statusCode());
        assertFalse(new String(symlinkResp.body(), StandardCharsets.UTF_8).contains("TOP SECRET"));

        // 4. Document without preview -> 404
        HttpResponse<byte[]> noPrev = fixture.getBytes("/v2/sources/caseA/docs/6/preview", null);
        assertEquals(404, noPrev.statusCode());
    }
}
