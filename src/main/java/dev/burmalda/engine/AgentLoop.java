package dev.burmalda.engine;

import dev.burmalda.contract.*;
import java.io.IOException;
import java.util.*;

public record AgentLoop(ModelGateway gateway, SandboxExecutor executor, int maxToolRounds) {
    public AgentLoop {
        Objects.requireNonNull(gateway);
        Objects.requireNonNull(executor);
        if (maxToolRounds < 0) throw new IllegalArgumentException("Negative round limit");
    }

    /** Returns the completed history. The caller owns persistence and turn serialization. */
    public List<Message> run(UUID session, String instructions, List<Message> history,
                             List<ModelGateway.ToolDefinition> tools) throws IOException, InterruptedException {
        var messages = new ArrayList<>(history);
        var allowed = new HashSet<String>();
        tools.forEach(tool -> allowed.add(tool.name()));
        for (int round = 0; ; round++) {
            var answer = gateway.complete(instructions, List.copyOf(messages), tools).message();
            messages.add(answer);
            if (answer.calls().isEmpty()) return List.copyOf(messages);
            if (round >= maxToolRounds) throw new IOException("Tool round limit reached");
            var ids = new HashSet<String>();
            for (var call : answer.calls()) {
                if (!ids.add(call.id())) throw new IOException("Duplicate tool call ID");
            }
            for (var call : answer.calls()) {
                var result = allowed.contains(call.name())
                        ? executor.execute(session, call) : call.result(false, "Unknown tool");
                if (!call.id().equals(result.callId())) throw new IOException("Mismatched tool result ID");
                messages.add(result);
            }
        }
    }
}
