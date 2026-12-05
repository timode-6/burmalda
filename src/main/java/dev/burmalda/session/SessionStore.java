package dev.burmalda.session;

import dev.burmalda.contract.Message;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Persistence boundary shared by both channels; positions are zero-based. */
public interface SessionStore {
    UUID getOrCreateActiveSession() throws SQLException;
    List<Message> loadHistory(UUID session) throws SQLException;
    void appendMessages(UUID session, int expectedSize, List<Message> messages) throws SQLException;
}
