package dev.burmalda.contract;

import java.util.UUID;

/** Execute an approved tool. Shell commands and generated code must delegate to SandboxExecutor. */
@FunctionalInterface
public interface ToolExecutor {
    Message.ToolResult execute(UUID sessionId, ToolCall call) throws InterruptedException;
}
