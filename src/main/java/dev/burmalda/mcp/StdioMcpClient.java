package dev.burmalda.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** One stdio exchange per process. A deadline covers writes, discovery and the tool call. */
final class StdioMcpClient {
    private static final String VERSION = "2025-11-25";
    private final BufferedReader input;
    private final BufferedWriter output;
    private int sequence;

    private StdioMcpClient(Process server) {
        input = server.inputReader(StandardCharsets.UTF_8);
        output = server.outputWriter(StandardCharsets.UTF_8);
    }

    static JsonObject call(ProcessBuilder command, Duration timeout, String tool, JsonObject args)
            throws IOException, InterruptedException {
        Process server = command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var job = new FutureTask<>(() -> new StdioMcpClient(server).exchange(tool, args));
        Thread.ofVirtual().start(job);
        try {
            var result = job.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            server.getOutputStream().close();
            return result;
        } catch (TimeoutException expired) {
            throw new IOException("MCP deadline exceeded");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("Malformed MCP response");
        } finally {
            job.cancel(true);
            if (server.isAlive() && !server.waitFor(250, TimeUnit.MILLISECONDS)) server.destroyForcibly();
        }
    }

    private JsonObject exchange(String tool, JsonObject arguments) throws IOException {
        var init = new JsonObject();
        init.addProperty("protocolVersion", VERSION);
        init.add("capabilities", new JsonObject());
        var info = new JsonObject();
        info.addProperty("name", "burmalda");
        info.addProperty("version", "1");
        init.add("clientInfo", info);
        var hello = request("initialize", init);
        if (!Set.of(VERSION, "2025-06-18", "2025-03-26", "2024-11-05").contains(hello.get("protocolVersion").getAsString())
                || !hello.getAsJsonObject("capabilities").has("tools")) throw new IOException("Unsupported MCP capabilities");
        send(envelope("notifications/initialized", new JsonObject()));
        var page = new JsonObject();
        for (int i = 0; i < 32; i++) {
            var catalog = request("tools/list", page);
            for (var entry : catalog.getAsJsonArray("tools")) {
                if (tool.equals(entry.getAsJsonObject().get("name").getAsString())) {
                    var params = new JsonObject();
                    params.addProperty("name", tool);
                    params.add("arguments", arguments);
                    var result = request("tools/call", params);
                    if (result.has("isError") && result.get("isError").getAsBoolean()) throw new IOException("MCP tool reported failure");
                    return result;
                }
            }
            if (!catalog.has("nextCursor") || catalog.get("nextCursor").isJsonNull()) break;
            page.add("cursor", catalog.get("nextCursor"));
        }
        throw new IOException("Required MCP tool unavailable");
    }

    private JsonObject request(String method, JsonObject params) throws IOException {
        var message = envelope(method, params);
        message.addProperty("id", ++sequence);
        send(message);
        while (true) {
            var response = read();
            if (!"2.0".equals(response.get("jsonrpc").getAsString())) throw new IOException("Invalid JSON-RPC version");
            if (response.has("method") && !response.has("id")) continue; // Server notification
            if (response.has("method") || !response.has("id") || !Integer.toString(sequence).equals(response.get("id").toString()))
                throw new IOException("Unexpected MCP response ID");
            if (response.has("error")) throw new IOException("MCP request failed: " + method);
            return response.getAsJsonObject("result");
        }
    }

    private JsonObject read() throws IOException {
        var line = new StringBuilder();
        for (int ch; (ch = input.read()) != -1;) {
            if (ch == '\n') return JsonParser.parseString(line.toString()).getAsJsonObject();
            if (line.length() >= 1024 * 1024) throw new IOException("MCP message exceeds limit");
            line.append((char) ch);
        }
        throw new IOException("MCP server closed stdout");
    }

    private static JsonObject envelope(String method, JsonObject params) {
        var message = new JsonObject();
        message.addProperty("jsonrpc", "2.0");
        message.addProperty("method", method);
        message.add("params", params);
        return message;
    }

    private void send(JsonObject message) throws IOException {
        output.write(message.toString());
        output.write('\n');
        output.flush();
    }
}
