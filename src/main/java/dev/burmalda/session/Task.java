package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import java.util.UUID;
import java.util.Objects;

/** One accepted conversation turn. Status names are shared with the SQL constraint. */
public record Task(UUID id, UUID sessionId, Channel channel, Message.User message) {
    public Task {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(message, "message");
    }

    public enum Status { PENDING, RUNNING, SUCCEEDED, FAILED, INTERRUPTED }
}
