package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.observability.Telemetry;
import dev.burmalda.observability.EventLog;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;

/** Runs persisted tasks sequentially. Futures only connect live callers to their saved tasks. */
final class TaskWorker implements AutoCloseable {
    @FunctionalInterface interface Handler {
        String execute(Task task) throws IOException, SQLException, InterruptedException;
    }

    private final TaskStore store;
    private final Handler handler;
    private final Telemetry telemetry;
    private final UUID sessionId;
    private final long pollMillis;
    private final Map<UUID, CompletableFuture<String>> waiting = new HashMap<>();
    private final Object signal = new Object();
    private final Thread worker;
    private boolean closing;

    TaskWorker(TaskStore store, Handler handler, Duration pollInterval, Telemetry telemetry, UUID sessionId) {
        this.store = store;
        this.handler = handler;
        this.telemetry = telemetry;
        this.sessionId = sessionId;
        pollMillis = pollInterval.toMillis();
        worker = Thread.ofPlatform().name("burmalda-tasks").unstarted(this::run);
    }

    void start() { worker.start(); }

    CompletionStage<String> submit(UUID session, Channel channel, Message.User message) {
        synchronized (signal) {
            if (closing) return CompletableFuture.failedFuture(new RejectedExecutionException("Task worker stopped"));
            var id = UUID.randomUUID();
            var future = new CompletableFuture<String>();
            waiting.put(id, future);
            try (var accepted = telemetry.operation("task.accept", Map.of("task_id", id, "session_id", session, "channel", channel.name()))) {
                var task = new Task(id, session, channel, message, Telemetry.currentParent(), Instant.now());
                try { store.enqueue(task); }
                catch (SQLException | RuntimeException failure) { accepted.failed(failure); throw failure; }
            } catch (SQLException | RuntimeException failure) {
                waiting.remove(id);
                telemetry.event(EventLog.Level.ERROR, "task.accept.failed", Map.of("task_id", id, "error_type", failure.getClass().getSimpleName()));
                return CompletableFuture.failedFuture(failure);
            }
            signal.notifyAll();
            return future;
        }
    }

    private void run() {
        try {
            while (!isClosing()) {
                try {
                    var next = store.claimNext();
                    if (next.isPresent()) execute(next.get());
                    else synchronized (signal) {
                        if (!closing) signal.wait(pollMillis);
                    }
                } catch (SQLException failure) {
                    telemetry.event(EventLog.Level.WARN, "worker.database.unavailable",
                            Map.of("error_type", failure.getClass().getSimpleName()));
                    recover();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException failure) {
            telemetry.event(EventLog.Level.ERROR, "worker.stopped", Map.of("error_type", failure.getClass().getSimpleName()));
        } finally {
            stopWaiting();
            try { store.close(); } catch (SQLException ignored) {
                telemetry.event(EventLog.Level.ERROR, "worker.close.failed", Map.of());
            }
        }
    }

    private void recover() throws InterruptedException {
        try { store.close(); }
        catch (SQLException failure) {
            telemetry.event(EventLog.Level.WARN, "worker.close.failed", Map.of("error_type", failure.getClass().getSimpleName()));
        }
        while (!isClosing()) {
            synchronized (signal) { if (!closing) signal.wait(Math.max(1000, pollMillis)); }
            if (isClosing()) return;
            try {
                var interrupted = store.start(sessionId);
                for (var id : interrupted) {
                    failWaiting(id, new SQLException("Task interrupted during database recovery; check saved state before retrying"));
                }
                telemetry.event(EventLog.Level.INFO, "worker.database.recovered", Map.of("session_id", sessionId));
                return;
            } catch (SQLException failure) {
                telemetry.event(EventLog.Level.WARN, "worker.database.retry", Map.of("error_type", failure.getClass().getSimpleName()));
            }
        }
    }

    private void execute(Task task) throws SQLException, InterruptedException {
        var metadata = Map.<String, Object>of("task_id", task.id(), "session_id", task.sessionId(), "channel", task.channel().name());
        try (var operation = telemetry.resume("task.execute", task.traceParent(), metadata)) {
            operation.attribute("queue_wait_ms", Math.max(0, Duration.between(task.createdAt(), Instant.now()).toMillis()));
            try {
                String answer = handler.execute(task);
                final CompletableFuture<String> future;
                synchronized (signal) { future = waiting.remove(task.id()); }
                if (future != null) future.complete(answer);
            } catch (IOException | SQLException | RuntimeException failure) {
                operation.failed(failure);
                try { store.fail(task); }
                finally { failWaiting(task.id(), failure); }
            } catch (InterruptedException failure) {
                operation.failed(failure);
                failWaiting(task.id(), failure);
                throw failure;
            }
        }
    }

    private void failWaiting(UUID id, Exception failure) {
        final CompletableFuture<String> future;
        synchronized (signal) { future = waiting.remove(id); }
        if (future != null) future.completeExceptionally(failure);
    }

    private boolean isClosing() {
        synchronized (signal) { return closing; }
    }

    private void stopWaiting() {
        final Map<UUID, CompletableFuture<String>> remaining;
        synchronized (signal) {
            closing = true;
            remaining = Map.copyOf(waiting);
            waiting.clear();
        }
        remaining.values().forEach(future -> future.completeExceptionally(
                new RejectedExecutionException("Task worker stopped; check persisted task state")));
    }

    @Override public void close() {
        synchronized (signal) {
            closing = true;
            signal.notifyAll();
        }
        // Finish the active turn; leave tasks not yet claimed in PostgreSQL for the next startup.
        if (Thread.currentThread() == worker) return;
        boolean interrupted = false;
        while (worker.isAlive()) {
            try { worker.join(); } catch (InterruptedException ignored) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
