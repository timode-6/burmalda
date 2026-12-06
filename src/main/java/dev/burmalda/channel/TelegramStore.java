package dev.burmalda.channel;

import dev.burmalda.contract.Message;
import dev.burmalda.session.Task;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/** Durable Telegram receipts and delivery progress, backed by the common conversation queue. */
public interface TelegramStore {
    record Update(long botId, long ownerId, long updateId) {}
    record Delivery(UUID id, long botId, long ownerId, Task.Status status, String text, int sentChars, String traceParent) {
        public Delivery(UUID id, long botId, long ownerId, Task.Status status, String text, int sentChars) {
            this(id, botId, ownerId, status, text, sentChars, "");
        }
    }

    long offset(long botId) throws SQLException;
    void accept(Update update, UUID sessionId, Message.User message) throws SQLException;
    void reply(Update update, String text) throws SQLException;
    void skip(long botId, long updateId) throws SQLException;
    Optional<Delivery> nextDelivery(long botId, long ownerId) throws SQLException;
    boolean pending(Delivery delivery) throws SQLException;
    void sent(Delivery delivery, int sentChars, boolean complete) throws SQLException;
}
