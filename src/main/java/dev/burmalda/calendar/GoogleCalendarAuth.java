package dev.burmalda.calendar;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Explicit owner setup mode, before the agent starts. Authorization codes/tokens never enter conversation history. */
public final class GoogleCalendarAuth {
    private GoogleCalendarAuth() {}
    public static void authorize(Map<String, String> env, PrintWriter output) throws IOException, InterruptedException {
        authorize(env, output, URI.create("https://accounts.google.com/o/oauth2/v2/auth"), URI.create("https://oauth2.googleapis.com/token"));
    }
    static void authorize(Map<String, String> env, PrintWriter output, URI authorizationEndpoint, URI tokenEndpoint)
            throws IOException, InterruptedException {
        var path = Path.of(env.getOrDefault("PERSONAL_CALENDAR_CREDENTIALS_FILE", ""));
        if (!Files.isRegularFile(path)) throw new CalendarException("Укажите PERSONAL_CALENDAR_CREDENTIALS_FILE: JSON OAuth-клиента типа Desktop app.");
        final JsonObject client;
        try { client = JsonParser.parseString(Files.readString(path)).getAsJsonObject().getAsJsonObject("installed"); }
        catch (RuntimeException invalid) { throw new CalendarException("Некорректный JSON OAuth-клиента."); }
        if (client == null) throw new CalendarException("Нужен OAuth-клиент типа Desktop app.");
        String verifier = nonce(); String state = nonce();
        String challenge;
        try { challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable", impossible); }
        var code = new CompletableFuture<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/callback", exchange -> {
            try (exchange) {
                var values = new HashMap<String, String>();
                String query = exchange.getRequestURI().getRawQuery();
                if (query != null) for (String item : query.split("&")) {
                    var parts = item.split("=", 2);
                    if (parts.length == 2) values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                }
                boolean valid = state.equals(values.get("state")) && values.containsKey("code");
                byte[] reply = (valid ? "Authorization received. Return to burmalda." : "Invalid authorization callback.").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(valid ? 200 : 400, reply.length); exchange.getResponseBody().write(reply);
                if (valid) code.complete(values.get("code"));
                else if (state.equals(values.get("state")) && values.containsKey("error")) code.completeExceptionally(new IOException("Authorization declined"));
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            String redirect = "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
            String clientId = client.get("client_id").getAsString();
            var parameters = Map.of("client_id", clientId, "redirect_uri", redirect, "response_type", "code",
                    "scope", "https://www.googleapis.com/auth/calendar.events.owned", "access_type", "offline",
                    "prompt", "consent", "state", state, "code_challenge", challenge, "code_challenge_method", "S256");
            output.println("Откройте ссылку и разрешите доступ к своему календарю:\n" + authorizationEndpoint + "?" + form(parameters));
            final String received;
            try { received = code.get(3, TimeUnit.MINUTES); }
            catch (ExecutionException | TimeoutException failure) { throw new CalendarException("Авторизация отменена или истекло время ожидания."); }
            var request = HttpRequest.newBuilder(tokenEndpoint)
                    .timeout(java.time.Duration.ofSeconds(20)).header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("client_id", clientId,
                            "client_secret", client.get("client_secret").getAsString(), "code", received,
                            "code_verifier", verifier, "redirect_uri", redirect, "grant_type", "authorization_code")))).build();
            var response = CalendarHttp.send(http, request);
            if (response.statusCode() != 200) throw new CalendarException("Google не выдал разрешение. Повторите настройку.");
            var tokens = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!tokens.has("refresh_token")) throw new CalendarException("Google не выдал refresh token. Повторите настройку с согласием.");
            var saved = new JsonObject(); saved.addProperty("type", "authorized_user"); saved.addProperty("client_id", clientId);
            saved.addProperty("client_secret", client.get("client_secret").getAsString()); saved.add("refresh_token", tokens.get("refresh_token"));
            var target = Path.of(env.getOrDefault("PERSONAL_CALENDAR_TOKEN_FILE", "./secrets/google-calendar-token.json")).toAbsolutePath();
            Files.createDirectories(target.getParent());
            var temporary = Files.createTempFile(target.getParent(), "calendar-auth-", ".tmp");
            try {
                Files.writeString(temporary, saved.toString(), StandardCharsets.UTF_8);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(temporary); }
            output.println("Google Calendar подключён. Можно запускать обычный чат.");
        } catch (RuntimeException invalid) { throw new CalendarException("Не удалось обработать ответ авторизации Google."); }
        finally { server.stop(0); }
    }
    private static String nonce() {
        byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static String form(Map<String, String> values) {
        var encoded = new StringJoiner("&");
        values.forEach((key, value) -> encoded.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return encoded.toString();
    }
}
