package dev.burmalda.session;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import java.util.UUID;
import java.util.Objects;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** One accepted conversation turn. Status names are shared with the SQL constraint. */
public record Task(UUID id, UUID sessionId, Channel channel, Message.User message, String traceParent, Instant createdAt) {
    public Task(UUID id, UUID sessionId, Channel channel, Message.User message) {
        this(id, sessionId, channel, message, "", Instant.now());
    }

    public Task {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(traceParent, "traceParent");
        createdAt = Objects.requireNonNull(createdAt, "createdAt").truncatedTo(ChronoUnit.MICROS);
    }

    public enum Status { PENDING, RUNNING, SUCCEEDED, FAILED, INTERRUPTED }
}
