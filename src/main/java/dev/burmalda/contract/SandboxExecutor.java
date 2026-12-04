package dev.burmalda.contract;

import java.util.UUID;

/** Execute in the session workspace. Return call.result(false, detail) on execution failure. */
public interface SandboxExecutor {
    Message.ToolResult execute(UUID sessionId, ToolCall call) throws InterruptedException;
}
