package dev.burmalda.channel;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;

/** Private owner-only chat; history and turn ordering belong to the shared SessionService. */
public final class TelegramChannel implements AutoCloseable {
    private static final String TITLE = "бурмалда\n";
    private static final String MESSAGE = "message";
    private static final String TEXT = "text";
    private final SessionService service;
    private final TelegramApi api;
    private final long ownerId;
    private final PrintWriter errors;
    private final Thread worker;

    TelegramChannel(SessionService service, TelegramApi api, long ownerId, PrintWriter errors) {
        this.service = service;
        this.api = api;
        this.ownerId = ownerId;
        this.errors = errors;
        worker = Thread.ofPlatform().name("burmalda-telegram").daemon(true).unstarted(this::run);
    }

    public static Optional<TelegramChannel> fromEnvironment(SessionService service,
            Map<String, String> environment, PrintWriter errors) {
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
        return Optional.of(new TelegramChannel(service, new TelegramApi(token), ownerId, errors));
    }

    public void start() { worker.start(); }

    private void run() {
        long offset = 0;
        try {
            while (!Thread.currentThread().isInterrupted()) offset = pollOnce(offset);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            errors.println("бурмалда: Telegram остановлен. Проверьте токен, webhook и отсутствие второго запуска бота.");
        }
    }

    long pollOnce(long offset) throws IOException, InterruptedException {
        var parameters = new JsonObject();
        parameters.addProperty("offset", offset);
        parameters.addProperty("timeout", 25);
        var allowed = new JsonArray();
        allowed.add(MESSAGE);
        parameters.add("allowed_updates", allowed);
        for (var item : request("getUpdates", parameters).getAsJsonArray()) {
            var update = item.getAsJsonObject();
            long updateId = update.get("update_id").getAsLong();
            if (updateId < offset) continue;
            handle(update);
            offset = updateId + 1;
        }
        return offset;
    }

    private void handle(JsonObject update) throws IOException, InterruptedException {
        if (!update.has(MESSAGE)) return;

        var message = update.getAsJsonObject(MESSAGE);
        var sender = message.getAsJsonObject("from");
        var chat = message.getAsJsonObject("chat");

        // Check both sender and destination before reading text or enqueueing any work.
        if (sender == null || chat == null || sender.get("id").getAsLong() != ownerId
                || chat.get("id").getAsLong() != ownerId || !"private".equals(chat.get("type").getAsString())) return;

        if (!message.has(TEXT)) {
            sendReply("Пока принимаю только текстовые сообщения.");
            return;
        }

        String text = message.get(TEXT).getAsString();

        if (text.isBlank()) return;

        String reply;
        switch (text.strip()) {
            case "/start", "/help" -> reply = "Напишите сообщение. История общая с CLI.\n/session — текущая сессия; /help — справка.";
            case "/session" -> reply = "Сессия: " + service.activeSession();
            default -> {
                try {
                    reply = service.submit(service.activeSession(), SessionService.Channel.TELEGRAM,
                            new Message.User(text)).toCompletableFuture().get();
                } catch (ExecutionException ignored) {
                    reply = "Не удалось обработать сообщение. Попробуйте ещё раз.";
                }
            }

        }
        sendReply(reply);
    }

    private void sendReply(String text) throws IOException, InterruptedException {
        String reply = TITLE + text;

        for (int start = 0; start < reply.length();) {
            int end = Math.min(start + 4096, reply.length());
            if (end < reply.length() && Character.isHighSurrogate(reply.charAt(end - 1))) end--;
            var parameters = new JsonObject();
            parameters.addProperty("chat_id", ownerId);
            parameters.addProperty(TEXT, reply.substring(start, end));
            request("sendMessage", parameters);
            start = end;
        }
    }

    private JsonElement request(String method, JsonObject parameters) throws IOException, InterruptedException {
        while (!Thread.currentThread().isInterrupted()) {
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
            Thread.sleep(Duration.ofSeconds(delay));
        }

        throw new InterruptedException("Telegram stopped");
    }

    @Override public void close() {
        worker.interrupt();
        api.close();

        try {
            worker.join(5000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
