package dev.burmalda.engine;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.burmalda.contract.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EngineTest {
    @Test
    void loopScenarios() throws Exception {
        LoopExample.main(new String[0]);
    }

    @Test
    void sendsNativeToolsAndCorrelatedResults() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new CopyOnWriteArrayList<String>();
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String json = requests.size() == 1 ? """
                    {"choices":[{"finish_reason":"tool_calls","message":{"content":null,"tool_calls":[
                    {"id":"abc","type":"function","function":{"name":"list_files","arguments":"{}"}}]}}]}
                    """ : """
                    {"choices":[{"finish_reason":"stop","message":{"content":"found"}}],
                     "usage":{"prompt_tokens":15,"completion_tokens":1}}
                    """;
                var bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var gateway = new LiteLlmGateway("http://127.0.0.1:" + server.getAddress().getPort(), null, "main");
            var loop = new AgentLoop(gateway, (session, call) -> call.result(true, "marker.txt"), 1);
            var history = loop.run(UUID.randomUUID(), "", List.of(new Message.User("list")),
                    List.of(new ModelGateway.ToolDefinition("list_files", "List files", "{\"type\":\"object\"}")));
            assertEquals(new Message.Assistant("found", List.of()), history.getLast());
            var first = JsonParser.parseString(requests.getFirst()).getAsJsonObject();
            assertEquals(ContextWindow.fromEnvironment().outputReserve(), first.get("max_tokens").getAsInt());
            var fn = first.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonObject("function");
            assertEquals("list_files", fn.get("name").getAsString());
            var followup = JsonParser.parseString(requests.getLast()).getAsJsonObject().getAsJsonArray("messages");
            var result = followup.get(2).getAsJsonObject();
            assertEquals("tool", result.get("role").getAsString());
            assertEquals("abc", result.get("tool_call_id").getAsString());
            assertEquals("marker.txt", result.get("content").getAsString());
        } finally {
            server.stop(0);
        }
    }
}
