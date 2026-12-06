package dev.burmalda.session;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.StringJoiner;

/** All embedding traffic uses the configured LiteLLM proxy and application virtual key. */
public record EmbeddingGateway(URI endpoint, String key, String model, HttpClient client) {
    public static EmbeddingGateway fromEnvironment(Map<String, String> env) {
        String base = env.getOrDefault("BURMALDA_GATEWAY_URL", "http://127.0.0.1:4000");
        return new EmbeddingGateway(URI.create(base.replaceFirst("/+$", "") + "/embeddings"),
                env.get("BURMALDA_GATEWAY_KEY"), env.getOrDefault("BURMALDA_EMBED_MODEL", "embed"),
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    @Override public String toString() { return "EmbeddingGateway[model=" + model + "]"; }

    String vector(String text) throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("model", model);
        body.addProperty("input", text);
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + key)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) throw new IOException("Embedding gateway HTTP " + response.statusCode());
        try {
            var values = JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("data")
                    .get(0).getAsJsonObject().getAsJsonArray("embedding");
            if (values.isEmpty() || values.size() > 16000) throw new IllegalArgumentException();
            var out = new StringJoiner(",", "[", "]");
            boolean nonzero = false;
            for (var value : values) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException();
                float number = value.getAsFloat();
                if (!Float.isFinite(number)) throw new IllegalArgumentException();
                nonzero |= number != 0;
                out.add(Float.toString(number));
            }
            if (!nonzero) throw new IllegalArgumentException();
            return out.toString();
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid embedding gateway response");
        }
    }
}
