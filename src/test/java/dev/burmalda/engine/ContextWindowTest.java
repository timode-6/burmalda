package dev.burmalda.engine;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ContextWindowTest {
    @Test
    void longSessionKeepsToolPairsAndFullHistory() throws Exception {
        ContextExample.main(new String[0]);
    }

    @Test
    void oversizedUnicodeSummaryFitsAlongsideActiveTurnAndSchemas() throws Exception {
        var tools = List.of(new ModelGateway.ToolDefinition("web_search", "Search", "{}"));
        var latest = new Message.User("search " + "x".repeat(450));
        List<Message> history = List.of(new Message.User("old ".repeat(30)),
                new Message.Assistant("done", List.of()), latest);
        var summary = "🌍".repeat(96);
        ModelGateway gateway = (i,h,t) -> new ModelGateway.Reply(new Message.Assistant(summary, List.of()), 1, 96);
        long base = ContextWindow.estimate("rules", List.of(latest), tools);
        var policy = new ContextWindow((int) base + 81 + 128, 128);
        var view = policy.prepare(gateway, "rules", history, tools);
        assertEquals(2, view.size());
        assertEquals(latest, view.getLast());
        String prefix = ((Message.User) view.getFirst()).text();
        assertTrue(prefix.endsWith("🌍"));
        assertTrue(ContextWindow.estimate("rules", view, tools) <= base + 81);
        var exact = new ContextWindow((int) base + 128, 128);
        assertEquals(List.of(latest), exact.prepare((i,h,t) -> { throw new AssertionError(); }, "rules", history, tools));
    }

    @Test
    void largeResultRemainsIntactForFinalAnswer() throws Exception {
        var policy = new ContextWindow(1000, 100);
        var tools = List.of(new ModelGateway.ToolDefinition("web_search", "s".repeat(450), "{}"));
        var call = new dev.burmalda.contract.ToolCall("search-1", "web_search", "{}");
        var result = call.result(true, "r".repeat(500));
        ModelGateway gateway = (instructions, history, offered) -> {
            assertTrue(ContextWindow.estimate(instructions, history, offered) <= 900);
            if (history.getLast() instanceof Message.User) {
                assertEquals(tools, offered);
                return new ModelGateway.Reply(new Message.Assistant(null, List.of(call)), 0, 0);
            }
            assertTrue(offered.isEmpty());
            assertEquals(result, history.getLast());
            return new ModelGateway.Reply(new Message.Assistant("source found", List.of()), 0, 0);
        };
        var loop = new AgentLoop(gateway, (id, request) -> result, 1, policy);
        var history = loop.run(java.util.UUID.randomUUID(), "", List.of(new Message.User("search")), tools);
        assertEquals(result, history.get(2));
        assertEquals(new Message.Assistant("source found", List.of()), history.getLast());
    }
}
