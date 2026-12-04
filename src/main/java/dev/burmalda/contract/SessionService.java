package dev.burmalda.contract;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Both channel adapters authenticate the configured owner before invoking this service. */
public interface SessionService {
    enum Channel { CLI, TELEGRAM }

    /** Resume the owner's active session, creating it atomically on first contact. */
    UUID activeSession();

    /** Serialize turns per session. Completion returns the final user-visible reply. */
    CompletionStage<String> submit(UUID sessionId, Channel channel, Message.User message);
}
