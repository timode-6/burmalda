package dev.burmalda.reminder;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record Reminder(UUID id, UUID sessionId, Target target, String text,
                       Schedule schedule, Instant nextRun, Status status, String traceParent) {
    public Reminder(UUID id, UUID sessionId, Target target, String text, Schedule schedule, Instant nextRun, Status status) {
        this(id, sessionId, target, text, schedule, nextRun, status, "");
    }
    public enum Recurrence { ONCE, DAILY, WEEKLY }
    public enum Status { ACTIVE, CANCELLED, COMPLETED }

    /** Delivery always goes to the configured owner, never to a recipient supplied by the model. */
    public record Target(long botId, long ownerId) {
        public Target {
            if (botId <= 0 || ownerId <= 0) throw new IllegalArgumentException("Invalid reminder recipient");
        }
    }

    public Reminder {
        Objects.requireNonNull(id);
        Objects.requireNonNull(sessionId);
        Objects.requireNonNull(target);
        Objects.requireNonNull(schedule);
        Objects.requireNonNull(nextRun);
        Objects.requireNonNull(status);
        Objects.requireNonNull(traceParent);
        if (text == null || text.isBlank() || text.length() > 2000 || text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Reminder text must contain 1–2000 characters without NUL");
        }
    }

    /** Repeats keep the original local clock time, not a fixed number of UTC hours. */
    public record Schedule(LocalDateTime startsAt, ZoneId zone, Recurrence recurrence) {
        public Schedule {
            Objects.requireNonNull(startsAt);
            Objects.requireNonNull(zone);
            Objects.requireNonNull(recurrence);
        }

        public Instant firstRun() {
            var offsets = zone.getRules().getValidOffsets(startsAt);
            if (offsets.size() != 1) {
                throw new IllegalArgumentException("This local time is missing or ambiguous because of a clock change; choose another time");
            }
            return startsAt.toInstant(offsets.getFirst());
        }

        public Optional<Instant> nextAfter(Instant now) {
            if (recurrence == Recurrence.ONCE) return Optional.empty();
            var date = now.atZone(zone).toLocalDate();
            if (date.isBefore(startsAt.toLocalDate())) date = startsAt.toLocalDate();
            if (recurrence == Recurrence.WEEKLY) date = date.with(TemporalAdjusters.nextOrSame(startsAt.getDayOfWeek()));
            var candidate = date.atTime(startsAt.toLocalTime()).atZone(zone);
            if (!candidate.toInstant().isAfter(now)) {
                date = date.plusDays(recurrence == Recurrence.DAILY ? 1 : 7);
                candidate = date.atTime(startsAt.toLocalTime()).atZone(zone);
            }
            // Future DST gaps shift forward; overlaps use the earlier offset, as defined by java.time.
            return Optional.of(candidate.toInstant());
        }
    }
}
