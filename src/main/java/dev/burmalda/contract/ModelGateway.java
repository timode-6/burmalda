package dev.burmalda.contract;

import java.io.IOException;
import java.util.List;

/** Production implementation sends history and function definitions to LiteLLM. */
public interface ModelGateway {
    record ToolDefinition(String name, String description, String parametersSchemaJson) {}
    record Reply(Message.Assistant message, int inputTokens, int outputTokens) {}

    Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools)
            throws IOException, InterruptedException;

    /** Fakes may ignore the cap. Production adapters transmit it to the proxy. */
    default Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools, int maxOutputTokens)
            throws IOException, InterruptedException {
        return complete(instructions, history, tools);
    }
}
