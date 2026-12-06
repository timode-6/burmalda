package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.reminder.Reminder;
import dev.burmalda.reminder.ReminderStore;
import dev.burmalda.observability.Telemetry;
import java.util.Map;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Schedule changes and outbound notifications commit together, without calling the model. */
public final class PostgresReminderStore implements ReminderStore {
    private static final Gson JSON = new Gson();
    private final PostgresSessionStore sessions;
    private final Telemetry telemetry;

    public PostgresReminderStore(PostgresSessionStore sessions) { this(sessions, Telemetry.noop()); }
    public PostgresReminderStore(PostgresSessionStore sessions, Telemetry telemetry) { this.sessions = sessions; this.telemetry = telemetry; }

    @Override public void create(Reminder reminder) throws SQLException {
        try (var connection = sessions.connect(); var insert = connection.prepareStatement("""
                INSERT INTO reminders (id, session_id, bot_id, owner_id, text, starts_at, zone_id, recurrence, next_run_at, status, trace_parent)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setObject(1, reminder.id());
            insert.setObject(2, reminder.sessionId());
            insert.setLong(3, reminder.target().botId());
            insert.setLong(4, reminder.target().ownerId());
            insert.setString(5, reminder.text());
            insert.setObject(6, reminder.schedule().startsAt());
            insert.setString(7, reminder.schedule().zone().getId());
            insert.setString(8, reminder.schedule().recurrence().name());
            insert.setObject(9, utc(reminder.nextRun()));
            insert.setString(10, reminder.status().name());
            insert.setString(11, reminder.traceParent().isEmpty() ? Telemetry.currentParent() : reminder.traceParent());
            insert.executeUpdate();
        }
    }

    @Override public List<Reminder> list(UUID session, Reminder.Target target) throws SQLException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                SELECT * FROM reminders WHERE session_id = ? AND bot_id = ? AND owner_id = ? AND status = 'ACTIVE'
                ORDER BY next_run_at, id LIMIT 20
                """)) {
            query.setObject(1, session);
            query.setLong(2, target.botId());
            query.setLong(3, target.ownerId());
            var reminders = new ArrayList<Reminder>();
            try (var rows = query.executeQuery()) { while (rows.next()) reminders.add(decode(rows)); }
            return List.copyOf(reminders);
        }
    }

    @Override public boolean cancel(UUID session, Reminder.Target target, UUID id) throws SQLException {
        try (var connection = sessions.connect()) {
            connection.setAutoCommit(false);
            // Lock in the same order as the scheduler: reminder first, then its pending deliveries.
            try (var cancel = connection.prepareStatement("""
                    UPDATE reminders SET status = 'CANCELLED'
                    WHERE id = ? AND session_id = ? AND bot_id = ? AND owner_id = ? AND status <> 'CANCELLED'
                    """)) {
                cancel.setObject(1, id);
                cancel.setObject(2, session);
                cancel.setLong(3, target.botId());
                cancel.setLong(4, target.ownerId());
                if (cancel.executeUpdate() == 0) { connection.rollback(); return false; }
            }
            try (var pending = connection.prepareStatement(
                    "UPDATE telegram_deliveries SET cancelled = TRUE WHERE reminder_id = ? AND delivered_at IS NULL")) {
                pending.setObject(1, id);
                pending.executeUpdate();
            }
            connection.commit();
            return true;
        }
    }

    @Override public int enqueueDue(Reminder.Target target, Instant now) throws SQLException {
        try (var connection = sessions.connect()) {
            connection.setAutoCommit(false);
            try {
                var due = due(connection, target, now);
                for (var reminder : due) queueOccurrence(connection, reminder, now);
                connection.commit();
                return due.size();
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        }
    }

    private static List<Reminder> due(Connection connection, Reminder.Target target, Instant now) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT * FROM reminders WHERE bot_id = ? AND owner_id = ? AND status = 'ACTIVE' AND next_run_at <= ?
                ORDER BY next_run_at, id LIMIT 32 FOR UPDATE SKIP LOCKED
                """)) {
            query.setLong(1, target.botId());
            query.setLong(2, target.ownerId());
            query.setObject(3, utc(now));
            var due = new ArrayList<Reminder>();
            try (var rows = query.executeQuery()) { while (rows.next()) due.add(decode(rows)); }
            return due;
        }
    }

    private void queueOccurrence(Connection connection, Reminder reminder, Instant now) throws SQLException {
        try (var operation = telemetry.linked("reminder.prepare", reminder.traceParent(),
                Map.of("reminder_id", reminder.id(), "session_id", reminder.sessionId(), "channel", "TELEGRAM"))) {
            try { saveOccurrence(connection, reminder, now); }
            catch (SQLException | RuntimeException failure) { operation.failed(failure); throw failure; }
        }
    }

    private static void saveOccurrence(Connection connection, Reminder reminder, Instant now) throws SQLException {
        try (var notification = connection.prepareStatement("""
                INSERT INTO telegram_deliveries (id, bot_id, owner_id, reply, reminder_id, occurrence_at, trace_parent)
                VALUES (?, ?, ?, ?::json, ?, ?, ?) ON CONFLICT (reminder_id, occurrence_at) DO NOTHING
                """)) {
            notification.setObject(1, UUID.randomUUID());
            notification.setLong(2, reminder.target().botId());
            notification.setLong(3, reminder.target().ownerId());
            notification.setString(4, JSON.toJson("Напоминание: " + reminder.text()));
            notification.setObject(5, reminder.id());
            notification.setObject(6, utc(reminder.nextRun()));
            notification.setString(7, Telemetry.currentParent());
            notification.executeUpdate();
        }
        var next = reminder.schedule().nextAfter(now);
        try (var advance = connection.prepareStatement("UPDATE reminders SET next_run_at = ?, status = ? WHERE id = ?")) {
            advance.setObject(1, utc(next.orElse(reminder.nextRun())));
            advance.setString(2, next.isPresent() ? Reminder.Status.ACTIVE.name() : Reminder.Status.COMPLETED.name());
            advance.setObject(3, reminder.id());
            advance.executeUpdate();
        }
    }

    private static Reminder decode(ResultSet rows) throws SQLException {
        return new Reminder(rows.getObject("id", UUID.class), rows.getObject("session_id", UUID.class),
                new Reminder.Target(rows.getLong("bot_id"), rows.getLong("owner_id")), rows.getString("text"),
                new Reminder.Schedule(rows.getObject("starts_at", LocalDateTime.class), ZoneId.of(rows.getString("zone_id")),
                        Reminder.Recurrence.valueOf(rows.getString("recurrence"))),
                rows.getObject("next_run_at", OffsetDateTime.class).toInstant(), Reminder.Status.valueOf(rows.getString("status")),
                rows.getString("trace_parent"));
    }

    private static OffsetDateTime utc(Instant time) { return time.atOffset(ZoneOffset.UTC); }
}
