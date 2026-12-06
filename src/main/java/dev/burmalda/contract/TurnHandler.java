package dev.burmalda.contract;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Processes one owner input inside the shared, serialized task queue. */
@FunctionalInterface
public interface TurnHandler {
    record Turn(UUID taskId, UUID sessionId, Instant receivedAt) {}
    List<Message> run(Turn turn, String instructions, List<Message> history, List<ModelGateway.ToolDefinition> tools)
            throws IOException, InterruptedException;
}
