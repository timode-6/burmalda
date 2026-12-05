package dev.burmalda.channel;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService;
import dev.burmalda.engine.AgentLoop;
import dev.burmalda.session.DefaultSessionService;
import dev.burmalda.session.SessionStore;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TelegramChannelTest {
    private static final long OWNER = 5_000_000_123L;

    @Test
    void configurationIsOptionalButNeverAllowsAnUnconfiguredOwner() {
        var service = new FakeService();
        var errors = new PrintWriter(new StringWriter());
        assertTrue(TelegramChannel.fromEnvironment(service, Map.of(), errors).isEmpty());
        for (String owner : List.of("", "@owner", "0", "-1", "9223372036854775808")) {
            assertThrows(IllegalArgumentException.class, () -> TelegramChannel.fromEnvironment(service,
                    Map.of("TELEGRAM_BOT_TOKEN", "123:test_token", "TELEGRAM_OWNER_ID", owner), errors));
        }
        var error = assertThrows(IllegalArgumentException.class, () -> TelegramChannel.fromEnvironment(service,
                Map.of("TELEGRAM_BOT_TOKEN", "private-invalid-token", "TELEGRAM_OWNER_ID", "123"), errors));
        assertFalse(error.toString().contains("private-invalid-token"));
        try (var channel = TelegramChannel.fromEnvironment(service,
                Map.of("TELEGRAM_BOT_TOKEN", "123:test_token", "TELEGRAM_OWNER_ID", Long.toString(OWNER)), errors).orElseThrow()) {
            assertNotNull(channel);
        }
    }

    @Test
    void authenticatesBeforeSubmittingAndAcknowledgesIgnoredUpdates() throws Exception {
        var service = new FakeService();
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.updates.add(update(1, OWNER + 1, OWNER + 1, "private", "foreign"));
            server.updates.add(update(2, OWNER, -100, "group", "group"));
            server.updates.add(update(3, OWNER + 1, OWNER, "private", "wrong sender"));
            server.updates.add(update(4, OWNER, OWNER, "private", "/start"));
            server.updates.add(update(5, OWNER, OWNER, "private", "/session"));
            server.updates.add(update(6, OWNER, OWNER, "private", null));
            server.updates.add(update(7, OWNER, OWNER, "private", "  Привет!  "));
            server.updates.add(update(8, OWNER, OWNER, "private", "   "));
            var otherUpdate = new JsonObject();
            otherUpdate.addProperty("update_id", 9);
            server.updates.add(otherUpdate);

            assertEquals(10, channel.pollOnce(0));
            assertEquals(List.of(new Message.User("  Привет!  ")), service.received);
            assertEquals(4, server.sent.size());
            assertTrue(server.sent.get(1).get("text").getAsString().contains(service.session.toString()));
            for (var sent : server.sent) {
                assertEquals(OWNER, sent.get("chat_id").getAsLong());
                assertTrue(sent.get("text").getAsString().startsWith("бурмалда\n"));
            }
            assertEquals("message", server.polls.getFirst().getAsJsonArray("allowed_updates").get(0).getAsString());
            // A repeated older update must not run a second model turn.
            server.updates = new JsonArray();
            server.updates.add(update(7, OWNER, OWNER, "private", "duplicate"));
            assertEquals(10, channel.pollOnce(10));
            assertEquals(10, server.polls.getLast().get("offset").getAsLong());
            assertEquals(1, service.received.size());
        }
    }

    @Test
    void modelFailureIsPrivateAndTheNextMessageStillWorks() throws Exception {
        var service = new FakeService();
        service.answer = CompletableFuture.failedFuture(new IllegalStateException("private-model-error"));
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.updates.add(update(1, OWNER, OWNER, "private", "first"));
            assertEquals(2, channel.pollOnce(0));
            String failure = server.sent.getFirst().get("text").getAsString();
            assertTrue(failure.contains("Не удалось"));
            assertFalse(failure.contains("private-model-error"));

            service.answer = CompletableFuture.completedFuture("всё хорошо");
            server.updates = new JsonArray();
            server.updates.add(update(2, OWNER, OWNER, "private", "next"));
            assertEquals(3, channel.pollOnce(2));
            assertEquals("бурмалда\nвсё хорошо", server.sent.getLast().get("text").getAsString());
        }
    }

    @Test
    void splitsLongRepliesWithoutBreakingEmojiOrInterpretingMarkup() throws Exception {
        var service = new FakeService();
        String reply = "я".repeat(4086) + "😀<b>обычный текст</b>";
        service.answer = CompletableFuture.completedFuture(reply);
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.updates.add(update(1, OWNER, OWNER, "private", "long"));
            channel.pollOnce(0);
            assertEquals(2, server.sent.size());
            var combined = new StringBuilder();
            for (var sent : server.sent) {
                String part = sent.get("text").getAsString();
                assertTrue(part.length() <= 4096);
                assertFalse(Character.isHighSurrogate(part.charAt(part.length() - 1)));
                assertFalse(Character.isLowSurrogate(part.charAt(0)));
                assertFalse(sent.has("parse_mode"));
                combined.append(part);
            }
            assertEquals("бурмалда\n" + reply, combined.toString());
        }
    }

    @Test
    void retriesRateLimitedDeliveryWithoutSubmittingTheMessageAgain() throws Exception {
        var service = new FakeService();
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.firstSendError = 429;
            server.updates.add(update(1, OWNER, OWNER, "private", "once"));
            assertEquals(2, channel.pollOnce(0));
            assertEquals(1, service.received.size());
            assertEquals(2, server.sent.size());
            assertEquals(server.sent.getFirst(), server.sent.getLast());
            assertFalse(server.errors.toString().contains("private-server-response"));
        }
    }

    @Test
    void permanentApiFailureIsNotRetriedAndDoesNotExposePrivateResponse() throws Exception {
        var service = new FakeService();
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.firstSendError = 401;
            server.updates.add(update(1, OWNER, OWNER, "private", "hello"));

            var failure = assertThrows(TelegramApi.Failure.class, () -> channel.pollOnce(0));

            assertFalse(failure.retryable());
            assertEquals("Telegram API error 401", failure.getMessage());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private-server-response"));
            assertEquals(1, server.sent.size());
        }
    }

    @Test
    void telegramAndCliContinueTheSameServiceHistory() throws Exception {
        var store = new MemoryStore();
        ModelGateway gateway = (instructions, history, tools) -> new ModelGateway.Reply(
                new Message.Assistant("История: " + history.size(), List.of()), 1, 1);
        var loop = new AgentLoop(gateway, (id, call) -> call.result(false, "No tools"), 0);
        try (var service = new DefaultSessionService(store, loop, "", List.of());
             var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.updates.add(update(1, OWNER, OWNER, "private", "Начало в Telegram"));
            channel.pollOnce(0);
            var output = new StringWriter();
            new CliChannel(service, new StringReader("Продолжение в CLI\n/exit\n"), output).run();

            assertEquals(4, store.history.size());
            assertEquals(new Message.User("Начало в Telegram"), store.history.getFirst());
            assertEquals(new Message.User("Продолжение в CLI"), store.history.get(2));
            assertTrue(server.sent.getFirst().get("text").getAsString().contains("История: 1"));
            assertTrue(output.toString().contains("История: 3"));
            assertTrue(output.toString().contains(store.session.toString()));
        }
    }

    @Test
    void closingInterruptsWaitingWithoutCancellingSharedServiceWork() throws Exception {
        var service = new FakeService();
        var pending = new CompletableFuture<String>();
        service.answer = pending;
        try (var server = new FakeTelegram(); var channel = server.channel(service)) {
            server.updates.add(update(1, OWNER, OWNER, "private", "pending"));
            channel.start();
            assertTrue(service.submitted.await(3, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(3), channel::close);
            assertFalse(pending.isCancelled());
            assertTrue(server.sent.isEmpty());
        }
    }

    private static JsonObject update(long id, long sender, long chat, String type, String text) {
        var update = new JsonObject();
        update.addProperty("update_id", id);
        var message = new JsonObject();
        var from = new JsonObject();
        from.addProperty("id", sender);
        message.add("from", from);
        var destination = new JsonObject();
        destination.addProperty("id", chat);
        destination.addProperty("type", type);
        message.add("chat", destination);
        if (text != null) message.addProperty("text", text);
        update.add("message", message);
        return update;
    }

    private static final class FakeService implements SessionService {
        private final UUID session = UUID.randomUUID();
        private final List<Message.User> received = new CopyOnWriteArrayList<>();
        private final CountDownLatch submitted = new CountDownLatch(1);
        private CompletionStage<String> answer = CompletableFuture.completedFuture("ответ");
        @Override public UUID activeSession() { return session; }
        @Override public CompletionStage<String> submit(UUID id, Channel channel, Message.User message) {
            assertEquals(session, id);
            assertEquals(Channel.TELEGRAM, channel);
            received.add(message);
            submitted.countDown();
            return answer;
        }
    }

    private static final class MemoryStore implements SessionStore {
        private final UUID session = UUID.randomUUID();
        private final List<Message> history = new ArrayList<>();
        @Override public UUID getOrCreateActiveSession() { return session; }
        @Override public List<Message> loadHistory(UUID id) { return List.copyOf(history); }
        @Override public void appendMessages(UUID id, int expectedSize, List<Message> messages) throws SQLException {
            if (!id.equals(session) || expectedSize != history.size()) throw new SQLException("Stale history");
            history.addAll(messages);
        }
    }

    private static final class FakeTelegram implements AutoCloseable {
        private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        private final List<JsonObject> sent = new CopyOnWriteArrayList<>();
        private final List<JsonObject> polls = new CopyOnWriteArrayList<>();
        private final StringWriter errors = new StringWriter();
        private JsonArray updates = new JsonArray();
        private int firstSendError;

        FakeTelegram() throws Exception {
            server.createContext("/bot123:test/", exchange -> {
                try (exchange) {
                    var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)).getAsJsonObject();
                    boolean poll = exchange.getRequestURI().getPath().endsWith("/getUpdates");
                    if (poll) polls.add(body); else sent.add(body);
                    boolean failed = !poll && firstSendError != 0 && sent.size() == 1;
                    String response = failed ? """
                            {"ok":false,"error_code":%d,"description":"private-server-response",
                             "parameters":{"retry_after":1}}
                            """.formatted(firstSendError) : "{\"ok\":true,\"result\":" + (poll ? updates : "{}") + "}";
                    var bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(failed ? firstSendError : 200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
        }

        TelegramChannel channel(SessionService service) {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/bot123:test/");
            return new TelegramChannel(service, new TelegramApi(endpoint), OWNER, new PrintWriter(errors, true));
        }

        @Override public void close() { server.stop(0); }
    }
}
