package dev.burmalda.contract;

import java.util.List;
import java.util.Objects;

/** Ordered conversation history shared by the gateway and the session store. */
public sealed interface Message {
    record User(String text) implements Message {
        public User { Objects.requireNonNull(text); }
    }

    /** Tool-only replies may omit text. Preserve every call in model order. */
    record Assistant(String text, List<ToolCall> calls) implements Message {
        public Assistant {
            calls = List.copyOf(calls);
            if ((text == null || text.isBlank()) && calls.isEmpty()) {
                throw new IllegalArgumentException("Expected assistant text or a tool call");
            }
        }
    }

    record ToolResult(String callId, boolean success, String content) implements Message {
        public ToolResult {
            ToolCall.requireId(callId);
            Objects.requireNonNull(content);
        }
    }
}
