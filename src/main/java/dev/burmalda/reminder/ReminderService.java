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
import dev.burmalda.observability.Telemetry;
import dev.burmalda.observability.EventLog;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Owner-facing operations and a small scheduler. No model or Telegram HTTP calls are made here. */
public final class ReminderService implements AutoCloseable {
    private final ReminderStore store;
    private final Telemetry telemetry;
    private final Optional<Reminder.Target> target;
    private final ZoneId zone;
    private final Clock clock;
    private final long pollMillis;
    private final ScheduledExecutorService scheduler;
    private boolean started;

    public ReminderService(ReminderStore store, Optional<Reminder.Target> target,
                           ZoneId zone, Clock clock, Duration pollInterval) {
        this(store, target, zone, clock, pollInterval, Telemetry.noop());
    }

    public ReminderService(ReminderStore store, Optional<Reminder.Target> target,
                           ZoneId zone, Clock clock, Duration pollInterval, Telemetry telemetry) {
        this.store = store;
        this.telemetry = telemetry;
        this.target = target;
        this.zone = zone;
        this.clock = clock;
        pollMillis = pollInterval.toMillis();
        if (pollMillis < 1) throw new IllegalArgumentException("Reminder poll interval must be positive");
        scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("burmalda-reminders").daemon(true).factory());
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

    public synchronized void start() {
        if (target.isPresent() && !started) {
            scheduler.scheduleWithFixedDelay(this::checkDueReminders, 0, pollMillis, TimeUnit.MILLISECONDS);
            started = true;
        }
    }

    private Reminder.Target recipient() {
        return target.orElseThrow(() -> new IllegalArgumentException("Configure TELEGRAM_BOT_TOKEN and TELEGRAM_OWNER_ID for reminder delivery"));
    }

    private void checkDueReminders() {
        try {
            store.enqueueDue(recipient(), clock.instant());
        } catch (SQLException | RuntimeException failure) {
            telemetry.event(EventLog.Level.ERROR, "reminder.schedule.failed", Map.of("error_type", failure.getClass().getSimpleName()));
        }
    }

    @Override public void close() {
        scheduler.shutdownNow();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                telemetry.event(EventLog.Level.WARN, "reminder.shutdown.pending", Map.of());
            }
        }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
