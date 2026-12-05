package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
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
    private final long pollMillis;
    private final Map<UUID, CompletableFuture<String>> waiting = new HashMap<>();
    private final Object signal = new Object();
    private final Thread worker;
    private boolean closing;

    TaskWorker(TaskStore store, Handler handler, Duration pollInterval) {
        this.store = store;
        this.handler = handler;
        pollMillis = pollInterval.toMillis();
        worker = Thread.ofPlatform().name("burmalda-tasks").unstarted(this::run);
    }

    void start() { worker.start(); }

    CompletionStage<String> submit(UUID session, Channel channel, Message.User message) {
        synchronized (signal) {
            if (closing) return CompletableFuture.failedFuture(new RejectedExecutionException("Task worker stopped"));
            var task = new Task(UUID.randomUUID(), session, channel, message);
            var future = new CompletableFuture<String>();
            waiting.put(task.id(), future);
            try {
                store.enqueue(task);
            } catch (SQLException | RuntimeException failure) {
                waiting.remove(task.id());
                return CompletableFuture.failedFuture(failure);
            }
            signal.notifyAll();
            return future;
        }
    }

    private void run() {
        try {
            while (!isClosing()) {
                var next = store.claimNext();
                if (next.isPresent()) execute(next.get());
                else synchronized (signal) {
                    if (!closing) signal.wait(pollMillis);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (SQLException | RuntimeException ignored) {
            System.getLogger(TaskWorker.class.getName()).log(System.Logger.Level.ERROR,
                    "Task worker stopped; accepted tasks remain in the database");
        } finally {
            stopWaiting();
            try { store.close(); } catch (SQLException ignored) {
                System.getLogger(TaskWorker.class.getName()).log(System.Logger.Level.ERROR, "Cannot close task store");
            }
        }
    }

    private void execute(Task task) throws SQLException, InterruptedException {
        String answer = null;
        Exception error = null;
        try {
            answer = handler.execute(task);
        } catch (IOException | SQLException | RuntimeException failure) {
            error = failure;
            store.fail(task);
        }
        final CompletableFuture<String> future;
        synchronized (signal) { future = waiting.remove(task.id()); }
        if (future != null) {
            if (error == null) future.complete(answer);
            else future.completeExceptionally(error);
        }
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
