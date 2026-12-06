package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService;
import dev.burmalda.contract.TurnHandler;
import dev.burmalda.observability.Telemetry;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Both channels enqueue complete turns through this single service instance. */
public final class DefaultSessionService implements SessionService, AutoCloseable {
    private final SessionStore store;
    private final TaskStore tasks;
    private final TurnHandler loop;
    private final String instructions;
    private final List<ModelGateway.ToolDefinition> tools;
    private final UUID activeSessionId;
    private final TaskWorker worker;
    private final Telemetry telemetry;

    public DefaultSessionService(SessionStore store, TaskStore tasks, TurnHandler loop, String instructions,
                                 List<ModelGateway.ToolDefinition> tools, Duration pollInterval) throws SQLException {
        this(store, tasks, loop, instructions, tools, pollInterval, Telemetry.noop());
    }

    public DefaultSessionService(SessionStore store, TaskStore tasks, TurnHandler loop, String instructions,
                                 List<ModelGateway.ToolDefinition> tools, Duration pollInterval, Telemetry telemetry) throws SQLException {

        this.store = Objects.requireNonNull(store, "store");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.loop = Objects.requireNonNull(loop, "loop");
        this.instructions = Objects.requireNonNull(instructions, "instructions");
        this.tools = List.copyOf(tools);
        this.telemetry = telemetry;

        if (pollInterval.toMillis() < 1) throw new IllegalArgumentException("Queue poll interval must be positive");

        activeSessionId = store.getOrCreateActiveSession();
        tasks.start(activeSessionId);
        worker = new TaskWorker(tasks, this::processTask, pollInterval, telemetry, activeSessionId);
        worker.start();
    }

    @Override public UUID activeSession() {
        return activeSessionId;
    }

    @Override
    public CompletionStage<String> submit(UUID sessionId, Channel channel, Message.User message) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(message, "message");

        if (!activeSessionId.equals(sessionId)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown active session"));
        }

        return worker.submit(sessionId, channel, message);
    }

    private String processTask(Task task) throws IOException, SQLException, InterruptedException {
        var history = new ArrayList<>(store.loadHistory(activeSessionId));
        int previousSize = history.size();
        history.add(task.message());

        var completed = loop.run(new TurnHandler.Turn(task.id(), activeSessionId, task.createdAt()), instructions, history, tools);
        try (var saved = telemetry.operation("history.commit")) {
            try { tasks.complete(task, previousSize, completed.subList(previousSize, completed.size())); }
            catch (SQLException | RuntimeException failure) { saved.failed(failure); throw failure; }
        }
        return ((Message.Assistant) completed.getLast()).text();
    }

    @Override public void close() {
        worker.close();
    }
}
