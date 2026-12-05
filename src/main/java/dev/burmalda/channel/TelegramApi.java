package dev.burmalda.channel;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Serial;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Bot API transport. Never include request URLs or response bodies in errors: they can contain secrets. */
final class TelegramApi implements AutoCloseable {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI endpoint;

    TelegramApi(String token) {
        this(URI.create("https://api.telegram.org/bot" + token + "/"));
    }

    /** Endpoint injection is limited to package-local HTTP tests. */
    TelegramApi(URI endpoint) {
        this.endpoint = endpoint;
    }

    JsonElement call(String method, JsonObject parameters) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint.resolve(method)).timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(parameters.toString())).build();
        final HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException ignored) {
            throw new IOException("Telegram connection failed");
        }
        try {
            var body = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() / 100 != 2 || !body.get("ok").getAsBoolean()) {
                int code = body.has("error_code") ? body.get("error_code").getAsInt() : response.statusCode();
                var limits = body.getAsJsonObject("parameters");
                int delay = limits != null && limits.has("retry_after") ? limits.get("retry_after").getAsInt() : 3;
                throw new Failure(code, Math.max(1, delay));
            }
            if (!body.has("result")) throw new IllegalStateException("Missing result");
            return body.get("result");
        } catch (RuntimeException ignored) {
            // Proxies may return non-JSON error pages. Only the status code is safe to expose.
            if (response.statusCode() / 100 != 2) throw new Failure(response.statusCode(), 3);
            throw new IOException("Invalid Telegram response");
        }
    }

    @Override public void close() {
        client.shutdownNow();
    }

    static final class Failure extends IOException {
        @Serial
        private static final long serialVersionUID = 1L;
        private final int code;
        private final int retrySeconds;

        Failure(int code, int retrySeconds) {
            super("Telegram API error " + code);
            this.code = code;
            this.retrySeconds = retrySeconds;
        }

        boolean retryable() { return code == 429 || code >= 500; }
        int retrySeconds() { return retrySeconds; }
    }
}
