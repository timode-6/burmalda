package dev.burmalda.reminder;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Owner-facing operations and a small scheduler. No model or Telegram HTTP calls are made here. */
public final class ReminderService implements AutoCloseable {
    private final ReminderStore store;
    private final Optional<Reminder.Target> target;
    private final ZoneId zone;
    private final Clock clock;
    private final long pollMillis;
    private final Thread scheduler;
    private volatile boolean closing;

    public ReminderService(ReminderStore store, Optional<Reminder.Target> target,
                           ZoneId zone, Clock clock, Duration pollInterval) {
        this.store = store;
        this.target = target;
        this.zone = zone;
        this.clock = clock;
        pollMillis = pollInterval.toMillis();
        if (pollMillis < 1) throw new IllegalArgumentException("Reminder poll interval must be positive");
        scheduler = Thread.ofPlatform().name("burmalda-reminders").daemon(true).unstarted(this::run);
    }

    public ZonedDateTime now() { return clock.instant().atZone(zone); }

    public Reminder create(UUID session, String text, LocalDateTime at, Reminder.Recurrence recurrence) throws SQLException {
        var schedule = new Reminder.Schedule(at, zone, recurrence);
        var firstRun = schedule.firstRun();
        if (!firstRun.isAfter(clock.instant())) throw new IllegalArgumentException("Choose a future reminder time");
        var reminder = new Reminder(UUID.randomUUID(), session, recipient(), text, schedule, firstRun, Reminder.Status.ACTIVE);
        store.create(reminder);
        return reminder;
    }

    public List<Reminder> list(UUID session) throws SQLException { return store.list(session, recipient()); }
    public boolean cancel(UUID session, UUID id) throws SQLException { return store.cancel(session, recipient(), id); }

    public void start() { if (target.isPresent()) scheduler.start(); }

    private Reminder.Target recipient() {
        return target.orElseThrow(() -> new IllegalArgumentException("Configure TELEGRAM_BOT_TOKEN and TELEGRAM_OWNER_ID for reminder delivery"));
    }

    private void run() {
        try {
            while (!closing) {
                try { store.enqueueDue(recipient(), clock.instant()); }
                catch (SQLException | RuntimeException ignored) {
                    System.getLogger(ReminderService.class.getName()).log(System.Logger.Level.ERROR,
                            "Reminder scheduling failed; saved reminders will be retried");
                }
                Thread.sleep(pollMillis);
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    @Override public void close() {
        closing = true;
        scheduler.interrupt();
        try { scheduler.join(5000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
