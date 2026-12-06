package dev.burmalda.observability;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import java.io.IOException;
import java.util.List;

public record ObservedModelGateway(ModelGateway delegate, Telemetry telemetry, String model) implements ModelGateway {
    @Override public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools)
            throws IOException, InterruptedException {
        return observe(() -> delegate.complete(instructions, history, tools));
    }

    @Override public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools,
                                    int maxOutputTokens) throws IOException, InterruptedException {
        return observe(() -> delegate.complete(instructions, history, tools, maxOutputTokens));
    }

    @FunctionalInterface
    private interface ModelCall {
        Reply run() throws IOException, InterruptedException;
    }

    private Reply observe(ModelCall call) throws IOException, InterruptedException {
        try (var operation = telemetry.operation("model.complete")) {
            operation.attribute("model", model);
            try {
                var reply = call.run();
                operation.attribute("input_tokens", reply.inputTokens());
                operation.attribute("output_tokens", reply.outputTokens());
                return reply;
            } catch (IOException | InterruptedException | RuntimeException failure) {
                operation.failed(failure);
                throw failure;
            }
        }
    }
}
