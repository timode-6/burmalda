package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.channel.TelegramStore;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.observability.Telemetry;
import java.time.Instant;
import java.util.Map;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Inbox and delivery records share the same database and task execution as CLI. */
public final class PostgresTelegramStore implements TelegramStore {
    private static final Gson JSON = new Gson();
    private final PostgresSessionStore sessions;
    private final Telemetry telemetry;

    public PostgresTelegramStore(PostgresSessionStore sessions) {
        this(sessions, Telemetry.noop());
    }

    public PostgresTelegramStore(PostgresSessionStore sessions, Telemetry telemetry) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.telemetry = telemetry;
    }

    @Override public long offset(long botId) throws SQLException {
        // Telegram can choose a random update ID after a week without updates. Expire an idle cursor earlier.
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                SELECT CASE WHEN updated_at < CURRENT_TIMESTAMP - INTERVAL '6 days' THEN 0 ELSE next_offset END
                FROM telegram_offsets WHERE bot_id = ?
                """)) {
            query.setLong(1, botId);
            try (var rows = query.executeQuery()) { return rows.next() ? rows.getLong(1) : 0; }
        }
    }

    @Override public void accept(Update update, UUID sessionId, Message.User message) throws SQLException {
        var id = UUID.randomUUID();
        try (var operation = telemetry.resume("task.accept", "", Map.of("task_id", id, "session_id", sessionId, "channel", "TELEGRAM"))) {
            try { save(update, new Task(id, sessionId, Channel.TELEGRAM, message, Telemetry.currentParent(), Instant.now()), null); }
            catch (SQLException | RuntimeException failure) { operation.failed(failure); throw failure; }
        }
    }

    @Override public void reply(Update update, String text) throws SQLException {
        try (var operation = telemetry.resume("telegram.command", "", Map.of("channel", "TELEGRAM"))) {
            try { save(update, null, Objects.requireNonNull(text, "text")); }
            catch (SQLException | RuntimeException failure) { operation.failed(failure); throw failure; }
        }
    }

    private void save(Update update, Task task, String reply) throws SQLException {
        try (var connection = sessions.connect()) {
            connection.setAutoCommit(false);
            try {
                try (var receipt = connection.prepareStatement("""
                        INSERT INTO telegram_updates (bot_id, update_id, owner_id, task_id, reply)
                        VALUES (?, ?, ?, ?, ?::json) ON CONFLICT (bot_id, update_id) DO NOTHING RETURNING delivery_id
                        """)) {
                    receipt.setLong(1, update.botId());
                    receipt.setLong(2, update.updateId());
                    receipt.setLong(3, update.ownerId());
                    receipt.setObject(4, task == null ? null : task.id());
                    receipt.setString(5, reply == null ? null : JSON.toJson(reply));
                    try (var rows = receipt.executeQuery()) {
                        if (rows.next()) {
                            if (task != null) PostgresTaskStore.enqueue(connection, task);
                            try (var delivery = connection.prepareStatement("""
                                    INSERT INTO telegram_deliveries (id, bot_id, owner_id, task_id, reply, trace_parent)
                                    VALUES (?, ?, ?, ?, ?::json, ?)
                                    """)) {
                                delivery.setObject(1, rows.getObject(1, UUID.class));
                                delivery.setLong(2, update.botId());
                                delivery.setLong(3, update.ownerId());
                                delivery.setObject(4, task == null ? null : task.id());
                                delivery.setString(5, reply == null ? null : JSON.toJson(reply));
                                delivery.setString(6, task == null ? Telemetry.currentParent() : "");
                                delivery.executeUpdate();
                            }
                        }
                    }
                }
                checkpoint(connection, update.botId(), update.updateId());
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        }
    }

    @Override public void skip(long botId, long updateId) throws SQLException {
        try (var connection = sessions.connect()) { checkpoint(connection, botId, updateId); }
    }

    private static void checkpoint(Connection connection, long botId, long updateId) throws SQLException {
        try (var save = connection.prepareStatement("""
                INSERT INTO telegram_offsets (bot_id, next_offset) VALUES (?, ?)
                ON CONFLICT (bot_id) DO UPDATE SET
                    next_offset = CASE WHEN telegram_offsets.updated_at < CURRENT_TIMESTAMP - INTERVAL '6 days'
                        THEN EXCLUDED.next_offset ELSE GREATEST(telegram_offsets.next_offset, EXCLUDED.next_offset) END,
                    updated_at = CURRENT_TIMESTAMP
                """)) {
            save.setLong(1, botId);
            save.setLong(2, Math.addExact(updateId, 1));
            save.executeUpdate();
        }
    }

    @Override public Optional<Delivery> nextDelivery(long botId, long ownerId) throws SQLException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                SELECT u.id, u.sent_chars, COALESCE(u.reply, t.result) AS reply,
                       COALESCE(t.status, 'SUCCEEDED') AS status,
                       COALESCE(NULLIF(u.trace_parent, ''), t.trace_parent, '') AS trace_parent
                FROM telegram_deliveries u LEFT JOIN tasks t ON t.id = u.task_id
                WHERE u.bot_id = ? AND u.owner_id = ? AND u.delivered_at IS NULL AND NOT u.cancelled
                    AND (u.reply IS NOT NULL OR t.status IN ('SUCCEEDED', 'FAILED', 'INTERRUPTED'))
                ORDER BY u.position LIMIT 1
                """)) {
            query.setLong(1, botId);
            query.setLong(2, ownerId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new Delivery(rows.getObject("id", UUID.class), botId, ownerId,
                        Task.Status.valueOf(rows.getString("status")), JSON.fromJson(rows.getString("reply"), String.class),
                        rows.getInt("sent_chars"), rows.getString("trace_parent")));
            }
        }
    }

    @Override public boolean pending(Delivery delivery) throws SQLException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                SELECT 1 FROM telegram_deliveries
                WHERE id = ? AND bot_id = ? AND owner_id = ? AND delivered_at IS NULL AND NOT cancelled
                """)) {
            query.setObject(1, delivery.id());
            query.setLong(2, delivery.botId());
            query.setLong(3, delivery.ownerId());
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    @Override public void sent(Delivery delivery, int sentChars, boolean complete) throws SQLException {
        if (sentChars < delivery.sentChars()) throw new IllegalArgumentException("Delivery progress must not move backwards");
        try (var connection = sessions.connect(); var save = connection.prepareStatement("""
                UPDATE telegram_deliveries SET sent_chars = GREATEST(sent_chars, ?),
                    delivered_at = CASE WHEN ? THEN COALESCE(delivered_at, CURRENT_TIMESTAMP) ELSE delivered_at END
                WHERE bot_id = ? AND id = ? AND owner_id = ?
                """)) {
            save.setInt(1, sentChars);
            save.setBoolean(2, complete);
            save.setLong(3, delivery.botId());
            save.setObject(4, delivery.id());
            save.setLong(5, delivery.ownerId());
            if (save.executeUpdate() != 1) throw new SQLException("Delivery does not exist");
        }
    }
}
