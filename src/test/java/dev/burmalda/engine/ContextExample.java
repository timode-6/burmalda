package dev.burmalda.engine;

import dev.burmalda.contract.*;
import java.io.IOException;
import java.util.*;

final class ContextExample {
    public static void main(String[] args) throws Exception {
        var policy = new ContextWindow(1100, 150);
        var original = new ArrayList<Message>();
        for (int i = 0; i < 12; i++) {
            var call = new ToolCall("id-" + i, "list", "{}");
            original.add(new Message.User("archive " + i + " Ж".repeat(28)));
            original.add(new Message.Assistant(null, List.of(call)));
            original.add(call.result(true, "file-" + i));
            original.add(new Message.Assistant("done", List.of()));
        }
        original.add(new Message.User("current question"));
        var snapshot = List.copyOf(original);
        var summaries = new int[1];
        var tool = new ModelGateway.ToolDefinition("list", "list files", "{}");
        var liveCall = new ToolCall("live", "list", "{}");
        ModelGateway gateway = (instructions, history, tools) -> {
            check(ContextWindow.estimate(instructions, history, tools) <= 950);
            for (int i = 0; i < history.size(); i++) {
                if (history.get(i) instanceof Message.Assistant a && !a.calls().isEmpty()) {
                    check(history.get(i + 1) instanceof Message.ToolResult r && r.callId().equals(a.calls().getFirst().id()));
                }
            }
            if (tools.isEmpty()) {
                check(history.getLast() instanceof Message.User prompt && prompt.text().contains("summary"));
                summaries[0]++;
                return new ModelGateway.Reply(new Message.Assistant("archived file facts", List.of()), 0, 0);
            }
            check(((Message.User) history.getFirst()).text().contains("archived file facts"));
            check(history.contains(snapshot.getLast()));
            var answer = history.getLast() instanceof Message.User
                    ? new Message.Assistant(null, List.of(liveCall)) : new Message.Assistant("final", List.of());
            return new ModelGateway.Reply(answer, 0, 0);
        };
        var loop = new AgentLoop(gateway, (id, call) -> call.result(true, "ok"), 1, policy);
        var result = loop.run(UUID.randomUUID(), "system", original, List.of(tool));
        check(summaries[0] > 1 && original.equals(snapshot));
        check(result.subList(0, original.size()).equals(original) && result.size() == original.size() + 3);
        check(result.getLast().equals(new Message.Assistant("final", List.of())));
        try {
            policy.prepare((i,h,t) -> { throw new AssertionError("Unexpected gateway call"); }, "",
                    List.of(new Message.User("x".repeat(1000))), List.of());
            throw new AssertionError("Expected oversized active turn failure");
        } catch (IOException expected) {
            check(expected.getMessage().contains("context budget"));
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
