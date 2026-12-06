package dev.burmalda.session;

import com.google.gson.Gson;
import dev.burmalda.reminder.Reminder;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BURMALDA_DB_TESTS", matches = "true")
class PostgresReminderStoreTest {
    private static final Reminder.Target TARGET = new Reminder.Target(123, 456);

    @Test
    void restoresDueRemindersAndQueuesOneNotificationForMissedRepeats() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var reminders = new PostgresReminderStore(db.sessions);
            var once = reminder(db, "once", Reminder.Recurrence.ONCE);
            var daily = reminder(db, "daily", Reminder.Recurrence.DAILY);
            reminders.create(once);
            reminders.create(daily);
            var afterDowntime = Instant.parse("2026-12-11T12:00:00Z");
            assertEquals(2, new PostgresReminderStore(db.sessions).enqueueDue(TARGET, afterDowntime));
            assertEquals(0, reminders.enqueueDue(TARGET, afterDowntime));
            var active = reminders.list(db.session, TARGET);
            assertEquals(1, active.size());
            assertEquals(daily.id(), active.getFirst().id());
            assertTrue(active.getFirst().nextRun().isAfter(afterDowntime));
            assertEquals(9, active.getFirst().nextRun().atZone(daily.schedule().zone()).getHour());
            var delivery = new PostgresTelegramStore(db.sessions).nextDelivery(123, 456).orElseThrow();
            assertTrue(delivery.text().startsWith("Напоминание: "));
            assertEquals(Task.Status.SUCCEEDED, delivery.status());
            assertTrue(db.sessions.loadHistory(db.session).isEmpty());
        }
    }

    @Test
    void cancellationIsScopedAndStopsBothFutureAndPendingDelivery() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var reminders = new PostgresReminderStore(db.sessions);
            var daily = reminder(db, "cancel me", Reminder.Recurrence.DAILY);
            reminders.create(daily);
            assertFalse(reminders.cancel(UUID.randomUUID(), TARGET, daily.id()));
            assertFalse(reminders.cancel(db.session, new Reminder.Target(123, 457), daily.id()));
            assertEquals(1, reminders.enqueueDue(TARGET, daily.nextRun()));
            var outbox = new PostgresTelegramStore(db.sessions);
            var selected = outbox.nextDelivery(123, 456).orElseThrow();
            assertTrue(outbox.pending(selected));
            try (var ddl = db.connection.createStatement()) {
                ddl.execute("ALTER TABLE telegram_deliveries ADD CONSTRAINT reject_cancel CHECK (NOT cancelled)");
            }
            assertThrows(SQLException.class, () -> reminders.cancel(db.session, TARGET, daily.id()));
            assertEquals(1, reminders.list(db.session, TARGET).size());
            assertTrue(outbox.pending(selected));
            try (var ddl = db.connection.createStatement()) { ddl.execute("ALTER TABLE telegram_deliveries DROP CONSTRAINT reject_cancel"); }
            assertTrue(reminders.cancel(db.session, TARGET, daily.id()));
            assertFalse(outbox.pending(selected));
            assertTrue(outbox.nextDelivery(123, 456).isEmpty());
            assertEquals(0, reminders.enqueueDue(TARGET, daily.nextRun().plusSeconds(86400)));
            assertTrue(reminders.list(db.session, TARGET).isEmpty());
            assertFalse(reminders.cancel(db.session, TARGET, daily.id()));
        }
    }

    @Test
    void failedNotificationInsertDoesNotAdvanceTheSchedule() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            var reminders = new PostgresReminderStore(db.sessions);
            var once = reminder(db, "reject-fixture", Reminder.Recurrence.ONCE);
            reminders.create(once);
            try (var ddl = db.connection.createStatement()) {
                ddl.execute("ALTER TABLE telegram_deliveries ADD CONSTRAINT reject_fixture "
                        + "CHECK (reply::text NOT LIKE '%reject-fixture%')");
            }
            assertThrows(SQLException.class, () -> reminders.enqueueDue(TARGET, once.nextRun()));
            assertEquals(once.nextRun(), reminders.list(db.session, TARGET).getFirst().nextRun());
            assertTrue(new PostgresTelegramStore(db.sessions).nextDelivery(123, 456).isEmpty());
            try (var ddl = db.connection.createStatement()) { ddl.execute("ALTER TABLE telegram_deliveries DROP CONSTRAINT reject_fixture"); }
            assertEquals(1, reminders.enqueueDue(TARGET, once.nextRun()));
            assertEquals(0, reminders.enqueueDue(TARGET, once.nextRun()));
        }
    }

    @Test
    void migrationPreservesLegacyProgressAndDoesNotOverwriteNewCheckpoints() throws Exception {
        try (var db = new PostgresTestDatabase()) {
            try (var legacy = db.connection.prepareStatement("""
                    INSERT INTO telegram_updates (bot_id, update_id, owner_id, reply, sent_chars)
                    VALUES (123, 10, 456, ?::json, 5)
                    """)) {
                legacy.setString(1, new Gson().toJson("legacy saved answer"));
                legacy.executeUpdate();
            }
            db.applySchema();
            var outbox = new PostgresTelegramStore(db.sessions);
            var delivery = outbox.nextDelivery(123, 456).orElseThrow();
            assertEquals(5, delivery.sentChars());
            outbox.sent(delivery, 10, false);
            db.applySchema();
            var restored = outbox.nextDelivery(123, 456).orElseThrow();
            assertEquals(10, restored.sentChars());
            outbox.sent(restored, 28, true);
            db.applySchema();
            assertTrue(outbox.nextDelivery(123, 456).isEmpty());
        }
    }

    private static Reminder reminder(PostgresTestDatabase db, String text, Reminder.Recurrence recurrence) {
        var schedule = new Reminder.Schedule(LocalDateTime.parse("2026-12-06T09:00"), ZoneId.of("Europe/Minsk"), recurrence);
        return new Reminder(UUID.randomUUID(), db.session, TARGET, text, schedule, schedule.firstRun(), Reminder.Status.ACTIVE);
    }
}
