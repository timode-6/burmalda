package dev.burmalda.session;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.burmalda.contract.ToolCall;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BURMALDA_DB_TESTS", matches = "true")
class PostgresMemoryTest {
    @Test
    void ranksAcrossSessionsAndForgetsById() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embeddings", exchange -> {
            try (exchange) {
                var input = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject().get("input").getAsString();
                String vector = input.equals("green tea") ? "[0,1]" : "[1,0]";
                byte[] reply = ("{\"data\":[{\"embedding\":" + vector + "}]}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try (var db = new PostgresTestDatabase()) {
            var gateway = EmbeddingGateway.fromEnvironment(Map.of("BURMALDA_GATEWAY_KEY", "fixture",
                    "BURMALDA_GATEWAY_URL", "http://127.0.0.1:" + server.getAddress().getPort()));
            var first = new MemoryTools(db.sessions, gateway, (s,c) -> { throw new AssertionError(); });
            var tea = first.execute(db.session, new ToolCall("tea", "remember", "{\"fact\":\"green tea\"}"));
            assertTrue(tea.success(), tea.content());
            var call = new ToolCall("city", "remember", "{\"fact\":\"Florence\"}");
            var city = first.execute(db.session, call);
            assertTrue(city.success(), city.content());
            assertEquals(city.content(), first.execute(db.session, call).content());
            var later = new MemoryTools(db.sessions, gateway, (s,c) -> { throw new AssertionError(); });
            var otherSession = UUID.randomUUID();
            var query = new ToolCall("find", "recall", "{\"query\":\"favourite city\"}");
            var found = later.execute(otherSession, query);
            assertTrue(found.success(), found.content());
            var rows = JsonParser.parseString(found.content()).getAsJsonArray();
            assertEquals(2, rows.size());
            assertEquals("Florence", rows.get(0).getAsJsonObject().get("fact").getAsString());
            var deleted = later.execute(otherSession, new ToolCall("delete", "forget", "{\"id\":\"" + city.content() + "\"}"));
            assertEquals("Forgotten", deleted.content());
            var remaining = JsonParser.parseString(later.execute(otherSession, query).content()).getAsJsonArray();
            assertEquals(1, remaining.size());
            assertEquals("green tea", remaining.get(0).getAsJsonObject().get("fact").getAsString());
        } finally {
            server.stop(0);
        }
    }
}
