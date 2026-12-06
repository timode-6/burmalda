package dev.burmalda.calendar;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;

/** Provider-independent calendar values. All-day end dates are exclusive. */
public record CalendarEvent(String id, Draft details) {
    public enum Source { PERSONAL, EXTERNAL }
    public sealed interface Time permits Timed, AllDay {
        Instant start(ZoneId zone);
        Instant end(ZoneId zone);
    }
    public record Timed(ZonedDateTime from, ZonedDateTime to) implements Time {
        public Timed {
            Objects.requireNonNull(from); Objects.requireNonNull(to);
            if (to.isBefore(from)) throw new IllegalArgumentException("End precedes start");
        }
        public Instant start(ZoneId zone) { return from.toInstant(); }
        public Instant end(ZoneId zone) { return to.toInstant(); }
    }
    public record AllDay(LocalDate from, LocalDate to) implements Time {
        public AllDay {
            if (!to.isAfter(from)) throw new IllegalArgumentException("All-day end date must follow start");
        }
        public Instant start(ZoneId zone) { return from.atStartOfDay(zone).toInstant(); }
        public Instant end(ZoneId zone) { return to.atStartOfDay(zone).toInstant(); }
    }
    public record Draft(String title, Time when, String location) {
        public Draft {
            if (title == null || title.isBlank() || title.length() > 200 || title.indexOf(0) >= 0)
                throw new IllegalArgumentException("Title must contain 1–200 characters without NUL");
            Objects.requireNonNull(when);
            location = location == null ? "" : location;
            if (location.length() > 500 || location.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid location");
        }
        public static Draft parse(String title, String start, String end, boolean allDay, ZoneId zone, String location) {
            Time time = allDay ? new AllDay(LocalDate.parse(start), LocalDate.parse(end))
                    : new Timed(dateTime(start, zone), dateTime(end, zone));
            if (!time.end(zone).isAfter(time.start(zone))) throw new IllegalArgumentException("End must follow start");
            return new Draft(title, time, location);
        }
    }
    public record Range(Instant from, Instant to) {
        public Range {
            if (!to.isAfter(from) || Duration.between(from, to).compareTo(Duration.ofDays(93)) > 0)
                throw new IllegalArgumentException("Choose a period between zero and 93 days");
        }
        public boolean overlaps(Time time, ZoneId zone) {
            return time.start(zone).isBefore(to) && !time.end(zone).isBefore(from)
                    && (time.end(zone).isAfter(from) || time.start(zone).equals(time.end(zone)));
        }
    }
    public record Page(List<CalendarEvent> events, boolean truncated) {
        public Page { events = List.copyOf(events); }
    }
    public static ZonedDateTime dateTime(String text, ZoneId zone) {
        try { return ZonedDateTime.parse(text).withZoneSameInstant(zone); }
        catch (DateTimeParseException missingOffset) {
            var local = LocalDateTime.parse(text);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() != 1) throw new IllegalArgumentException("Local time is missing or ambiguous; specify an offset");
            return ZonedDateTime.ofStrict(local, offsets.getFirst(), zone);
        }
    }
}
