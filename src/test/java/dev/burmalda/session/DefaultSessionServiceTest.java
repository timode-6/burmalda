package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.engine.AgentLoop;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DefaultSessionServiceTest {
    @Test
    void shutdownFinishesTheActiveTurnAndLeavesQueuedWorkForTheNextStart() throws Exception {
        var store = new MemoryStore();
        var tasks = new InMemoryTaskStore(store);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        ModelGateway gateway = (instructions, history, tools) -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test model timed out");
            return reply("first completed");
        };
        var loop = new AgentLoop(gateway, (id, call) -> call.result(false, "No tools"), 0);
        CompletionStage<String> queued;
        try (var service = new DefaultSessionService(store, tasks, loop, "", List.of(), Duration.ofMillis(10))) {
            try {
                var active = service.submit(service.activeSession(), Channel.CLI, new Message.User("first"));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                queued = service.submit(service.activeSession(), Channel.TELEGRAM, new Message.User("second"));
                // Closing from a completion callback must not deadlock the worker on itself.
                var closed = active.thenRun(service::close);
                release.countDown();
                closed.toCompletableFuture().get(5, TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
        assertThrows(CompletionException.class, () -> queued.toCompletableFuture().join());
        assertEquals(2, store.messages.size());

        var resumedLoop = new AgentLoop((instructions, history, tools) -> reply("reply-" + history.size()),
                (id, call) -> call.result(false, "No tools"), 0);
        try (var resumed = new DefaultSessionService(store, tasks, resumedLoop, "", List.of(), Duration.ofMillis(10))) {
            assertEquals("reply-5", resumed.submit(resumed.activeSession(), Channel.CLI,
                    new Message.User("third")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(new Message.User("second"), store.messages.get(2));
        }
    }

    @Test
    void serializesBothChannelsIncludingHistoryLoadAndSave() throws Exception {
        var store = new MemoryStore();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        ModelGateway gateway = (instructions, history, tools) -> {
            if (history.size() == 1) {
                entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test model timed out");
            }
            return reply("reply-" + history.size());
        };
        try (var service = service(store, gateway)) {
            try {
                var first = service.submit(service.activeSession(), Channel.CLI, new Message.User("first"));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var second = service.submit(service.activeSession(), Channel.TELEGRAM, new Message.User("second"));
                release.countDown();
                assertEquals("reply-1", first.toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals("reply-3", second.toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(List.of(new Message.User("first"), reply("reply-1").message(),
                        new Message.User("second"), reply("reply-3").message()), store.messages);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void modelFailureDoesNotSaveAPartialTurnOrStopTheQueue() throws Exception {
        var store = new MemoryStore();
        var attempts = new AtomicInteger();
        try (var service = service(store, (instructions, history, tools) -> {
            if (attempts.getAndIncrement() == 0) throw new IOException("Model unavailable");
            return reply("recovered");
        })) {
            var failure = assertThrows(CompletionException.class, () -> service.submit(service.activeSession(),
                    Channel.CLI, new Message.User("failed")).toCompletableFuture().join());
            assertInstanceOf(IOException.class, failure.getCause());
            assertTrue(store.messages.isEmpty());
            assertEquals("recovered", service.submit(service.activeSession(), Channel.TELEGRAM,
                    new Message.User("retry")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(List.of(new Message.User("retry"), reply("recovered").message()), store.messages);
        }
    }

    @Test
    void rejectsAnotherSessionAndRequestsAfterShutdown() throws Exception {
        var store = new MemoryStore();
        var service = service(store, (instructions, history, tools) -> reply("unused"));
        try (service) {
            var failure = assertThrows(CompletionException.class, () -> service.submit(UUID.randomUUID(),
                Channel.CLI, new Message.User("foreign")).toCompletableFuture().join());
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertTrue(store.messages.isEmpty());
        }
        var closed = assertThrows(CompletionException.class, () -> service.submit(service.activeSession(),
                Channel.CLI, new Message.User("closed")).toCompletableFuture().join());
        assertInstanceOf(RejectedExecutionException.class, closed.getCause());
    }

    private static DefaultSessionService service(SessionStore store, ModelGateway gateway) throws SQLException {
        var loop = new AgentLoop(gateway, (session, call) -> call.result(false, "No tools"), 0);
        return new DefaultSessionService(store, new InMemoryTaskStore(store), loop, "", List.of(), Duration.ofMillis(10));
    }

    private static ModelGateway.Reply reply(String text) {
        return new ModelGateway.Reply(new Message.Assistant(text, List.of()), 1, 1);
    }

    private static final class MemoryStore implements SessionStore {
        private final UUID session = UUID.randomUUID();
        private final List<Message> messages = new ArrayList<>();
        @Override public UUID getOrCreateActiveSession() { return session; }
        @Override public List<Message> loadHistory(UUID id) { return List.copyOf(messages); }
        @Override public void appendMessages(UUID id, int expectedSize, List<Message> additions) throws SQLException {
            if (!session.equals(id) || messages.size() != expectedSize) throw new SQLException("Stale history");
            messages.addAll(additions);
        }
    }
}
