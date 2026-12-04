package dev.burmalda.contract;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Offline compatibility example for engine and platform implementers. */
public final class ContractExample {
    public static void main(String[] args) throws Exception {
        var call = new ToolCall("call-42", "list_files", "{}");
        var tools = List.of(new ModelGateway.ToolDefinition("list_files", "List files", "{\"type\":\"object\"}"));
        ModelGateway gateway = (instructions, history, available) -> {
            if (history.size() == 1) {
                return new ModelGateway.Reply(new Message.Assistant(null, List.of(call)), 10, 4);
            }
            if (!(history.getLast() instanceof Message.ToolResult result)
                    || !result.callId().equals(call.id()) || !result.success()) {
                throw new AssertionError("Expected the matching tool result");
            }
            return new ModelGateway.Reply(new Message.Assistant(result.content(), List.of()), 20, 3);
        };
        SandboxExecutor executor = (session, request) -> request.result(true, "README.md");
        var history = new ArrayList<Message>();
        history.add(new Message.User("What files are here?"));
        var first = gateway.complete("", history, tools).message();
        history.add(first);
        history.add(executor.execute(UUID.randomUUID(), first.calls().getFirst()));
        var last = gateway.complete("", history, tools).message();
        if (!last.calls().isEmpty() || !"README.md".equals(last.text())) {
            throw new AssertionError("Expected a final answer with the listed file");
        }
        var failure = call.result(false, "Sandbox unavailable");
        if (failure.success() || !call.id().equals(failure.callId())) {
            throw new AssertionError("Execution failures must retain the call ID");
        }
    }
}
