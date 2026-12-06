package dev.burmalda.engine;

import com.google.gson.*;
import dev.burmalda.config.ApplicationEnvironment;
import dev.burmalda.contract.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

public final class LiteLlmGateway implements ModelGateway {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI endpoint;
    private final String key;
    private final String model;

    private final Duration requestTimeout;

    public LiteLlmGateway(String proxyBase, String key, String model) {
        this(proxyBase, key, model, Duration.ofSeconds(60));
    }

    private LiteLlmGateway(String proxyBase, String key, String model, Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
        this.endpoint = URI.create(proxyBase.replaceFirst("/+$", "") + "/chat/completions");
        this.key = key;
        this.model = Objects.requireNonNull(model);
    }

    public static LiteLlmGateway fromEnvironment() {
        var env = ApplicationEnvironment.load();
        int seconds = Integer.parseInt(env.getOrDefault("BURMALDA_GATEWAY_TIMEOUT_SECONDS", "60"));
        if (seconds < 1) throw new IllegalArgumentException("Gateway timeout must be positive");
        return new LiteLlmGateway(env.getOrDefault("BURMALDA_GATEWAY_URL", "http://127.0.0.1:4000"),
                env.get("BURMALDA_GATEWAY_KEY"), env.getOrDefault("BURMALDA_MAIN_MODEL", "main"), Duration.ofSeconds(seconds));
    }

    @Override
    public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools)
            throws IOException, InterruptedException {
        return complete(instructions, history, tools, ContextWindow.fromEnvironment().outputReserve());
    }

    @Override
    public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools, int maxOutputTokens)
            throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("max_tokens", maxOutputTokens);
        body.addProperty("model", model);
        var messages = new JsonArray();
        if (!instructions.isBlank()) messages.add(message("system", instructions));
        history.forEach(item -> messages.add(encode(item)));
        body.add("messages", messages);
        var definitions = new JsonArray();
        for (var tool : tools) {
            var fn = new JsonObject();
            fn.addProperty("name", tool.name());
            fn.addProperty("description", tool.description());
            fn.add("parameters", JsonParser.parseString(tool.parametersSchemaJson()).getAsJsonObject());
            definitions.add(function(fn));
        }
        if (!definitions.isEmpty()) body.add("tools", definitions);
        var request = HttpRequest.newBuilder(endpoint).timeout(requestTimeout)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (key != null && !key.isBlank()) request.header("Authorization", "Bearer " + key);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) throw new IOException("Gateway HTTP " + response.statusCode());
        try {
            var root = JsonParser.parseString(response.body()).getAsJsonObject();
            var choice = root.getAsJsonArray("choices").get(0).getAsJsonObject();
            var reason = choice.get("finish_reason").getAsString();
            if (!Set.of("stop", "tool_calls").contains(reason)) throw new IOException("Incomplete gateway reply");
            var answer = choice.getAsJsonObject("message");
            var calls = new ArrayList<ToolCall>();
            if (answer.has("tool_calls") && !answer.get("tool_calls").isJsonNull()) {
                for (var node : answer.getAsJsonArray("tool_calls")) {
                    var item = node.getAsJsonObject();
                    var fn = item.getAsJsonObject("function");
                    calls.add(new ToolCall(item.get("id").getAsString(), fn.get("name").getAsString(),
                            fn.get("arguments").getAsString()));
                }
            }
            var content = answer.get("content");
            var usage = root.getAsJsonObject("usage");
            return new Reply(new Message.Assistant(content == null || content.isJsonNull() ? null : content.getAsString(), calls),
                    usage == null ? 0 : usage.get("prompt_tokens").getAsInt(),
                    usage == null ? 0 : usage.get("completion_tokens").getAsInt());
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid gateway response", invalid);
        }
    }

    private static JsonObject message(String role, String text) {
        var object = new JsonObject();
        object.addProperty("role", role);
        object.addProperty("content", text);
        return object;
    }

    private static JsonObject function(JsonObject fn) {
        var object = new JsonObject();
        object.addProperty("type", "function");
        object.add("function", fn);
        return object;
    }

    private static JsonObject encode(Message item) {
        return switch (item) {
            case Message.User user -> message("user", user.text());
            case Message.ToolResult result -> {
                var object = message("tool", result.success() ? result.content() : "Tool error: " + result.content());
                object.addProperty("tool_call_id", result.callId());
                yield object;
            }
            case Message.Assistant assistant -> {
                var object = message("assistant", assistant.text());
                var calls = new JsonArray();
                for (var call : assistant.calls()) {
                    var fn = new JsonObject();
                    fn.addProperty("name", call.name());
                    fn.addProperty("arguments", call.argumentsJson());
                    var wrapped = function(fn);
                    wrapped.addProperty("id", call.id());
                    calls.add(wrapped);
                }
                if (!calls.isEmpty()) object.add("tool_calls", calls);
                yield object;
            }
        };
    }
}
