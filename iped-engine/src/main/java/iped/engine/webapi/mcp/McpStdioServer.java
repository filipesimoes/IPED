package iped.engine.webapi.mcp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import iped.engine.webapi.mcp.McpDispatcher.DispatchOutcome;

/**
 * Line-delimited JSON-RPC 2.0 STDIO transport for {@code --mcp-stdio}.
 * Reads UTF-8 JSON-RPC lines from {@code in} and writes compact single-line JSON responses to {@code out},
 * emitting nothing for notifications without {@code id} and returning cleanly on {@code EOF}.
 */
public final class McpStdioServer {

    private final McpDispatcher dispatcher;

    public McpStdioServer(McpDispatcher dispatcher) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher must not be null");
    }

    public void run(InputStream in, OutputStream out) throws IOException {
        Objects.requireNonNull(in, "in must not be null");
        Objects.requireNonNull(out, "out must not be null");

        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));

        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            DispatchOutcome outcome = dispatcher.dispatch(line);
            if (outcome.responseJson() != null) {
                writer.write(outcome.responseJson());
                writer.write('\n');
                writer.flush();
            }
        }
    }
}
