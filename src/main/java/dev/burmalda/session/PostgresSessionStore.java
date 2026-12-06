package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.config.ApplicationEnvironment;
import dev.burmalda.contract.Message;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Stores complete Message records without changing the engine's contracts. */
public final class PostgresSessionStore implements SessionStore {
    private static final Gson JSON = new Gson();
    private final String url;
    private final String user;
    private final String password;

    public PostgresSessionStore(String url, String user, String password) {
        this.url = Objects.requireNonNull(url, "url");
        this.user = Objects.requireNonNull(user, "user");
        this.password = Objects.requireNonNull(password, "password");

        if (!url.startsWith("jdbc:postgresql:") || user.isBlank() || password.isBlank()) {
            throw new IllegalArgumentException("Configure BURMALDA_DB_URL, BURMALDA_DB_USER and BURMALDA_DB_PASSWORD");
        }
    }

    public static PostgresSessionStore fromEnvironment() {
        var env = ApplicationEnvironment.load();

        return new PostgresSessionStore(
                env.getOrDefault("BURMALDA_DB_URL", "jdbc:postgresql://127.0.0.1:5432/burmalda"),
                env.getOrDefault("BURMALDA_DB_USER", "burmalda"),
                env.getOrDefault("BURMALDA_DB_PASSWORD", ""));
    }

    @Override
    public UUID getOrCreateActiveSession() throws SQLException {
        try (var connection = connect(); var statement = connection.prepareStatement("""
                INSERT INTO sessions (id, is_active) VALUES (?, TRUE)
                ON CONFLICT (is_active) WHERE is_active
                DO UPDATE SET is_active = EXCLUDED.is_active
                RETURNING id
                """)) {

            statement.setObject(1, UUID.randomUUID());

            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Active session was not returned");

                return rows.getObject("id", UUID.class);
            }
        }
    }

    @Override
    public List<Message> loadHistory(UUID session) throws SQLException {
        Objects.requireNonNull(session, "session");

        try (var connection = connect(); var statement = connection.prepareStatement(
                "SELECT position, kind, payload FROM messages WHERE session_id = ? ORDER BY position")) {

            statement.setObject(1, session);

            var history = new ArrayList<Message>();

            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    int position = rows.getInt("position");
                    if (position != history.size()) throw new SQLException("Non-contiguous history positions");

                    history.add(decode(rows.getString("kind"), rows.getString("payload")));
                }
            }

            return List.copyOf(history);
        }
    }

    @Override
    public void appendMessages(UUID session, int expectedSize, List<Message> messages) throws SQLException {
        Objects.requireNonNull(session, "session");

        var additions = List.copyOf(messages);

        if (expectedSize < 0 || additions.size() > Integer.MAX_VALUE - expectedSize) {
            throw new IllegalArgumentException("Invalid history size");
        }

        try (var connection = connect()) {
            connection.setAutoCommit(false);

            try {
                appendMessages(connection, session, expectedSize, additions);
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }

                throw failure;
            }
        }
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    /** Allows the queue to commit history and task completion in the same transaction. */
    static void appendMessages(Connection connection, UUID session, int expectedSize,
                               List<Message> messages) throws SQLException {
        verifyHistoryVersion(connection, session, expectedSize);
        insertMessages(connection, session, expectedSize, messages);
    }

    private static void verifyHistoryVersion(Connection connection, UUID session, int expectedSize) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT id FROM sessions WHERE id = ? FOR UPDATE")) {
            statement.setObject(1, session);

            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Session does not exist");
            }
        }

        // Read after acquiring the session lock, so another writer cannot change the count.
        try (var statement = connection.prepareStatement("SELECT count(*) FROM messages WHERE session_id = ?")) {
            statement.setObject(1, session);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != expectedSize) {
                    throw new SQLException("History changed since it was loaded");
                }
            }
        }
    }

    private static void insertMessages(Connection connection, UUID session, int position,
                                       List<Message> messages) throws SQLException {
        try (var insert = connection.prepareStatement(
                "INSERT INTO messages (session_id, position, kind, payload) VALUES (?, ?, ?, ?::json)")) {
            int nextPosition = position;
            for (var message : messages) {
                insert.setObject(1, session);
                insert.setInt(2, nextPosition++);
                insert.setString(3, MessageType.fromMessage(message).databaseValue());
                insert.setString(4, JSON.toJson(message));
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static Message decode(String kind, String payload) throws SQLException {
        try {
            var type = MessageType.fromDatabase(kind);
            return Objects.requireNonNull(JSON.fromJson(payload, type.javaType()), "Stored message");
        } catch (RuntimeException invalid) {
            throw new SQLException("Invalid stored message", invalid);
        }
    }
}
