package dev.burmalda.engine;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.SessionService.Channel;
import dev.burmalda.session.DefaultSessionService;
import dev.burmalda.session.InMemoryTaskStore;
import dev.burmalda.session.SessionStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionCompactionTest {
    @Test
    void telegramAndCliResumeFullHistoryAfterCompaction() throws Exception {
        var persisted = new ArrayList<Message>();
        var id = UUID.randomUUID();
        SessionStore store = new SessionStore() {
            public UUID getOrCreateActiveSession() { return id; }
            public List<Message> loadHistory(UUID session) { return List.copyOf(persisted); }
            public void appendMessages(UUID session, int expectedSize, List<Message> additions) {
                assertEquals(id, session);
                assertEquals(persisted.size(), expectedSize);
                persisted.addAll(additions);
            }
        };
        var summaries = new AtomicInteger();
        var expected = new ArrayList<Message>();
        ModelGateway gateway = (instructions, history, tools) -> {
            assertTrue(ContextWindow.estimate(instructions, history, tools) <= 950);
            if ("Answer the owner".equals(instructions)) {
                if (summaries.get() > 0) {
                    assertTrue(((Message.User) history.getFirst()).text().contains("remember Florence"));
                }
                return new ModelGateway.Reply(new Message.Assistant("done", List.of()), 1, 1);
            }
            summaries.incrementAndGet();
            return new ModelGateway.Reply(new Message.Assistant("remember Florence", List.of()), 1, 1);
        };
        var loop = new AgentLoop(gateway, (session, call) -> { throw new AssertionError(); },
                0, new ContextWindow(1100, 150));
        var tasks = new InMemoryTaskStore(store);
        for (Channel channel : List.of(Channel.TELEGRAM, Channel.CLI)) {
            try (var service = new DefaultSessionService(store, tasks, loop, "Answer the owner", List.of(), Duration.ofMillis(10))) {
                for (int i = 0; i < 6; i++) {
                    var input = new Message.User(channel + " " + i + " Florence".repeat(18));
                    var answer = service.submit(id, channel, input).toCompletableFuture().get(5, TimeUnit.SECONDS);
                    expected.add(input);
                    expected.add(new Message.Assistant(answer, List.of()));
                }
            }
        }
        assertTrue(summaries.get() > 0);
        assertEquals(expected, persisted);
    }
}
