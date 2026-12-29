package iped.engine.webapi.mcp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import iped.engine.webapi.Main;
import iped.engine.webapi.filter.ApiSecurityConfig;
import iped.engine.webapi.v2.WebApiV2TestFixture;
import iped.engine.webapi.v2.service.TextExtractionService;

public class McpStdioIntegrationTest {

    private static final ObjectMapper MAPPER = WebApiV2TestFixture.MAPPER;

    @ClassRule
    public static TemporaryFolder tempFolder = new TemporaryFolder();

    private static WebApiV2TestFixture fixture;

    @BeforeClass
    public static void setUpClass() throws Exception {
        fixture = WebApiV2TestFixture.createPhase2(tempFolder.newFolder("mcp-stdio-suite"));
        Main.setSecurityConfig(new ApiSecurityConfig(null, false, Collections.emptySet(), 1000));
    }

    @AfterClass
    public static void tearDownClass() {
        TextExtractionService.resetForTesting();
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    public void testSequentialMessagesNotificationsAndCleanEof() throws Exception {
        String inputScript = String.join("\n",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                "",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}",
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}",
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":99}}",
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"iped_search\",\"arguments\":{\"query\":\"ext:txt\",\"limit\":10}}}",
                "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"resources/read\",\"params\":{\"uri\":\"iped://case/stats\"}}")
                + "\n";

        ByteArrayInputStream in = new ByteArrayInputStream(inputScript.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        McpStdioServer server = new McpStdioServer(McpDispatcher.createDefault());
        server.run(in, out);

        String rawOut = out.toString(StandardCharsets.UTF_8);
        String[] lines = rawOut.split("\n");
        // 5 requests with id -> exactly 5 JSON lines; 2 notifications + 1 blank line produce zero output
        assertEquals("Expected exactly 5 response lines, got:\n" + rawOut, 5, lines.length);

        JsonNode r1 = MAPPER.readTree(lines[0]);
        assertEquals(1, r1.get("id").asInt());
        assertEquals("2025-06-18", r1.get("result").get("protocolVersion").asText());

        JsonNode r2 = MAPPER.readTree(lines[1]);
        assertEquals(2, r2.get("id").asInt());
        assertTrue(r2.get("result").isObject());

        JsonNode r3 = MAPPER.readTree(lines[2]);
        assertEquals(3, r3.get("id").asInt());
        assertEquals(15, r3.get("result").get("tools").size());

        JsonNode r4 = MAPPER.readTree(lines[3]);
        assertEquals(4, r4.get("id").asInt());
        assertFalse(r4.get("result").get("isError").asBoolean());
        JsonNode searchPayload = MAPPER.readTree(r4.get("result").get("content").get(0).get("text").asText());
        assertEquals(3L, searchPayload.get("total").asLong());

        JsonNode r5 = MAPPER.readTree(lines[4]);
        assertEquals(5, r5.get("id").asInt());
        JsonNode statsPayload = MAPPER.readTree(r5.get("result").get("contents").get(0).get("text").asText());
        assertEquals(2, statsPayload.get("totalSources").asInt());
    }

    @Test
    public void testStdoutRedirectIsolationProtectsMcpJsonRpcStream() throws Exception {
        PrintStream savedOut = System.out;
        PrintStream savedErr = System.err;

        ByteArrayOutputStream mcpOutBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream mcpOut = new PrintStream(mcpOutBytes, true, StandardCharsets.UTF_8);
        PrintStream errStream = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        try {
            // Mirror Main.main --mcp-stdio stdout isolation: capture mcpOut and redirect System.out -> System.err
            System.setErr(errStream);
            System.setOut(System.err);

            System.out.println("NOISY_STARTUP_LOG_BEFORE_MCP");

            String inputScript = String.join("\n",
                    "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":{\"name\":\"iped_get_case_stats\",\"arguments\":{}}}",
                    "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\",\"params\":{\"name\":\"iped_read_document_text\",\"arguments\":{\"sourceID\":\"caseA\",\"id\":3,\"offset\":0,\"length\":100}}}")
                    + "\n";

            McpStdioServer server = new McpStdioServer(McpDispatcher.createDefault());
            server.run(new ByteArrayInputStream(inputScript.getBytes(StandardCharsets.UTF_8)), mcpOut);

            System.out.println("NOISY_SHUTDOWN_LOG_AFTER_MCP");
        } finally {
            System.setOut(savedOut);
            System.setErr(savedErr);
        }

        String mcpRaw = mcpOutBytes.toString(StandardCharsets.UTF_8);
        String errRaw = errBytes.toString(StandardCharsets.UTF_8);

        assertTrue(errRaw.contains("NOISY_STARTUP_LOG_BEFORE_MCP"));
        assertTrue(errRaw.contains("NOISY_SHUTDOWN_LOG_AFTER_MCP"));
        assertFalse("System.out output leaked into MCP channel!", mcpRaw.contains("NOISY_"));

        String[] lines = mcpRaw.split("\n");
        assertEquals(2, lines.length);
        assertEquals(10, MAPPER.readTree(lines[0]).get("id").asInt());
        JsonNode r11 = MAPPER.readTree(lines[1]);
        assertEquals(11, r11.get("id").asInt());
        JsonNode textPayload = MAPPER.readTree(r11.get("result").get("content").get(0).get("text").asText());
        assertTrue(textPayload.get("text").asText().contains("Documento curto"));
    }
}
