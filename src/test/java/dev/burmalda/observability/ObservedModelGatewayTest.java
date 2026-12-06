package dev.burmalda.observability;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ObservedModelGatewayTest {
    @Test
    void forwardsExplicitSummaryBudget() throws Exception {
        var reply = new ModelGateway.Reply(new Message.Assistant("summary", List.of()), 10, 2);
        ModelGateway delegate = new ModelGateway() {
            @Override public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools) {
                throw new AssertionError("Summary budget lost");
            }
            @Override public Reply complete(String instructions, List<Message> history, List<ToolDefinition> tools,
                                            int maxOutputTokens) {
                assertEquals(256, maxOutputTokens);
                return reply;
            }
        };
        try (var telemetry = Telemetry.noop()) {
            var gateway = new ObservedModelGateway(delegate, telemetry, "main");
            assertSame(reply, gateway.complete("Summarize", List.of(new Message.User("earlier turn")), List.of(), 256));
        }
    }
}
