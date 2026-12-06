package dev.burmalda.observability;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Technical events only: unknown fields are dropped, and exception messages/payloads are never serialized. */
public final class EventLog {
    public enum Level { INFO, WARN, ERROR, OFF }
    private static final Gson JSON = new Gson();
    private static final System.Logger LOGGER = System.getLogger(EventLog.class.getName());
    private static final Set<String> FIELDS = Set.of("task_id", "session_id", "channel", "trace_id", "span_id",
            "delivery_id", "reminder_id", "tool", "model", "input_tokens", "output_tokens", "duration_ms",
            "queue_wait_ms", "outcome", "error_type");
    private final Path directory;
    private final Level minimum;
    private final Clock clock;
    private boolean warned;

    public EventLog(Path directory, Level minimum, Clock clock) {
        this.directory = directory;
        this.minimum = minimum;
        this.clock = clock;
    }

    public static EventLog disabled() { return new EventLog(null, Level.OFF, Clock.systemUTC()); }

    public synchronized void write(Level level, String event, Map<String, ?> fields) {
        if (minimum == Level.OFF || level.ordinal() < minimum.ordinal()) return;
        var entry = new LinkedHashMap<String, Object>();
        entry.put("timestamp", clock.instant().toString());
        entry.put("level", level.name());
        entry.put("event", event);
        fields.forEach((key, value) -> {
            if (allowed(key) && value != null) {
                entry.put(key, value instanceof Number || value instanceof Boolean ? value : bounded(value.toString()));
            }
        });
        try {
            Files.createDirectories(directory);
            var file = directory.resolve("burmalda-" + LocalDate.now(clock) + ".jsonl");
            Files.writeString(file, JSON.toJson(entry) + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ignored) {
            if (!warned) {
                warned = true;
                LOGGER.log(System.Logger.Level.WARNING, "бурмалда: запись технических логов недоступна; работа продолжается.");
            }
        }
    }

    private static String bounded(String text) { return text.substring(0, Math.min(256, text.length())); }
    static boolean allowed(String key) { return FIELDS.contains(key); }
}
