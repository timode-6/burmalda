package dev.burmalda.engine;

import dev.burmalda.contract.*;
import java.util.*;
import java.io.IOException;

public final class LoopExample {
    public static void main(String[] args) throws Exception {
        var calls = List.of(new ToolCall("1", "list_files", "{}"), new ToolCall("2", "list_files", "{}"));
        var tools = List.of(new ModelGateway.ToolDefinition("list_files", "List files", "{}"));
        var ask = new ModelGateway.Reply(new Message.Assistant(null, calls), 4, 2);
        var done = new ModelGateway.Reply(new Message.Assistant("done", List.of()), 6, 1);
        ModelGateway gateway = (instructions, history, defs) -> history.size() == 1 ? ask : done;
        SandboxExecutor exec = (session, call) -> call.result(call.id().equals("1"), "output");
        var session = UUID.randomUUID();
        List<Message> start = List.of(new Message.User("list"));
        var history = new AgentLoop(gateway, exec, 1).run(session, "", start, tools);
        var expected = List.of(start.getFirst(), ask.message(), calls.getFirst().result(true, "output"),
                calls.getLast().result(false, "output"), done.message());
        if (!expected.equals(history)) throw new AssertionError(history);
        var direct = new AgentLoop((i,h,t) -> done, exec, 0).run(session, "", start, tools);
        if (!direct.equals(List.of(start.getFirst(), done.message()))) throw new AssertionError(direct);
        try {
            new AgentLoop((i,h,t) -> ask, exec, 1).run(session, "", start, tools);
            throw new AssertionError("Expected round limit");
        } catch (IOException expectedLimit) {
            if (!"Tool round limit reached".equals(expectedLimit.getMessage())) throw expectedLimit;
        }
    }
}
