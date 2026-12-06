package dev.burmalda.calendar;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CalendarClientsTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Minsk");
    private static final CalendarEvent.Range RANGE = new CalendarEvent.Range(Instant.parse("2026-12-06T00:00:00Z"), Instant.parse("2026-12-15T00:00:00Z"));

    @Test
    void googleUsesStableIdsAndRecoversAfterAnUncertainInsert() throws Exception {
        var saved = new HashMap<String, JsonObject>(); var inserts = new AtomicInteger(); var requests = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/calendars/primary/events", exchange -> {
            try (exchange) {
                assertEquals("Bearer fixture-token", exchange.getRequestHeaders().getFirst("Authorization"));
                String path = exchange.getRequestURI().getPath(); requests.add(exchange.getRequestURI().toString());
                int status; String body;
                if (exchange.getRequestMethod().equals("POST")) {
                    var item = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    inserts.incrementAndGet(); saved.put(item.get("id").getAsString(), item);
                    status = 503; body = "private-server-error";
                } else if (path.endsWith("/events")) {
                    status = 200; body = "{\"items\":" + new Gson().toJson(saved.values()) + ",\"nextPageToken\":\"more\"}";
                } else {
                    var item = saved.get(path.substring(path.lastIndexOf('/') + 1));
                    status = item == null ? 404 : 200; body = item == null ? "{}" : item.toString();
                }
                var bytes = body.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var google = new GoogleCalendarClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                "primary", ZONE, () -> "fixture-token", HttpClient.newHttpClient())) {
            var draft = CalendarEvent.Draft.parse("Meeting", "2026-12-07T18:00", "2026-12-07T19:00", false, ZONE, "Room");
            var id = UUID.randomUUID();
            var error = assertThrows(CalendarException.class, () -> google.create(id, draft));
            assertFalse(error.toString().contains("private-server-error"));
            assertEquals(draft, google.create(id, draft).details());
            assertEquals(1, inserts.get());
            var page = google.list(RANGE, 20);
            assertTrue(page.truncated()); assertEquals(1, page.events().size());
            assertTrue(requests.getLast().contains("singleEvents=true"));
            assertTrue(requests.getLast().contains("timeMin="));
            saved.get(id.toString().replace("-", "")).addProperty("summary", draft.title() + "x".repeat(500));
            assertEquals(200, google.list(RANGE, 20).events().getFirst().details().title().length());
            assertThrows(CalendarException.class, () -> google.create(id, draft)); // Display clipping cannot approve a different event.
            var allDay = CalendarEvent.Draft.parse("Holiday", "2026-12-10", "2026-12-11", true, ZONE, "");
            var allDayId = UUID.randomUUID();
            assertThrows(CalendarException.class, () -> google.create(allDayId, allDay));
            assertEquals(allDay, google.create(allDayId, allDay).details());
        } finally { server.stop(0); }
    }

    @Test
    void icsExpandsRecurrencesExclusionsOverridesAndAllDayDates() throws Exception {
        String ics = """
                BEGIN:VCALENDAR
                VERSION:2.0
                PRODID:-//burmalda tests//EN
                BEGIN:VEVENT
                UID:series
                DTSTAMP:20261201T000000Z
                DTSTART;TZID=Europe/Minsk:20261207T090000
                DTEND;TZID=Europe/Minsk:20261207T100000
                RRULE:FREQ=DAILY;COUNT=3
                EXDATE;TZID=Europe/Minsk:20261208T090000
                SUMMARY:Practice
                END:VEVENT
                BEGIN:VEVENT
                UID:series
                DTSTAMP:20261201T000000Z
                RECURRENCE-ID;TZID=Europe/Minsk:20261209T090000
                DTSTART;TZID=Europe/Minsk:20261209T110000
                DTEND;TZID=Europe/Minsk:20261209T120000
                SUMMARY:Moved practice
                END:VEVENT
                BEGIN:VEVENT
                UID:holiday
                DTSTAMP:20261201T000000Z
                DTSTART;VALUE=DATE:20261210
                DTEND;VALUE=DATE:20261211
                SUMMARY:Holiday
                END:VEVENT
                BEGIN:VEVENT
                UID:cancelled
                DTSTAMP:20261201T000000Z
                DTSTART:20261211T090000Z
                DTEND:20261211T100000Z
                STATUS:CANCELLED
                SUMMARY:Must not appear
                END:VEVENT
                BEGIN:VEVENT
                UID:point
                DTSTAMP:20261201T000000Z
                DTSTART:20261212T090000Z
                SUMMARY:
                END:VEVENT
                BEGIN:VEVENT
                UID:one-day
                DTSTAMP:20261201T000000Z
                DTSTART;VALUE=DATE:20261213
                SUMMARY:One day without DTEND
                END:VEVENT
                END:VCALENDAR
                """.replace("\n", "\r\n");
        var feed = new AtomicReference<>(ics);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/feed.ics", exchange -> {
            try (exchange) { byte[] bytes = feed.get().getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); }
        });
        server.start();
        try (var reader = new IcsCalendarClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/feed.ics"), ZONE, HttpClient.newHttpClient())) {
            var page = reader.list(RANGE, 20);
            assertEquals(List.of("Practice", "Moved practice", "Holiday", "Без названия", "One day without DTEND"),
                    page.events().stream().map(e -> e.details().title()).toList());
            var moved = (CalendarEvent.Timed) page.events().get(1).details().when(); assertEquals(11, moved.from().getHour());
            assertEquals(new CalendarEvent.AllDay(LocalDate.of(2026, 12, 13), LocalDate.of(2026, 12, 14)), page.events().getLast().details().when());
            assertTrue(reader.list(RANGE, 1).truncated());
            var dense = new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//burmalda tests//EN\r\n");
            for (int i = 0; i < 3; i++) dense.append("""
                    BEGIN:VEVENT
                    UID:hourly-%d
                    DTSTAMP:20261201T000000Z
                    DTSTART:20261207T090000Z
                    DTEND:20261207T100000Z
                    RRULE:FREQ=HOURLY;COUNT=3000
                    SUMMARY:Hourly
                    END:VEVENT
                    """.formatted(i).replace("\n", "\r\n"));
            feed.set(dense.append("END:VCALENDAR\r\n").toString());
            var wide = new CalendarEvent.Range(RANGE.from(), RANGE.from().plus(Duration.ofDays(90)));
            assertThrows(CalendarException.class, () -> reader.list(wide, 20)); // Bound the entire feed, not each series separately.
        } finally { server.stop(0); }
    }

    @Test
    void httpLimitsTheBodyAndTimesOutAfterHeadersHaveArrived() throws Exception {
        var headersSent = new CountDownLatch(1); var releaseBody = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/large", exchange -> {
            try (exchange) {
                byte[] bytes = new byte[1_048_577];
                exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
            } catch (IOException cancelled) { /* The bounded subscriber may close before the server finishes writing. */ }
        });
        server.createContext("/stall", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0); exchange.getResponseBody().write(1); exchange.getResponseBody().flush();
                headersSent.countDown();
                assertTrue(releaseBody.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertThrows(IOException.class, () -> CalendarHttp.send(http,
                    HttpRequest.newBuilder(URI.create(base + "/large")).timeout(Duration.ofSeconds(2)).GET().build()));
            try {
                assertThrows(HttpTimeoutException.class, () -> CalendarHttp.send(http,
                        HttpRequest.newBuilder(URI.create(base + "/stall")).timeout(Duration.ofSeconds(1)).GET().build()));
                assertEquals(0, headersSent.getCount(), "The timeout must also cover the response body");
            } finally { releaseBody.countDown(); }
        } finally { releaseBody.countDown(); server.stop(0); }
    }
}
