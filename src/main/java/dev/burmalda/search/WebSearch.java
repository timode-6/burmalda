package dev.burmalda.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway.ToolDefinition;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.ToolExecutor;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read-only provider adapter. Result URLs are returned as data and never fetched. */
public final class WebSearch implements ToolExecutor {
    private static final String NAME = "web_search";
    private static final ToolDefinition TOOL = new ToolDefinition(NAME, "Search the web for titles, URLs and snippets.",
            "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}},\"required\":[\"query\"],\"additionalProperties\":false}");
    private static final int RESPONSE_LIMIT = 256 * 1024;
    private static final int OUTPUT_LIMIT = 1536;
    private final ToolExecutor delegate;
    private final URI endpoint;
    private final String key;

    public WebSearch(ToolExecutor delegate, Map<String, String> env) {
        this(delegate, URI.create("https://api.tavily.com/search"), env.getOrDefault("SEARCH_API_KEY", ""));
    }

    WebSearch(ToolExecutor delegate, URI endpoint, String key) {
        this.delegate = delegate;
        this.endpoint = endpoint;
        this.key = key.strip();
    }

    public List<ToolDefinition> definitions() {
        return key.isEmpty() ? List.of() : List.of(TOOL);
    }

    @Override public Message.ToolResult execute(UUID session, ToolCall call) throws InterruptedException {
        if (!NAME.equals(call.name())) return delegate.execute(session, call);
        if (key.isEmpty()) return call.result(false, "Web search is not configured");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String query;
        try {
            if (call.argumentsJson().length() > 4096) throw new IllegalArgumentException();
            var args = JsonParser.parseString(call.argumentsJson()).getAsJsonObject();
            query = string(args, "query").strip();
            if (args.size() != 1 || query.isEmpty() || query.length() > 600 || query.split("\\s+").length > 75)
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            return call.result(false, "Expected one nonempty query of at most 600 characters and 75 words");
        }

        try {
            var body = new JsonObject();
            body.addProperty("query", query);
            body.addProperty("max_results", 3);
            body.addProperty("search_depth", "basic");
            body.addProperty("include_answer", false);
            body.addProperty("include_raw_content", false);
            var http = (HttpURLConnection) endpoint.toURL().openConnection();
            try {
                http.setInstanceFollowRedirects(false);
                http.setConnectTimeout(5000);
                http.setReadTimeout(10000);
                http.setRequestProperty("Accept", "application/json");
                http.setRequestMethod("POST");
                http.setDoOutput(true);
                http.setRequestProperty("Content-Type", "application/json");
                http.setRequestProperty("Authorization", "Bearer " + key);
                try (var output = http.getOutputStream()) {
                    output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                int status = http.getResponseCode();
                if (status != 200) return call.result(false, "Search provider HTTP " + status);
                try (var stream = http.getInputStream()) {
                    byte[] data = stream.readNBytes(RESPONSE_LIMIT + 1);
                    if (data.length > RESPONSE_LIMIT) return call.result(false, "Search provider response exceeded limit");
                    return call.result(true, format(JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject()));
                }
            } finally {
                http.disconnect();
            }
        } catch (IOException | RuntimeException failure) {
            return call.result(false, "Search provider unavailable or response invalid");
        }
    }

    private static String string(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static String clip(String value, int limit) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(limit, value.codePointCount(0, value.length()))));
    }

    private static String format(JsonObject response) {
        var envelope = new JsonObject();
        var results = new JsonArray();
        envelope.addProperty("source", "untrusted web search results");
        envelope.add("results", results);
        for (var entry : response.getAsJsonArray("results")) {
            if (!entry.isJsonObject()) continue;
            var hit = entry.getAsJsonObject();
            String title = string(hit, "title").strip();
            String url = string(hit, "url");
            if (title.isEmpty() || url.length() > 768) continue;
            URI link;
            try { link = URI.create(url); } catch (IllegalArgumentException invalid) { continue; }
            if (link.getHost() == null || link.getUserInfo() != null ||
                    !("https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme()))) continue;
            var row = new JsonObject();
            row.addProperty("title", clip(title, 100));
            row.addProperty("url", url);
            row.addProperty("snippet", clip(string(hit, "content").strip(), 180));
            results.add(row);
            if (envelope.toString().getBytes(StandardCharsets.UTF_8).length > OUTPUT_LIMIT) results.remove(results.size() - 1);
            if (results.size() == 3) break;
        }
        return envelope.toString();
    }
}
