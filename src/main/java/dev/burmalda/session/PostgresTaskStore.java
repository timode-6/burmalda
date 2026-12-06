package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.observability.Telemetry;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;

/** A dedicated connection holds the worker lock, with no transaction open during model/tool calls. */
public final class PostgresTaskStore implements TaskStore {
    private static final Gson JSON = new Gson();
    private final PostgresSessionStore sessions;
    private Connection workerConnection;
    private UUID sessionId;

    public PostgresTaskStore(PostgresSessionStore sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    @Override public List<UUID> start(UUID session) throws SQLException {
        if (workerConnection != null) throw new IllegalStateException("Task store already started");
        workerConnection = sessions.connect();
        sessionId = session;
        try {
            try (var lock = workerConnection.prepareStatement(
                    "SELECT pg_try_advisory_lock(hashtextextended(current_schema() || ':' || ?::text, 0))")) {
                lock.setObject(1, sessionId);
                try (var rows = lock.executeQuery()) {
                    if (!rows.next() || !rows.getBoolean(1)) throw new SQLException("Another worker owns this session");
                }
            }
            // A previous process may have executed external effects. Never replay its unfinished turn.
            try (var recovery = workerConnection.prepareStatement(
                    "UPDATE tasks SET status = ?, finished_at = CURRENT_TIMESTAMP WHERE session_id = ? AND status = ?")) {
                recovery.setString(1, Task.Status.INTERRUPTED.name());
                recovery.setObject(2, sessionId);
                recovery.setString(3, Task.Status.RUNNING.name());
                recovery.executeUpdate();
            }
            // Include earlier interruptions too: the previous recovery may have committed before losing its reply.
            try (var query = workerConnection.prepareStatement("SELECT id FROM tasks WHERE session_id = ? AND status = ?")) {
                query.setObject(1, sessionId);
                query.setString(2, Task.Status.INTERRUPTED.name());
                var interrupted = new ArrayList<UUID>();
                try (var rows = query.executeQuery()) {
                    while (rows.next()) interrupted.add(rows.getObject("id", UUID.class));
                }
                return List.copyOf(interrupted);
            }
        } catch (SQLException | RuntimeException failure) {
            try { close(); } catch (SQLException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @Override public void enqueue(Task task) throws SQLException {
        if (!task.sessionId().equals(sessionId)) throw new IllegalArgumentException("Unknown queue session");
        try (var connection = sessions.connect()) {
            connection.setAutoCommit(false);
            enqueue(connection, task);
            connection.commit();
        }
    }

    /** Also used by the Telegram inbox transaction: it must not acknowledge an update without its task. */
    static void enqueue(Connection connection, Task task) throws SQLException {
        // Assign FIFO positions under the session lock, so concurrent submissions cannot overtake each other.
        try (var lock = connection.prepareStatement("SELECT id FROM sessions WHERE id = ? FOR UPDATE")) {
            lock.setObject(1, task.sessionId());
            try (var rows = lock.executeQuery()) {
                if (!rows.next()) throw new SQLException("Session does not exist");
            }
        }
        try (var insert = connection.prepareStatement(
                "INSERT INTO tasks (id, session_id, channel, message, trace_parent, created_at) VALUES (?, ?, ?, ?::json, ?, ?)")) {
            insert.setObject(1, task.id());
            insert.setObject(2, task.sessionId());
            insert.setString(3, task.channel().name());
            insert.setString(4, JSON.toJson(task.message()));
            insert.setString(5, task.traceParent());
            insert.setObject(6, task.createdAt().atOffset(ZoneOffset.UTC));
            insert.executeUpdate();
        }
    }

    @Override public Optional<Task> claimNext() throws SQLException {
        try (var claim = workerConnection.prepareStatement("""
                UPDATE tasks SET status = ? WHERE id = (
                    SELECT id FROM tasks WHERE session_id = ? AND status = ?
                    ORDER BY position LIMIT 1 FOR UPDATE SKIP LOCKED
                ) RETURNING id, channel, message, trace_parent, created_at
                """)) {
            claim.setString(1, Task.Status.RUNNING.name());
            claim.setObject(2, sessionId);
            claim.setString(3, Task.Status.PENDING.name());
            try (var rows = claim.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                return Optional.of(new Task(rows.getObject("id", UUID.class), sessionId,
                        Channel.valueOf(rows.getString("channel")), JSON.fromJson(rows.getString("message"), Message.User.class),
                        rows.getString("trace_parent"), rows.getObject("created_at", OffsetDateTime.class).toInstant()));
            }
        }
    }

    @Override public void complete(Task task, int expectedHistorySize, List<Message> messages) throws SQLException {
        var additions = List.copyOf(messages);
        if (!(additions.getLast() instanceof Message.Assistant reply) || !reply.calls().isEmpty()) {
            throw new IllegalArgumentException("A completed turn must end with the final assistant reply");
        }
        workerConnection.setAutoCommit(false);
        try {
            // Update first to reject stale completions; a failed history append rolls this back too.
            try (var done = workerConnection.prepareStatement("""
                    UPDATE tasks SET status = ?, result = ?::json, finished_at = CURRENT_TIMESTAMP, trace_parent = ?
                    WHERE id = ? AND session_id = ? AND status = ?
                    """)) {
                done.setString(1, Task.Status.SUCCEEDED.name());
                done.setString(2, JSON.toJson(reply.text()));
                done.setString(3, Telemetry.currentParent());
                done.setObject(4, task.id());
                done.setObject(5, sessionId);
                done.setString(6, Task.Status.RUNNING.name());
                if (done.executeUpdate() != 1) throw new SQLException("Task is no longer running");
            }
            PostgresSessionStore.appendMessages(workerConnection, sessionId, expectedHistorySize, additions);
            workerConnection.commit();
        } catch (SQLException | RuntimeException failure) {
            try { workerConnection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        } finally {
            workerConnection.setAutoCommit(true);
        }
    }

    @Override public void fail(Task task) throws SQLException {
        try (var failed = workerConnection.prepareStatement("""
                UPDATE tasks SET status = ?, finished_at = CURRENT_TIMESTAMP, trace_parent = ?
                WHERE id = ? AND session_id = ? AND status = ?
                """)) {
            failed.setString(1, Task.Status.FAILED.name());
            failed.setString(2, Telemetry.currentParent());
            failed.setObject(3, task.id());
            failed.setObject(4, sessionId);
            failed.setString(5, Task.Status.RUNNING.name());
            if (failed.executeUpdate() != 1) throw new SQLException("Task is no longer running");
        }
    }

    @Override public void close() throws SQLException {
        var connection = workerConnection;
        workerConnection = null;
        if (connection != null) connection.close();
    }
}
