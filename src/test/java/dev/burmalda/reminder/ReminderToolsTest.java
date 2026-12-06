package dev.burmalda.reminder;

import com.google.gson.JsonParser;
import dev.burmalda.contract.ToolCall;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.ModelGateway;
import dev.burmalda.engine.AgentLoop;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReminderToolsTest {
    private static final Instant NOW = Instant.parse("2026-12-06T09:00:00Z");

    @Test
    void nativeAgentLoopCanReadTheClockAndCreateAReminder() throws Exception {
        var store = new FakeStore();
        try (var service = service(store, true)) {
            var tools = new ReminderTools((id, call) -> { throw new AssertionError("Unexpected shell execution"); }, service);
            var turns = new AtomicInteger();
            ModelGateway gateway = (instructions, history, definitions) -> {
                var message = switch (turns.getAndIncrement()) {
                    case 0 -> new Message.Assistant(null, List.of(new ToolCall("clock", "current_time", "{}")));
                    case 1 -> new Message.Assistant(null, List.of(new ToolCall("save", "create_reminder",
                            "{\"text\":\"позвонить\",\"at\":\"2026-12-07T19:00\"}")));
                    default -> new Message.Assistant("Напоминание сохранено", List.of());
                };
                return new ModelGateway.Reply(message, 1, 1);
            };
            var history = new AgentLoop(gateway, tools, 2).run(UUID.randomUUID(), ReminderTools.GUIDANCE,
                    List.of(new Message.User("Напомни завтра позвонить")), tools.definitions());
            assertEquals(6, history.size());
            assertEquals(1, store.items.size());
            var result = assertInstanceOf(Message.ToolResult.class, history.get(4));
            assertEquals("save", result.callId());
            assertTrue(result.success());
        }
    }

    @Test
    void schedulerChecksSavedRemindersWithoutNewUserMessages() throws Exception {
        var store = new FakeStore();
        try (var service = new ReminderService(store, Optional.of(new Reminder.Target(123, 456)),
                ZoneId.of("Europe/Minsk"), Clock.fixed(NOW, ZoneId.of("UTC")), Duration.ofDays(1))) {
            service.start();
            assertTrue(store.checked.await(3, TimeUnit.SECONDS));
            assertEquals(NOW, store.checkedAt);
            assertTimeoutPreemptively(Duration.ofSeconds(2), service::close);
        }
    }

    @Test
    void schedulerContinuesAfterATemporaryDatabaseFailure() throws Exception {
        var store = new FakeStore();
        store.failNextCheck = true;
        try (var service = service(store, true)) {
            service.start();
            assertTrue(store.checked.await(3, TimeUnit.SECONDS));
            assertEquals(NOW, store.checkedAt);
        }
    }

    @Test
    void createsListsCancelsAndDelegatesShellCallsToSandbox() throws Exception {
        var store = new FakeStore();
        var delegated = new AtomicInteger();
        var session = UUID.randomUUID();
        try (var service = service(store, true)) {
            var tools = new ReminderTools((id, call) -> { delegated.incrementAndGet(); return call.result(true, "sandbox"); }, service);
            assertEquals(4, tools.definitions().size());
            var time = tools.execute(session, call("current_time", "{}"));
            assertTrue(time.success());
            assertTrue(time.content().contains("2026-12-06T12:00"));
            var created = tools.execute(session, call("create_reminder",
                    "{\"text\":\"позвонить\",\"at\":\"2026-12-07T19:00\",\"recurrence\":\"DAILY\"}"));
            assertTrue(created.success());
            String id = JsonParser.parseString(created.content()).getAsJsonObject().get("id").getAsString();
            assertEquals(Instant.parse("2026-12-07T16:00:00Z"), store.items.getFirst().nextRun());
            assertTrue(tools.execute(session, call("list_reminders", "{}")).content().contains(id));
            assertTrue(tools.execute(session, call("cancel_reminder", "{\"id\":\"" + id + "\"}")).success());
            assertFalse(tools.execute(session, call("cancel_reminder", "{\"id\":\"" + id + "\"}")).success());
            assertEquals("sandbox", tools.execute(session, call("read_file", "{}")).content());
            assertEquals(1, delegated.get());
        }
    }

    @Test
    void rejectsPastTimesMalformedInputAndModelSuppliedRecipients() throws Exception {
        try (var service = service(new FakeStore(), true)) {
            var tools = new ReminderTools((id, call) -> { throw new AssertionError("Unexpected sandbox call"); }, service);
            for (String args : List.of("{", "[]", "{\"text\":1}",
                    "{\"text\":\"x\",\"at\":\"2026-12-05T19:00\"}",
                    "{\"text\":\"x\",\"at\":\"2026-12-07T19:00\",\"owner_id\":123}",
                    "{\"text\":\"x\",\"at\":\"2026-12-07T19:00\",\"recurrence\":\"HOURLY\"}")) {
                assertFalse(tools.execute(UUID.randomUUID(), call("create_reminder", args)).success(), args);
            }
        }
        try (var disabled = service(new FakeStore(), false)) {
            var tools = new ReminderTools((id, call) -> call.result(false, "unused"), disabled);
            assertFalse(tools.execute(UUID.randomUUID(), call("create_reminder",
                    "{\"text\":\"x\",\"at\":\"2026-12-07T19:00\"}")).success());
        }
    }

    private static ToolCall call(String name, String args) { return new ToolCall("test-call", name, args); }
    private static ReminderService service(ReminderStore store, boolean enabled) {
        return new ReminderService(store, enabled ? Optional.of(new Reminder.Target(123, 456)) : Optional.empty(),
                ZoneId.of("Europe/Minsk"), Clock.fixed(NOW, ZoneId.of("UTC")), Duration.ofMillis(10));
    }

    private static final class FakeStore implements ReminderStore {
        private final List<Reminder> items = new ArrayList<>();
        private final CountDownLatch checked = new CountDownLatch(1);
        private Instant checkedAt;
        private boolean failNextCheck;
        @Override public void create(Reminder reminder) { items.add(reminder); }
        @Override public List<Reminder> list(UUID session, Reminder.Target target) {
            return items.stream().filter(r -> r.sessionId().equals(session) && r.target().equals(target)).toList();
        }
        @Override public boolean cancel(UUID session, Reminder.Target target, UUID id) {
            return items.removeIf(r -> r.id().equals(id) && r.sessionId().equals(session) && r.target().equals(target));
        }
        @Override public int enqueueDue(Reminder.Target target, Instant now) throws SQLException {
            if (failNextCheck) { failNextCheck = false; throw new SQLException("Synthetic database outage"); }
            checkedAt = now;
            checked.countDown();
            return 0;
        }
    }
}
