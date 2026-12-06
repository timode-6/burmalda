package dev.burmalda.session;

import dev.burmalda.contract.Message;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable queue. One worker owns a session until close; enqueue may run on channel threads. */
public interface TaskStore extends AutoCloseable {
    /** Acquires ownership and returns abandoned task IDs, which must never be replayed. */
    List<UUID> start(UUID sessionId) throws SQLException;
    void enqueue(Task task) throws SQLException;
    Optional<Task> claimNext() throws SQLException;
    void complete(Task task, int expectedHistorySize, List<Message> messages) throws SQLException;
    void fail(Task task) throws SQLException;
    @Override void close() throws SQLException;
}
