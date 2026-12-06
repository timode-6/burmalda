package dev.burmalda.calendar;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GoogleCalendarAuthTest {
    @TempDir Path directory;
    @Test
    void setupChecksStateUsesPkceAndKeepsTokensOutOfConsole() throws Exception {
        var client = directory.resolve("client.json"); var token = directory.resolve("token.json");
        Files.writeString(client, "{\"installed\":{\"client_id\":\"fixture-client\",\"client_secret\":\"fixture-secret\"}}");
        var authorization = new AtomicReference<Map<String, String>>();
        var exchangeFields = new AtomicReference<Map<String, String>>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            try (exchange) {
                exchangeFields.set(fields(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                byte[] body = "{\"refresh_token\":\"fixture-refresh-token\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body);
            }
        });
        server.start();
        var console = new StringWriter();
        try (var browser = HttpClient.newHttpClient(); var output = new PrintWriter(console, true) {
            @Override public void println(String line) {
                super.println(line);
                if (!line.contains("/authorize?")) return;
                try {
                    var values = fields(URI.create(line.substring(line.indexOf('\n') + 1)).getRawQuery());
                    authorization.set(values);
                    String callback = values.get("redirect_uri") + "?code=fixture-code&state=";
                    assertEquals(400, browser.send(HttpRequest.newBuilder(URI.create(callback + "wrong-state")).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                    assertEquals(200, browser.send(HttpRequest.newBuilder(URI.create(callback + values.get("state"))).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                } catch (Exception failure) { throw new AssertionError(failure); }
            }
        }) {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            GoogleCalendarAuth.authorize(Map.of("PERSONAL_CALENDAR_CREDENTIALS_FILE", client.toString(),
                    "PERSONAL_CALENDAR_TOKEN_FILE", token.toString()), output, base.resolve("/authorize"), base.resolve("/token"));
            var request = exchangeFields.get();
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(request.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
            assertEquals(challenge, authorization.get().get("code_challenge"));
            assertEquals("fixture-code", request.get("code"));
            assertEquals("fixture-secret", request.get("client_secret"));
            assertEquals("fixture-refresh-token", JsonParser.parseString(Files.readString(token)).getAsJsonObject().get("refresh_token").getAsString());
            assertFalse(console.toString().contains("fixture-secret"));
            assertFalse(console.toString().contains("fixture-refresh-token"));
        } finally { server.stop(0); }
    }
    private static Map<String, String> fields(String query) {
        var values = new HashMap<String, String>();
        for (String item : query.split("&")) {
            var pair = item.split("=", 2);
            values.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return values;
    }
}
