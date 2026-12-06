package dev.burmalda.session;

import dev.burmalda.channel.TelegramStore.Update;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.observability.Telemetry;
import dev.burmalda.observability.EventLog;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import java.util.Map;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL with isolated schemas and fake models, never the owner's queue/history. */
@EnabledIfEnvironmentVariable(named = "BURMALDA_DB_TESTS", matches = "true")
class PostgresTaskStoreTest {
    @Test
    void persistsTracingFromTelegramAcceptanceThroughQueueRestartToSavedDelivery() throws Exception {
        try (var db = new PostgresTestDatabase(); var provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(InMemorySpanExporter.create())).build();
             var telemetry = new Telemetry(provider.get("test"), EventLog.disabled())) {
            var inbox = new PostgresTelegramStore(db.sessions, telemetry);
            inbox.accept(new Update(123, 456, 1), db.session, new Message.User("synthetic trace fixture"));
            String completedParent;
            try (var restarted = new PostgresTaskStore(db.sessions)) {
                restarted.start(db.session);
                var task = restarted.claimNext().orElseThrow();
                assertFalse(task.traceParent().isBlank());
                var processing = telemetry.resume("task.execute", task.traceParent(), Map.of("task_id", task.id()));
                try (processing) {
                    completedParent = Telemetry.currentParent();
                    restarted.complete(task, 0, List.of(task.message(), reply("done").message()));
                }
            }
            var restoredDelivery = new PostgresTelegramStore(db.sessions).nextDelivery(123, 456).orElseThrow();
            assertEquals(completedParent, restoredDelivery.traceParent());
        }
    }

    @Test
    void telegramDeduplicatesInputAndRestoresDeliveryProgressAcrossStoreInstances() throws Exception {
        try (var db = new PostgresTestDatabase(); var tasks = new PostgresTaskStore(db.sessions)) {
            tasks.start(db.session);
            var inbox = new PostgresTelegramStore(db.sessions);
            var update = new Update(123, 5_000_000_123L, 10);
            inbox.accept(update, db.session, new Message.User("only once"));
            inbox.accept(update, db.session, new Message.User("duplicate"));
            assertEquals(11, inbox.offset(123));
            assertTrue(inbox.nextDelivery(123, update.ownerId()).isEmpty());
            var task = tasks.claimNext().orElseThrow();
            assertEquals(new Message.User("only once"), task.message());
            assertTrue(tasks.claimNext().isEmpty());
            tasks.complete(task, 0, List.of(task.message(), reply("готово\u0000😀").message()));

            var restarted = new PostgresTelegramStore(db.sessions);
            var ready = restarted.nextDelivery(123, update.ownerId()).orElseThrow();
            assertEquals("готово\u0000😀", ready.text());
            assertEquals(Task.Status.SUCCEEDED, ready.status());
            assertTrue(restarted.nextDelivery(124, update.ownerId()).isEmpty());
            assertTrue(restarted.nextDelivery(123, update.ownerId() + 1).isEmpty());
            restarted.sent(ready, 5, false);

            var restored = new PostgresTelegramStore(db.sessions).nextDelivery(123, update.ownerId()).orElseThrow();
            assertEquals(5, restored.sentChars());
            assertThrows(IllegalArgumentException.class, () -> restarted.sent(restored, 4, false));
            restarted.sent(restored, 9 + ready.text().length(), true);
            assertTrue(restarted.nextDelivery(123, update.ownerId()).isEmpty());
            restarted.accept(update, db.session, new Message.User("duplicate after delivery"));
            assertTrue(tasks.claimNext().isEmpty());
            assertEquals(2, db.sessions.loadHistory(db.session).size());
        }
    }

    @Test
    void telegramReceiptAndOffsetRollBackWhenEnqueueFails() throws Exception {
        try (var db = new PostgresTestDatabase(); var tasks = new PostgresTaskStore(db.sessions)) {
            tasks.start(db.session);
            var inbox = new PostgresTelegramStore(db.sessions);
            var update = new Update(123, 456, 10);
            assertThrows(SQLException.class, () -> inbox.accept(update, UUID.randomUUID(), new Message.User("bad session")));
            assertEquals(0, inbox.offset(123));
            assertTrue(tasks.claimNext().isEmpty());

            inbox.accept(update, db.session, new Message.User("retry succeeds"));
            assertEquals(11, inbox.offset(123));
            assertEquals(new Message.User("retry succeeds"), tasks.claimNext().orElseThrow().message());
        }
    }

    @Test
    void telegramPersistsLocalRepliesAndReportsAbandonedExecutionWithoutReplayingIt() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var inbox = new PostgresTelegramStore(db.sessions);
            var command = new Update(123, 456, 1);
            inbox.reply(command, "help");
            inbox.reply(command, "duplicate help");
            var ready = inbox.nextDelivery(123, 456).orElseThrow();
            assertEquals("help", ready.text());
            inbox.sent(ready, 13, true);
            try (var tasks = new PostgresTaskStore(db.sessions)) {
                tasks.start(db.session);
                assertTrue(tasks.claimNext().isEmpty());
                inbox.accept(new Update(123, 456, 2), db.session, new Message.User("interrupted"));
                assertTrue(tasks.claimNext().isPresent());
            }
            try (var restarted = new PostgresTaskStore(db.sessions)) {
                restarted.start(db.session);
                assertTrue(restarted.claimNext().isEmpty());
                var interrupted = inbox.nextDelivery(123, 456).orElseThrow();
                assertEquals(Task.Status.INTERRUPTED, interrupted.status());
                inbox.sent(interrupted, 1, true);
                inbox.accept(new Update(123, 456, 3), db.session, new Message.User("failed"));
                restarted.fail(restarted.claimNext().orElseThrow());
                assertEquals(Task.Status.FAILED, inbox.nextDelivery(123, 456).orElseThrow().status());
            }
        }
    }

    @Test
    void telegramExpiresAnIdleOffsetBeforeTheApiCanRestartUpdateNumbering() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var inbox = new PostgresTelegramStore(db.sessions);
            inbox.skip(123, 500);
            try (var age = db.connection.createStatement()) {
                age.execute("UPDATE telegram_offsets SET updated_at = CURRENT_TIMESTAMP - INTERVAL '7 days'");
            }
            assertEquals(0, inbox.offset(123));
            inbox.skip(123, 10);
            assertEquals(11, inbox.offset(123));
            assertEquals(0, inbox.offset(124));
        }
    }

    @Test
    void restoresPendingTasksInOrderAndDoesNotRunCompletedTasksAgain() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var first = db.task(Channel.CLI, "first\u0000");
            var second = db.task(Channel.TELEGRAM, "second");
            try (var beforeRestart = new PostgresTaskStore(db.sessions)) {
                beforeRestart.start(db.session);
                beforeRestart.enqueue(first);
                beforeRestart.enqueue(second);
            }
            var sizes = new ArrayList<Integer>();
            ModelGateway gateway = (instructions, history, tools) -> {
                sizes.add(history.size());
                return reply("answer-" + history.size() + "\u0000");
            };
            try (var service = db.service(gateway)) {
                assertEquals("answer-5\u0000", service.submit(db.session, Channel.CLI,
                        new Message.User("third")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
            assertEquals(List.of(1, 3, 5), sizes);
            var history = db.sessions.loadHistory(db.session);
            assertEquals(first.message(), history.getFirst());
            assertEquals(second.message(), history.get(2));
            assertEquals(Task.Status.SUCCEEDED, db.status(first));
            assertEquals(Task.Status.SUCCEEDED, db.status(second));
            assertEquals("answer-1\u0000", db.result(first));
            // A second restart must not replay any completed turn.
            try (var service = db.service((instructions, messages, tools) -> reply("fresh"))) {
                assertEquals("fresh", service.submit(db.session, Channel.TELEGRAM,
                        new Message.User("fourth")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            }
            assertEquals(8, db.sessions.loadHistory(db.session).size());
        }
    }

    @Test
    void rejectsAnotherWorkerAndMarksAbandonedExecutionWithoutReplayingIt() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var first = db.task(Channel.CLI, "external effects may have happened");
            var second = db.task(Channel.TELEGRAM, "still pending");
            try (var original = new PostgresTaskStore(db.sessions);
                 var competing = new PostgresTaskStore(db.sessions)) {
                original.start(db.session);
                original.enqueue(first);
                original.enqueue(second);
                assertEquals(first, original.claimNext().orElseThrow());
                assertThrows(SQLException.class, () -> competing.start(db.session));
                assertEquals(Task.Status.RUNNING, db.status(first));
            }
            try (var restarted = new PostgresTaskStore(db.sessions)) {
                assertEquals(List.of(first.id()), restarted.start(db.session));
                assertEquals(Task.Status.INTERRUPTED, db.status(first));
                restarted.close();
                assertEquals(List.of(first.id()), restarted.start(db.session));
                assertEquals(second, restarted.claimNext().orElseThrow());
                restarted.fail(second);
                assertEquals(Task.Status.FAILED, db.status(second));
                assertTrue(restarted.claimNext().isEmpty());
            }
            assertTrue(db.sessions.loadHistory(db.session).isEmpty());
        }
    }

    @Test
    void commitsHistoryAndCompletionAtomicallyAndRollsBackOnFailure() throws Exception {
        try (var db = new PostgresTestDatabase(); var tasks = new PostgresTaskStore(db.sessions)) {
            tasks.start(db.session);
            var task = db.task(Channel.CLI, "first");
            tasks.enqueue(task);
            assertThrows(SQLException.class, () -> tasks.enqueue(task));
            assertEquals(task, tasks.claimNext().orElseThrow());
            try (var ddl = db.connection.createStatement()) {
                ddl.execute("ALTER TABLE messages ADD CONSTRAINT reject_fixture "
                        + "CHECK (payload::text NOT LIKE '%reject-fixture%')");
            }
            assertThrows(SQLException.class, () -> tasks.complete(task, 0,
                    List.of(task.message(), reply("reject-fixture").message())));
            assertEquals(Task.Status.RUNNING, db.status(task));
            assertNull(db.result(task));
            assertTrue(db.sessions.loadHistory(db.session).isEmpty());

            tasks.complete(task, 0, List.of(task.message(), reply("done").message()));
            assertEquals(Task.Status.SUCCEEDED, db.status(task));
            assertEquals("done", db.result(task));
            assertEquals(2, db.sessions.loadHistory(db.session).size());
            assertThrows(SQLException.class, () -> tasks.complete(task, 2,
                    List.of(new Message.User("duplicate"), reply("duplicate").message())));
            assertEquals(2, db.sessions.loadHistory(db.session).size());
            assertTrue(tasks.claimNext().isEmpty());
        }
    }

    private static ModelGateway.Reply reply(String text) {
        return new ModelGateway.Reply(new Message.Assistant(text, List.of()), 1, 1);
    }

}
