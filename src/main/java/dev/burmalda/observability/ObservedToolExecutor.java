package dev.burmalda.observability;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.ToolExecutor;
import java.util.UUID;

public record ObservedToolExecutor(ToolExecutor delegate, Telemetry telemetry) implements ToolExecutor {
    @Override public Message.ToolResult execute(UUID session, ToolCall call) throws InterruptedException {
        try (var operation = telemetry.operation("tool.execute")) {
            operation.attribute("tool", call.name());
            try {
                var result = delegate.execute(session, call);
                if (!result.success()) operation.failed(null);
                return result;
            } catch (InterruptedException | RuntimeException failure) {
                operation.failed(failure);
                throw failure;
            }
        }
    }
}
