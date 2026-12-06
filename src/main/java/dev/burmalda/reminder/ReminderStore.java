package dev.burmalda.reminder;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ReminderStore {
    void create(Reminder reminder) throws SQLException;
    List<Reminder> list(UUID sessionId, Reminder.Target target) throws SQLException;
    boolean cancel(UUID sessionId, Reminder.Target target, UUID reminderId) throws SQLException;
    /** Atomically queue due notifications and advance schedules; coalesce missed repeats into one notification. */
    int enqueueDue(Reminder.Target target, Instant now) throws SQLException;
}
