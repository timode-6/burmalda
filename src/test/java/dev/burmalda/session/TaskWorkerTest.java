package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.observability.Telemetry;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskWorkerTest {
    @Test
    void interruptedCloserStillWaitsForTheActiveTurnAndKeepsItsInterruptFlag() throws Exception {
        var queue = new FaultQueue();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interruptRestored = new AtomicBoolean();
        try (var worker = worker(queue, task -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return "done";
        })) {
            worker.start();
            var answer = worker.submit(queue.session, Channel.CLI, new Message.User("active")).toCompletableFuture();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var closer = Thread.ofPlatform().start(() -> {
                Thread.currentThread().interrupt();
                worker.close();
                interruptRestored.set(Thread.currentThread().isInterrupted());
            });
            try {
                assertTrue(closer.isAlive());
                release.countDown();
                closer.join(3000);
                assertFalse(closer.isAlive());
                assertTrue(interruptRestored.get());
                assertEquals("done", answer.get(3, TimeUnit.SECONDS));
            } finally { release.countDown(); closer.join(3000); }
        }
    }

    @Test
    void reconnectsAfterRepeatedDatabaseFailuresAndPreservesWaitingCallersAndOrder() throws Exception {
        var queue = new FaultQueue();
        queue.failRead = true;
        queue.unavailableStarts = 1;
        var executed = new ArrayList<String>();
        try (var worker = worker(queue, task -> { executed.add(task.message().text()); return task.message().text(); })) {
            var first = worker.submit(queue.session, Channel.CLI, new Message.User("first")).toCompletableFuture();
            var second = worker.submit(queue.session, Channel.TELEGRAM, new Message.User("second")).toCompletableFuture();
            worker.start();
            assertEquals("first", first.get(5, TimeUnit.SECONDS));
            assertEquals("second", second.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("first", "second"), executed);
            assertEquals(3, queue.starts);
        }
    }

    @Test
    void lostClaimAcknowledgementInterruptsTheUnknownTaskWithoutReplayingIt() throws Exception {
        var queue = new FaultQueue();
        queue.loseClaim = true;
        var executed = new ArrayList<String>();
        try (var worker = worker(queue, task -> { executed.add(task.message().text()); return "ok"; })) {
            var unknown = worker.submit(queue.session, Channel.CLI, new Message.User("unknown")).toCompletableFuture();
            var pending = worker.submit(queue.session, Channel.TELEGRAM, new Message.User("pending")).toCompletableFuture();
            worker.start();
            assertInstanceOf(SQLException.class, assertThrows(ExecutionException.class,
                    () -> unknown.get(5, TimeUnit.SECONDS)).getCause());
            assertEquals("ok", pending.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("pending"), executed);
        }
    }

    @Test
    void failureWhileSavingTheTaskOutcomeDoesNotReplayItsHandlerOrLosePendingWork() throws Exception {
        var queue = new FaultQueue();
        queue.failOutcome = true;
        var executed = new ArrayList<String>();
        try (var worker = worker(queue, task -> {
            executed.add(task.message().text());
            if (task.message().text().equals("active")) throw new IOException("Synthetic model failure");
            return "ok";
        })) {
            var active = worker.submit(queue.session, Channel.CLI, new Message.User("active")).toCompletableFuture();
            var pending = worker.submit(queue.session, Channel.TELEGRAM, new Message.User("pending")).toCompletableFuture();
            worker.start();
            assertThrows(ExecutionException.class, () -> active.get(5, TimeUnit.SECONDS));
            assertEquals("ok", pending.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("active", "pending"), executed);
        }
    }

    @Test
    void shutdownStopsDatabaseRetriesAndLeavesPendingWorkSaved() throws Exception {
        var queue = new FaultQueue();
        queue.failRead = true;
        queue.unavailableStarts = Integer.MAX_VALUE;
        try (var worker = worker(queue, task -> { fail("Must not execute while offline"); return ""; })) {
            var pending = worker.submit(queue.session, Channel.CLI, new Message.User("pending")).toCompletableFuture();
            worker.start();
            assertTrue(queue.retryAttempted.await(5, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(2), worker::close);
            assertTrue(pending.isCompletedExceptionally());
            assertEquals(1, queue.pending.size());
        }
    }

    private static TaskWorker worker(FaultQueue queue, TaskWorker.Handler handler) throws SQLException {
        queue.start(queue.session);
        return new TaskWorker(queue, handler, Duration.ofMillis(10), Telemetry.noop(), queue.session);
    }

    /** Simulates both ordinary outages and SQL success followed by a lost network acknowledgement. */
    private static final class FaultQueue implements TaskStore {
        final UUID session = UUID.randomUUID();
        final ArrayDeque<Task> pending = new ArrayDeque<>();
        final HashSet<UUID> running = new HashSet<>();
        final CountDownLatch retryAttempted = new CountDownLatch(1);
        boolean failRead;
        boolean loseClaim;
        boolean failOutcome;
        int unavailableStarts;
        int starts;

        @Override public synchronized List<UUID> start(UUID id) throws SQLException {
            if (++starts > 1 && unavailableStarts-- > 0) {
                retryAttempted.countDown();
                throw new SQLException("Synthetic unavailable database");
            }
            var abandoned = List.copyOf(running);
            running.clear();
            return abandoned;
        }
        @Override public synchronized void enqueue(Task task) { pending.addLast(task); }
        @Override public synchronized Optional<Task> claimNext() throws SQLException {
            if (failRead) { failRead = false; throw new SQLException("Synthetic read failure"); }
            var task = pending.pollFirst();
            if (task == null) return Optional.empty();
            running.add(task.id());
            if (loseClaim) { loseClaim = false; throw new SQLException("Synthetic lost acknowledgement"); }
            return Optional.of(task);
        }
        @Override public void complete(Task task, int expectedSize, List<Message> messages) { throw new AssertionError("Unused by this handler"); }
        @Override public synchronized void fail(Task task) throws SQLException {
            if (failOutcome) { failOutcome = false; throw new SQLException("Synthetic write failure"); }
            running.remove(task.id());
        }
        @Override public void close() { /* Retain saved tasks across simulated database reconnects. */ }
    }
}
