package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService;
import dev.burmalda.engine.AgentLoop;
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Both channels enqueue complete turns through this single service instance. */
public final class DefaultSessionService implements SessionService, AutoCloseable {
    private final SessionStore store;
    private final AgentLoop loop;
    private final String instructions;
    private final List<ModelGateway.ToolDefinition> tools;
    private final UUID activeSessionId;
    private final ExecutorService queue;

    public DefaultSessionService(SessionStore store, AgentLoop loop, String instructions,
                                 List<ModelGateway.ToolDefinition> tools) throws SQLException {

        this.store = Objects.requireNonNull(store, "store");
        this.loop = Objects.requireNonNull(loop, "loop");
        this.instructions = Objects.requireNonNull(instructions, "instructions");
        this.tools = List.copyOf(tools);

        activeSessionId = store.getOrCreateActiveSession();
        queue = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("burmalda-session").factory());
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

        try {
            return CompletableFuture.supplyAsync(() -> processMessage(message), queue);
        } catch (RejectedExecutionException closed) {
            return CompletableFuture.failedFuture(closed);
        }
    }

    private String processMessage(Message.User message) {
        try {
            var history = new ArrayList<>(store.loadHistory(activeSessionId));
            int previousSize = history.size();
            history.add(message);

            var completed = loop.run(activeSessionId, instructions, history, tools);
            store.appendMessages(activeSessionId, previousSize, completed.subList(previousSize, completed.size()));
            return ((Message.Assistant) completed.getLast()).text();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CompletionException(interrupted);
        } catch (IOException | SQLException failure) {
            throw new CompletionException(failure);
        }
    }

    @Override public void close() {
        queue.close();
    }
}
