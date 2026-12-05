package dev.burmalda.channel;

import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CliChannelTest {
    @Test
    void preservesRussianInputAndOutputOverUtf8Streams() throws Exception {
        var service = new FakeService();
        var bytes = new ByteArrayOutputStream();
        var input = new ByteArrayInputStream("Привет, как дела?\n/exit\n".getBytes(StandardCharsets.UTF_8));

        new CliChannel(service, new InputStreamReader(input, StandardCharsets.UTF_8),
                new OutputStreamWriter(bytes, StandardCharsets.UTF_8)).run();

        assertEquals("Привет, как дела?", service.received.getFirst().message().text());
        assertTrue(bytes.toString(StandardCharsets.UTF_8).contains("бурмалда> reply: Привет, как дела?"));
    }

    @Test
    void continuesOneSessionSkipsBlankInputAndHandlesLocalCommands() throws Exception {
        var service = new FakeService();
        var output = new StringWriter();
        new CliChannel(service, new StringReader("\nfirst\n  second  \n/session\n/help\n/exit\nignored\n"), output).run();

        assertEquals(List.of(
                new Received(service.session, SessionService.Channel.CLI, new Message.User("first")),
                new Received(service.session, SessionService.Channel.CLI, new Message.User("  second  "))), service.received);
        assertTrue(output.toString().contains("бурмалда> reply: first"));
        assertTrue(output.toString().contains("бурмалда> reply:   second  "));
        assertTrue(output.toString().contains("Сессия: " + service.session));
        assertTrue(output.toString().contains("/help"));
    }

    @Test
    void reportsFailureWithoutExposingItsDetailsAndAcceptsTheNextMessage() throws Exception {
        var service = new FakeService();
        var output = new StringWriter();
        new CliChannel(service, new StringReader("fail\nok\n"), output).run();

        assertEquals(2, service.received.size());
        assertTrue(output.toString().contains("не удалось обработать сообщение"));
        assertTrue(output.toString().contains("бурмалда> reply: ok"));
        assertFalse(output.toString().contains("private-error-detail"));
    }

    @Test
    void endOfInputDoesNotSubmitAMessage() throws Exception {
        var service = new FakeService();
        var output = new StringWriter();
        new CliChannel(service, new StringReader(""), output).run();

        assertTrue(service.received.isEmpty());
        assertTrue(output.toString().contains("бурмалда"));
    }

    @Test
    void interruptionWhileWaitingForAnAnswerIsPropagated() {
        SessionService service = new SessionService() {
            @Override public UUID activeSession() { return UUID.randomUUID(); }
            @Override public CompletionStage<String> submit(UUID id, Channel channel, Message.User message) {
                return new CompletableFuture<>();
            }
        };
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class,
                    () -> new CliChannel(service, new StringReader("wait\n"), new StringWriter()).run());
        } finally {
            Thread.interrupted();
        }
    }

    private record Received(UUID session, SessionService.Channel channel, Message.User message) {}

    private static final class FakeService implements SessionService {
        private final UUID session = UUID.randomUUID();
        private final List<Received> received = new ArrayList<>();

        @Override public UUID activeSession() { return session; }
        @Override public CompletionStage<String> submit(UUID id, Channel channel, Message.User message) {
            received.add(new Received(id, channel, message));
            if (message.text().equals("fail")) {
                return CompletableFuture.failedFuture(new IllegalStateException("private-error-detail"));
            }
            return CompletableFuture.completedFuture("reply: " + message.text());
        }
    }
}
