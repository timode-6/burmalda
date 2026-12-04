package dev.burmalda.contract;

import java.util.Objects;

/** Keep the gateway's function arguments verbatim until the tool validates them. */
public record ToolCall(String id, String name, String argumentsJson) {
    public ToolCall {
        requireId(id);
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Missing tool name");
        Objects.requireNonNull(argumentsJson);
    }

    static void requireId(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Missing tool call ID");
    }

    public Message.ToolResult result(boolean success, String content) {
        return new Message.ToolResult(id, success, content);
    }
}
