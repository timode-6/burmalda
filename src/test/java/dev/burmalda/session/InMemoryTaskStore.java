package dev.burmalda.session;

import dev.burmalda.contract.Message;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Deterministic fake queue for service/adapter tests; production always uses PostgreSQL. */
public final class InMemoryTaskStore implements TaskStore {
    private final SessionStore sessions;
    private final ArrayDeque<Task> pending = new ArrayDeque<>();

    public InMemoryTaskStore(SessionStore sessions) { this.sessions = sessions; }
    @Override public List<UUID> start(UUID session) { return List.of(); }
    @Override public synchronized void enqueue(Task task) { pending.addLast(task); }
    @Override public synchronized Optional<Task> claimNext() { return Optional.ofNullable(pending.pollFirst()); }
    @Override public void complete(Task task, int expectedSize, List<Message> messages) throws SQLException {
        sessions.appendMessages(task.sessionId(), expectedSize, messages);
    }
    @Override public void fail(Task task) { /* Failed turns append no history; this fake stores no statuses. */ }
    @Override public void close() { /* In-memory storage owns no external resources. */ }
}
