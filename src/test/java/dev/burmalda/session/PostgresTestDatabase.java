package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.config.ApplicationEnvironment;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.engine.AgentLoop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.List;

/** Shared isolated PostgreSQL fixture; all names derive from a generated UUID. */
final class PostgresTestDatabase implements AutoCloseable {
    final String schema = "test_queue_" + UUID.randomUUID().toString().replace("-", "");
    final Connection connection;
    final PostgresSessionStore sessions;
    final UUID session;

    PostgresTestDatabase() throws Exception {
        var env = ApplicationEnvironment.load();
        String base = env.getOrDefault("BURMALDA_DB_URL", "jdbc:postgresql://127.0.0.1:5432/burmalda");
        String user = env.getOrDefault("BURMALDA_DB_USER", "burmalda");
        String password = env.get("BURMALDA_DB_PASSWORD");
        connection = DriverManager.getConnection(base, user, password);
        try (var ddl = connection.createStatement()) { ddl.execute("CREATE SCHEMA " + schema); }
        applySchema();
        try (var ddl = connection.createStatement()) { ddl.execute("SET search_path TO " + schema); }
        String url = base + (base.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        sessions = new PostgresSessionStore(url, user, password);
        session = sessions.getOrCreateActiveSession();
    }

    void applySchema() throws Exception {
        String setup = Files.readString(Path.of("infra/create-app-db.sql"));
        try (var ddl = connection.createStatement()) {
            ddl.execute(setup.substring(setup.indexOf("CREATE TABLE IF NOT EXISTS"), setup.indexOf("COMMIT;"))
                    .replace("public.", schema + "."));
        }
    }

    Task task(Channel channel, String text) { return new Task(UUID.randomUUID(), session, channel, new Message.User(text)); }

    DefaultSessionService service(ModelGateway gateway) throws SQLException {
        var loop = new AgentLoop(gateway, (id, call) -> call.result(false, "No tools"), 0);
        return new DefaultSessionService(sessions, new PostgresTaskStore(sessions), loop, "", List.of(), Duration.ofMillis(10));
    }

    Task.Status status(Task task) throws SQLException { return Task.Status.valueOf(column(task, "status")); }
    String result(Task task) throws SQLException { return new Gson().fromJson(column(task, "result"), String.class); }

    private String column(Task task, String name) throws SQLException {
        try (var query = connection.prepareStatement("SELECT status, result FROM tasks WHERE id = ?")) {
            query.setObject(1, task.id());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SQLException("Missing test task");
                return rows.getString(name);
            }
        }
    }

    @Override public void close() throws SQLException {
        try (var ddl = connection.createStatement()) { ddl.execute("DROP SCHEMA " + schema + " CASCADE"); }
        finally { connection.close(); }
    }
}
