package dev.burmalda.session;

import com.sun.net.httpserver.HttpServer;
import dev.burmalda.contract.ToolCall;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryToolsTest {
    @Test
    void embedsThroughAuthenticatedProxy() throws Exception {
        var request = new AtomicReference<String>();
        var auth = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embeddings", exchange -> {
            try (exchange) {
                auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] response = "{\"data\":[{\"embedding\":[1,0.5]}]}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var gateway = EmbeddingGateway.fromEnvironment(Map.of(
                    "BURMALDA_GATEWAY_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "BURMALDA_GATEWAY_KEY", "fixture-key"));
            assertEquals("[1.0,0.5]", gateway.vector("blue"));
            assertEquals("Bearer fixture-key", auth.get());
            assertEquals("{\"model\":\"embed\",\"input\":\"blue\"}", request.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMalformedInputsBeforeStorageAndPreservesExistingTools() throws Exception {
        var tools = new MemoryTools(null, null, (session, call) -> call.result(true, "delegated"));
        var session = UUID.randomUUID();
        var invalid = tools.execute(session, new ToolCall("bad", "remember", "{\"fact\":42}"));
        assertFalse(invalid.success());
        assertEquals("bad", invalid.callId());
        assertEquals("delegated", tools.execute(session, new ToolCall("ok", "list_files", "{}")).content());
        assertEquals("recall", tools.definitions(true).getFirst().name());
        assertEquals(1, tools.definitions(true).size());
    }
}
