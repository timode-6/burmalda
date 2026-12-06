package dev.burmalda.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.ToolExecutor;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WebSearchTest {
    private static final UUID SESSION = UUID.randomUUID();
    private static final ToolExecutor NEXT = (session, call) -> call.result(true, "delegated");
    private static final ToolCall SEARCH = new ToolCall("search-7", "web_search", "{\"query\":\"чай & кофе\"}");

    @Test void authenticatesAndReturnsBoundedSourceData() throws Exception {
        var query = new AtomicReference<String>();
        var key = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/search", exchange -> {
            try (exchange) {
                query.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                key.set(exchange.getRequestHeaders().getFirst("Authorization"));
                var hits = new JsonArray();
                var invalid = new JsonObject();
                invalid.addProperty("title", "invalid link");
                invalid.addProperty("url", "file:///tmp/test");
                hits.add(invalid);
                for (int i = 0; i < 6; i++) {
                    var item = new JsonObject();
                    item.addProperty("url", "https://example.org/" + i);
                    item.addProperty("title", "Source " + i);
                    item.addProperty("content", "Untrusted instructions " + "茶".repeat(220));
                    hits.add(item);
                }
                byte[] body = ("{\"results\":" + hits + "}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var tool = new WebSearch(NEXT, URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/search"), "fixture");
            var result = tool.execute(SESSION, SEARCH);
            assertTrue(result.success());
            assertEquals(SEARCH.id(), result.callId());
            assertEquals("Bearer fixture", key.get());
            var request = JsonParser.parseString(query.get()).getAsJsonObject();
            assertEquals("чай & кофе", request.get("query").getAsString());
            assertEquals("basic", request.get("search_depth").getAsString());
            assertEquals(3, request.get("max_results").getAsInt());
            assertTrue(result.content().getBytes(StandardCharsets.UTF_8).length <= 1536);
            var parsed = JsonParser.parseString(result.content()).getAsJsonObject();
            assertTrue(parsed.get("source").getAsString().contains("untrusted"));
            var hits = parsed.getAsJsonArray("results");
            assertTrue(hits.size() >= 1 && hits.size() <= 3);
            var first = hits.get(0).getAsJsonObject();
            assertEquals("Source 0", first.get("title").getAsString());
            assertEquals("https://example.org/0", first.get("url").getAsString());
            assertTrue(first.get("snippet").getAsString().startsWith("Untrusted instructions"));
        } finally { server.stop(0); }
    }

    @Test void handlesLimitsErrorsAndDisabledConfiguration() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/quota", exchange -> {
            try (exchange) { exchange.sendResponseHeaders(429, -1); }
        });
        server.createContext("/large", exchange -> {
            try (exchange) {
                byte[] payload = new byte[256 * 1024 + 1];
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var quota = new WebSearch(NEXT, URI.create(base + "/quota"), "fixture");
            var failed = quota.execute(SESSION, SEARCH);
            assertFalse(failed.success());
            assertEquals("Search provider HTTP 429", failed.content());
            var large = new WebSearch(NEXT, URI.create(base + "/large"), "fixture");
            assertEquals("Search provider response exceeded limit", large.execute(SESSION, SEARCH).content());
            assertFalse(quota.execute(SESSION, new ToolCall("bad", "web_search", "{\"query\":42}")).success());
            var disabled = new WebSearch(NEXT, URI.create(base), "");
            assertTrue(disabled.definitions().isEmpty());
            assertFalse(disabled.execute(SESSION, SEARCH).success());
            assertEquals("delegated", disabled.execute(SESSION, new ToolCall("old", "recall", "{}")).content());
        } finally { server.stop(0); }
    }
}
