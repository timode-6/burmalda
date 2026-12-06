package dev.burmalda.observability;

import com.google.gson.JsonParser;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.contract.ToolCall;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TelemetryTest {
    @TempDir Path directory;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T09:00:00Z"), ZoneOffset.UTC);

    @Test
    void recordsCorrelatedModelAndToolSpansWithoutPromptsResultsOrErrorMessages() throws Exception {
        var exporter = InMemorySpanExporter.create();
        try (var provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
             var telemetry = new Telemetry(provider.get("test"), new EventLog(directory, EventLog.Level.INFO, CLOCK))) {
            var id = UUID.randomUUID();
            try (var root = telemetry.resume("task.execute", "", Map.of("task_id", id, "channel", "CLI"))) {
                ModelGateway fake = (instructions, history, tools) ->
                        new ModelGateway.Reply(new Message.Assistant("PRIVATE_SENTINEL answer", List.of()), 12, 3);
                var model = new ObservedModelGateway(fake, telemetry, "main");
                model.complete("PRIVATE_SENTINEL instructions", List.of(new Message.User("PRIVATE_SENTINEL input")), List.of());
                var tool = new ObservedToolExecutor((session, call) -> call.result(false, "PRIVATE_SENTINEL output"), telemetry);
                assertFalse(tool.execute(UUID.randomUUID(), new ToolCall("id", "read_file", "PRIVATE_SENTINEL args")).success());
                var failing = new ObservedModelGateway((instructions, history, tools) -> {
                    throw new IOException("PRIVATE_SENTINEL error with credentials");
                }, telemetry, "fast");
                assertThrows(IOException.class, () -> failing.complete("", List.of(), List.of()));
                root.attribute("prompt", "PRIVATE_SENTINEL forbidden attribute");
            }
            var spans = exporter.getFinishedSpanItems();
            assertEquals(4, spans.size());
            var root = spans.stream().filter(s -> s.getName().equals("task.execute")).findFirst().orElseThrow();
            assertTrue(spans.stream().allMatch(s -> s.getTraceId().equals(root.getTraceId())));
            var model = spans.stream().filter(s -> s.getAttributes().get(AttributeKey.longKey("input_tokens")) != null).findFirst().orElseThrow();
            assertEquals(12L, model.getAttributes().get(AttributeKey.longKey("input_tokens")));
            assertEquals(root.getSpanId(), model.getParentSpanId());
            assertEquals(2, spans.stream().filter(s -> s.getStatus().getStatusCode() == StatusCode.ERROR).count());
            assertFalse(spans.toString().contains("PRIVATE_SENTINEL"));
            var logFile = directory.resolve("burmalda-2026-12-06.jsonl");
            String log = Files.readString(logFile);
            assertFalse(log.contains("PRIVATE_SENTINEL"));
            for (String line : log.lines().toList()) {
                var event = JsonParser.parseString(line).getAsJsonObject();
                assertEquals(id.toString(), event.get("task_id").getAsString());
                assertEquals(root.getTraceId(), event.get("trace_id").getAsString());
            }
        }
    }

    @Test
    void restoresParentAcrossThreadsAndTelemetryInstances() throws Exception {
        var exporter = InMemorySpanExporter.create();
        try (var provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
             var producer = new Telemetry(provider.get("producer"), EventLog.disabled())) {
            String saved;
            var accepted = producer.resume("task.accept", "", Map.of());
            try (accepted) { saved = Telemetry.currentParent(); }
            var error = new AtomicReference<Throwable>();
            var worker = Thread.ofPlatform().start(() -> {
                try (var consumer = new Telemetry(provider.get("consumer"), EventLog.disabled())) {
                    var executed = consumer.resume("task.execute", saved, Map.of());
                    try (executed) {
                        assertFalse(Telemetry.currentParent().isBlank());
                    }
                } catch (Throwable failure) { error.set(failure); }
            });
            worker.join(3000);
            assertFalse(worker.isAlive());
            assertNull(error.get());
            var spans = exporter.getFinishedSpanItems();
            assertEquals(2, spans.size());
            assertEquals(spans.getFirst().getTraceId(), spans.getLast().getTraceId());
            assertEquals(spans.getFirst().getSpanId(), spans.getLast().getParentSpanId());
        }
    }

    @Test
    void failedTraceExportDoesNotChangeTheModelReply() throws Exception {
        var unavailable = InMemorySpanExporter.create();
        unavailable.shutdown();
        try (var provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(unavailable)).build();
             var telemetry = new Telemetry(provider.get("test"), EventLog.disabled())) {
            var model = new ObservedModelGateway((instructions, history, tools) ->
                    new ModelGateway.Reply(new Message.Assistant("ok", List.of()), 1, 1), telemetry, "main");
            assertEquals("ok", model.complete("", List.of(), List.of()).message().text());
            assertTrue(unavailable.getFinishedSpanItems().isEmpty());
        }
    }

    @Test
    void loggingFailureAndDisabledExportDoNotPreventSuccessfulTools() throws Exception {
        var file = Files.createFile(directory.resolve("not-a-directory"));
        try (var telemetry = Telemetry.fromEnvironment(Map.of("OTEL_SDK_DISABLED", "true", "BURMALDA_LOG_DIR", file.toString()))) {
            var tool = new ObservedToolExecutor((session, call) -> call.result(true, "ok"), telemetry);
            assertEquals("ok", tool.execute(UUID.randomUUID(), new ToolCall("id", "read_file", "{}")).content());
        }
        var log = new EventLog(directory, EventLog.Level.WARN, CLOCK);
        log.write(EventLog.Level.INFO, "ignored", Map.of());
        log.write(EventLog.Level.WARN, "retry", Map.of("message", "PRIVATE_SENTINEL", "duration_ms", 10));
        var lines = Files.readAllLines(directory.resolve("burmalda-2026-12-06.jsonl"));
        assertEquals(1, lines.size());
        assertFalse(lines.getFirst().contains("PRIVATE_SENTINEL"));
    }
}
