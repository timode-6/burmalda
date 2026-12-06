package dev.burmalda.channel;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService;
import dev.burmalda.observability.Telemetry;
import dev.burmalda.observability.EventLog;
import java.io.IOException;
import java.io.PrintWriter;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Private owner-only chat; history and turn ordering belong to the shared SessionService. */
public final class TelegramChannel implements AutoCloseable {
    private static final String TITLE = "бурмалда\n";
    private static final String MESSAGE = "message";
    private static final String TEXT = "text";
    private final SessionService service;
    private final Telemetry telemetry;
    private final TelegramStore store;
    private final TelegramApi api;
    private final long botId;
    private final long ownerId;
    private final PrintWriter errors;
    private final long pollMillis;
    private final Thread poller;
    private final Thread sender;
    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean closing;

    TelegramChannel(SessionService service, TelegramStore store, TelegramApi api,
                    long botId, long ownerId, PrintWriter errors, Duration pollInterval) {
        this(service, store, api, botId, ownerId, errors, pollInterval, Telemetry.noop());
    }

    TelegramChannel(SessionService service, TelegramStore store, TelegramApi api,
                    long botId, long ownerId, PrintWriter errors, Duration pollInterval, Telemetry telemetry) {
        this.service = service;
        this.telemetry = telemetry;
        this.store = store;
        this.api = api;
        this.botId = botId;
        this.ownerId = ownerId;
        this.errors = errors;
        pollMillis = pollInterval.toMillis();
        if (pollMillis < 1) throw new IllegalArgumentException("Telegram delivery poll interval must be positive");
        poller = Thread.ofPlatform().name("burmalda-telegram-poll").daemon(true).unstarted(() -> run(true));
        sender = Thread.ofPlatform().name("burmalda-telegram-delivery").daemon(true).unstarted(() -> run(false));
    }

    /** Parsed once and shared with reminder delivery. The token has no public accessor or generated toString. */
    public static final class Settings {
        private final String token;
        private final long botId;
        private final long ownerId;
        private final Duration interval;

        private Settings(String token, long botId, long ownerId, Duration interval) {
            this.token = token;
            this.botId = botId;
            this.ownerId = ownerId;
            this.interval = interval;
        }

        public long botId() { return botId; }
        public long ownerId() { return ownerId; }
    }

    public TelegramChannel(SessionService service, TelegramStore store, Settings settings, PrintWriter errors, Telemetry telemetry) {
        this(service, store, new TelegramApi(settings.token), settings.botId, settings.ownerId, errors, settings.interval, telemetry);
    }

    public static Optional<Settings> settingsFromEnvironment(Map<String, String> environment) {
        String token = environment.getOrDefault("TELEGRAM_BOT_TOKEN", "").strip();
        String owner = environment.getOrDefault("TELEGRAM_OWNER_ID", "").strip();
        if (token.isEmpty() && owner.isEmpty()) return Optional.empty();
        if (!token.matches("[0-9]+:[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Set TELEGRAM_BOT_TOKEN to the bot token from BotFather");
        }
        final long ownerId;
        try {
            ownerId = Long.parseLong(owner);
            if (ownerId <= 0) throw new NumberFormatException();
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("Set TELEGRAM_OWNER_ID to the owner's positive numeric Telegram ID");
        }
        final long botId;
        try {
            botId = Long.parseLong(token.substring(0, token.indexOf(':')));
            if (botId <= 0) throw new NumberFormatException();
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("Invalid numeric bot ID in TELEGRAM_BOT_TOKEN");
        }
        var interval = Duration.ofMillis(Long.parseLong(environment.getOrDefault("BURMALDA_QUEUE_POLL_MS", "500")));
        if (interval.toMillis() < 1) throw new IllegalArgumentException("Telegram delivery poll interval must be positive");
        return Optional.of(new Settings(token, botId, ownerId, interval));
    }

    public void start() {
        poller.start();
        sender.start();
    }

    private void run(boolean polling) {
        try {
            while (!closing) {
                try {
                    if (polling) pollOnce();
                    else if (!deliverOnce()) awaitStop(Duration.ofMillis(pollMillis));
                } catch (SQLException ignored) { waitForDatabase(); }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            telemetry.event(EventLog.Level.ERROR, polling ? "telegram.poll.stopped" : "telegram.delivery.stopped",
                    Map.of("error_type", failure.getClass().getSimpleName()));
            errors.println(polling
                    ? "бурмалда: Telegram остановлен. Проверьте токен, webhook и отсутствие второго запуска бота."
                    : "бурмалда: доставка Telegram остановлена. Готовые ответы сохранены в БД.");
            stop();
        }
    }

    long pollOnce() throws IOException, SQLException, InterruptedException {
        long offset = store.offset(botId);
        var parameters = new JsonObject();
        parameters.addProperty("offset", offset);
        parameters.addProperty("timeout", 25);
        var allowed = new JsonArray();
        allowed.add(MESSAGE);
        parameters.add("allowed_updates", allowed);
        var updates = request("getUpdates", parameters, null);
        if (updates == null || !updates.isJsonArray()) throw new IOException("Invalid Telegram updates response");
        for (var item : updates.getAsJsonArray()) {
            var update = item.getAsJsonObject();
            long updateId = update.get("update_id").getAsLong();
            if (updateId < offset) continue;
            handle(update);
            offset = updateId + 1;
        }
        return offset;
    }

    private void handle(JsonObject update) throws SQLException {
        long updateId = update.get("update_id").getAsLong();
        if (!update.has(MESSAGE)) {
            store.skip(botId, updateId);
            return;
        }

        var message = update.getAsJsonObject(MESSAGE);
        var sender = message.getAsJsonObject("from");
        var chat = message.getAsJsonObject("chat");

        // Check both sender and destination before reading text or enqueueing any work.
        if (sender == null || chat == null || sender.get("id").getAsLong() != ownerId
                || chat.get("id").getAsLong() != ownerId || !"private".equals(chat.get("type").getAsString())) {
            store.skip(botId, updateId);
            return;
        }

        var receipt = new TelegramStore.Update(botId, ownerId, updateId);
        if (!message.has(TEXT)) {
            store.reply(receipt, "Пока принимаю только текстовые сообщения.");
            return;
        }

        String text = message.get(TEXT).getAsString();

        if (text.isBlank()) {
            store.skip(botId, updateId);
            return;
        }

        switch (text.strip()) {
            case "/start", "/help" -> store.reply(receipt,
                    "Напишите сообщение. История общая с CLI.\n/session — текущая сессия; /help — справка.");
            case "/session" -> store.reply(receipt, "Сессия: " + service.activeSession());
            default -> store.accept(receipt, service.activeSession(), new Message.User(text));

        }
    }

    boolean deliverOnce() throws IOException, SQLException, InterruptedException {
        var next = store.nextDelivery(botId, ownerId);
        if (next.isEmpty()) return false;
        var delivery = next.get();
        try (var operation = telemetry.resume("telegram.deliver", delivery.traceParent(),
                Map.of("delivery_id", delivery.id(), "channel", "TELEGRAM"))) {
            try { deliver(delivery, operation); return true; }
            catch (IOException | SQLException | InterruptedException | RuntimeException failure) {
                operation.failed(failure);
                throw failure;
            }
        }
    }

    private void deliver(TelegramStore.Delivery delivery, Telemetry.Operation operation)
            throws IOException, SQLException, InterruptedException {
        String text = switch (delivery.status()) {
            case SUCCEEDED -> delivery.text();
            case FAILED -> "Не удалось обработать сообщение. Попробуйте ещё раз.";
            case INTERRUPTED -> "Обработка была прервана. Задача не запускалась повторно. Проверьте результат перед повтором запроса.";
            default -> throw new IllegalStateException("Task is not ready for delivery");
        };
        String reply = TITLE + text;
        int start = delivery.sentChars();
        if (start < 0 || start > reply.length()) throw new IllegalStateException("Invalid delivery progress");
        if (start == reply.length()) saveProgress(delivery, start, true);
        while (start < reply.length()) {
            int end = Math.min(start + 4096, reply.length());
            if (end < reply.length() && Character.isHighSurrogate(reply.charAt(end - 1))) end--;
            var parameters = new JsonObject();
            parameters.addProperty("chat_id", ownerId);
            parameters.addProperty(TEXT, reply.substring(start, end));
            if (request("sendMessage", parameters, delivery) == null) { operation.cancelled(); return; }
            saveProgress(delivery, end, end == reply.length());
            start = end;
        }
    }

    private void saveProgress(TelegramStore.Delivery delivery, int sentChars, boolean complete) throws InterruptedException {
        // After HTTP success retry only the checkpoint, not sendMessage, while this process is alive.
        while (true) {
            try {
                store.sent(delivery, sentChars, complete);
                return;
            } catch (SQLException ignored) {
                if (closing) throw new InterruptedException("Telegram stopped before delivery checkpoint");
                waitForDatabase();
            }
        }
    }

    private void waitForDatabase() throws InterruptedException {
        telemetry.event(EventLog.Level.WARN, "telegram.database.retry", Map.of());
        errors.println("бурмалда: БД временно недоступна, состояние Telegram будет сохранено повторно.");
        awaitStop(Duration.ofSeconds(3));
    }

    private JsonElement request(String method, JsonObject parameters, TelegramStore.Delivery delivery)
            throws IOException, SQLException, InterruptedException {
        while (!closing && !Thread.currentThread().isInterrupted()) {
            if (delivery != null && !store.pending(delivery)) return null;
            int delay = 3;

            try {
                return api.call(method, parameters);
            } catch (TelegramApi.Failure failure) {
                if (!failure.retryable()) throw failure;
                delay = failure.retrySeconds();
            } catch (IOException ignored) {
                // Retry delivery here so a temporary network failure never reruns the agent turn.
            }

            errors.println("бурмалда: Telegram временно недоступен, повторяем запрос.");
            telemetry.event(EventLog.Level.WARN, "telegram.network.retry", Map.of());
            awaitStop(Duration.ofSeconds(delay));
        }

        throw new InterruptedException("Telegram stopped");
    }

    /** Waits for either the retry/poll deadline or shutdown; shutdown wakes both channel threads. */
    private void awaitStop(Duration timeout) throws InterruptedException {
        if (stopped.await(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new InterruptedException("Telegram stopped");
    }

    private void stop() {
        closing = true;
        stopped.countDown();
        poller.interrupt();
        sender.interrupt();
        api.close();
    }

    @Override public void close() {
        stop();
        try {
            if (Thread.currentThread() != poller) poller.join(5000);
            if (Thread.currentThread() != sender) sender.join(5000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
