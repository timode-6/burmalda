package dev.burmalda.engine;

import dev.burmalda.contract.*;
import java.io.IOException;
import java.util.*;

public record AgentLoop(
        ModelGateway gateway,
        ToolExecutor executor,
        int maxToolRounds,
        ContextWindow context
) implements TurnHandler {
    @Override public List<Message> run(Turn turn, String instructions, List<Message> history,
                                       List<ModelGateway.ToolDefinition> tools) throws IOException, InterruptedException {
        return run(turn.sessionId(), instructions, history, tools);
    }
    public AgentLoop(ModelGateway gateway, ToolExecutor executor, int maxToolRounds) {
        this(gateway, executor, maxToolRounds, ContextWindow.fromEnvironment());
    }
    
    public AgentLoop {
        Objects.requireNonNull(gateway);
        Objects.requireNonNull(context);
        Objects.requireNonNull(executor);
        if (maxToolRounds < 0) throw new IllegalArgumentException("Negative round limit");
    }

    /** Returns the completed history. The caller owns persistence and turn serialization. */
    public List<Message> run(UUID session, String instructions, List<Message> history,
                             List<ModelGateway.ToolDefinition> tools) throws IOException, InterruptedException {
        var messages = new ArrayList<>(history);
        var view = new ArrayList<>(history);
        var allowed = new HashSet<String>();
        tools.forEach(tool -> allowed.add(tool.name()));
        for (int round = 0; ; round++) {
            // After a tool round, a final text answer can use the space occupied by tool schemas.
            var offered = tools;
            if (round > 0) {
                int start = view.size() - 1;
                while (start > 0 && !(view.get(start) instanceof Message.User)) start--;
                var active = view.subList(start, view.size());
                if (ContextWindow.estimate(instructions, active, tools) > context.tokens() - context.outputReserve()) {
                    offered = List.of();
                }
            }
            view = new ArrayList<>(context.prepare(gateway, instructions, view, offered));
            var answer = gateway.complete(instructions, List.copyOf(view), offered, context.outputReserve()).message();
            view.add(answer);
            messages.add(answer);
            if (answer.calls().isEmpty()) return List.copyOf(messages);
            if (offered.isEmpty()) throw new IOException("Unexpected tool call with no tools offered");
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
                view.add(result);
            }
        }
    }
}
