package dev.burmalda.calendar;

import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.model.Period;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.property.DateProperty;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.temporal.Temporal;
import java.util.*;

/** Read-only ICS adapter. Recurrences expand only inside the requested bounded period. */
public final class IcsCalendarClient implements CalendarReader {
    private final URI source;
    private final ZoneId zone;
    private final HttpClient http;

    public IcsCalendarClient(URI source, ZoneId zone, HttpClient http) {
        if (!("https".equals(source.getScheme()) || "http".equals(source.getScheme()))
                || source.getHost() == null || source.getUserInfo() != null || source.getFragment() != null)
            throw new IllegalArgumentException("External calendar must be an HTTP(S) URL without embedded credentials");
        this.source = source; this.zone = zone; this.http = http;
    }
    @Override public CalendarEvent.Page list(CalendarEvent.Range range, int limit) throws CalendarException, InterruptedException {
        try {
            var request = HttpRequest.newBuilder(source).timeout(Duration.ofSeconds(15)).GET().build();
            var response = CalendarHttp.send(http, request);
            if (response.statusCode() != 200) throw new CalendarException("Внешний календарь HTTP " + response.statusCode());
            return parse(new InputStreamReader(new ByteArrayInputStream(response.body()), java.nio.charset.StandardCharsets.UTF_8), range, limit);
        } catch (CalendarException safe) { throw safe; }
        catch (IOException | RuntimeException failure) { throw new CalendarException("Внешний календарь временно недоступен."); }
    }
    private CalendarEvent.Page parse(Reader source, CalendarEvent.Range range, int limit) throws CalendarException {
        try {
            var calendar = new CalendarBuilder().build(source);
            var events = calendar.<VEvent>getComponents("VEVENT");
            var overrides = new HashMap<String, VEvent>();
            var cancelled = new HashSet<String>();
            for (var event : events) {
                var recurrence = event.<DateProperty<?>>getProperty("RECURRENCE-ID");
                if (recurrence.isPresent()) overrides.put(uid(event) + "/" + key(recurrence.get().getDate()), event);
                else if (cancelled(event)) cancelled.add(uid(event));
            }
            var result = new LinkedHashMap<String, CalendarEvent>();
            int expanded = 0;
            for (var event : events) {
                if (cancelled(event) || cancelled.contains(uid(event))) continue;
                String rule = event.getProperty("RRULE").map(p -> p.getValue()).orElse("");
                if (rule.contains("FREQ=SECONDLY") || rule.contains("FREQ=MINUTELY") || rule.contains("BYSECOND="))
                    throw new CalendarException("Слишком частое повторение во внешнем календаре.");
                var periods = event.<Temporal>calculateRecurrenceSet(new Period<>(range.from().atZone(zone), range.to().atZone(zone)));
                expanded += periods.size();
                if (expanded > 5000) throw new CalendarException("Сузьте период чтения внешнего календаря.");
                for (var period : periods) {
                    String id = uid(event) + "/" + key(period.getStart());
                    if (event.getProperty("RECURRENCE-ID").isEmpty() && overrides.containsKey(id)) continue;
                    CalendarEvent.Time when = period.getStart() instanceof LocalDate from && period.getEnd() instanceof LocalDate to
                            ? new CalendarEvent.AllDay(from, to) : new CalendarEvent.Timed(zoned(period.getStart()), zoned(period.getEnd()));
                    if (range.overlaps(when, zone)) result.put(id, new CalendarEvent(id, new CalendarEvent.Draft(
                            text(event, "SUMMARY", "Без названия", 200), when, text(event, "LOCATION", "", 500))));
                }
            }
            var ordered = result.values().stream().sorted(Comparator.comparing(e -> e.details().when().start(zone))).toList();
            return new CalendarEvent.Page(ordered.subList(0, Math.min(limit, ordered.size())), ordered.size() > limit);
        } catch (CalendarException safe) { throw safe; }
        catch (Exception invalid) { throw new CalendarException("Некорректный ICS-календарь или неподдерживаемые даты."); }
    }
    private static String uid(VEvent event) {
        return event.getProperty("UID").orElseThrow(() -> new IllegalArgumentException("Missing UID")).getValue();
    }
    private static boolean cancelled(VEvent event) {
        return event.getProperty("STATUS").map(p -> p.getValue().equals("CANCELLED")).orElse(false);
    }
    private static String text(VEvent event, String field, String fallback, int limit) {
        String text = event.getProperty(field).map(p -> p.getValue()).orElse(fallback);
        if (text.isBlank()) text = fallback;
        return text.substring(0, Math.min(text.length(), limit));
    }
    private String key(Temporal value) { return value instanceof LocalDate date ? date.toString() : zoned(value).toInstant().toString(); }
    private ZonedDateTime zoned(Temporal value) {
        return switch (value) {
            case ZonedDateTime time -> time.withZoneSameInstant(zone);
            case OffsetDateTime time -> time.atZoneSameInstant(zone);
            case Instant time -> time.atZone(zone);
            case LocalDateTime time -> time.atZone(zone);
            default -> throw new IllegalArgumentException("Unsupported ICS time");
        };
    }
    @Override public void close() { http.close(); }
}
