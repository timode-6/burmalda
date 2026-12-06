package dev.burmalda.session;

import dev.burmalda.config.ApplicationEnvironment;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.engine.AgentLoop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL, fake model, isolated schema; never modifies the owner's conversation. */
@EnabledIfEnvironmentVariable(named = "BURMALDA_DB_TESTS", matches = "true")
class PostgresSessionStoreTest {
    @Test
    void restoresTheConversationAndRollsBackFailedAppends() throws Exception {
        var env = ApplicationEnvironment.load();
        String baseUrl = env.getOrDefault("BURMALDA_DB_URL", "jdbc:postgresql://127.0.0.1:5432/burmalda");
        String user = env.getOrDefault("BURMALDA_DB_USER", "burmalda");
        String password = env.get("BURMALDA_DB_PASSWORD");
        String schema = "test_session_" + UUID.randomUUID().toString().replace("-", "");
        String url = baseUrl + (baseUrl.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        try (var connection = DriverManager.getConnection(baseUrl, user, password);
             var ddl = connection.createStatement()) {
            ddl.execute("CREATE SCHEMA " + schema);
            try {
                String setup = Files.readString(Path.of("infra/create-app-db.sql"));
                ddl.execute(setup.substring(setup.indexOf("CREATE TABLE IF NOT EXISTS"), setup.indexOf("COMMIT;"))
                        .replace("public.", schema + "."));
                var store = new PostgresSessionStore(url, user, password);
                UUID session = store.getOrCreateActiveSession();
                var call = new ToolCall("test-call", "noop", " { \"value\": 1 } ");
                List<Message> original = List.of(new Message.User("first"),
                        new Message.Assistant(null, List.of(call)), call.result(true, "бурмалда\u0000\nresult"),
                        new Message.Assistant("done", List.of()));
                store.appendMessages(session, 0, original);
                assertEquals(original, store.loadHistory(session));

                var restarted = new PostgresSessionStore(url, user, password);
                assertEquals(session, restarted.getOrCreateActiveSession());
                ModelGateway gateway = (instructions, history, tools) -> {
                    assertEquals(original, history.subList(0, original.size()));
                    return new ModelGateway.Reply(new Message.Assistant("continued", List.of()), 1, 1);
                };
                var loop = new AgentLoop(gateway, (id, request) -> request.result(false, "No tools"), 0);
                try (var service = new DefaultSessionService(restarted, new PostgresTaskStore(restarted),
                        loop, "", List.of(), Duration.ofMillis(10))) {
                    assertEquals(session, service.activeSession());
                    assertEquals("continued", service.submit(session, Channel.TELEGRAM,
                            new Message.User("second")).toCompletableFuture().get(5, TimeUnit.SECONDS));
                }
                var completed = restarted.loadHistory(session);
                assertEquals(6, completed.size());
                assertThrows(SQLException.class, () -> restarted.appendMessages(session, 0, List.of(new Message.User("stale"))));
                assertEquals(completed, restarted.loadHistory(session));

                ddl.execute("ALTER TABLE " + schema + ".messages ADD CONSTRAINT reject_fixture "
                        + "CHECK (payload::text NOT LIKE '%reject-fixture%')");
                assertThrows(SQLException.class, () -> restarted.appendMessages(session, completed.size(),
                        List.of(new Message.User("first batch row"), new Message.User("reject-fixture"))));
                assertEquals(completed, restarted.loadHistory(session));
            } finally {
                // Schema names contain only this fixed prefix and a generated UUID.
                ddl.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }
}
