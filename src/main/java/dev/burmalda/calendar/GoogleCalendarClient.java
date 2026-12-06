package dev.burmalda.calendar;

import com.google.auth.oauth2.UserCredentials;
import com.google.gson.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Google transport only. Calendar IDs and credentials come from owner configuration, never tool arguments. */
public final class GoogleCalendarClient implements PersonalCalendar {
    @FunctionalInterface public interface TokenSource { String token() throws IOException; }
    private final URI events;
    private final ZoneId zone;
    private final TokenSource credentials;
    private final HttpClient http;

    public GoogleCalendarClient(URI api, String calendarId, ZoneId zone, TokenSource credentials, HttpClient http) {
        this.events = api.resolve("calendars/" + encode(calendarId) + "/events");
        this.zone = zone; this.credentials = credentials; this.http = http;
    }
    public static GoogleCalendarClient fromEnvironment(Map<String, String> env, ZoneId zone) throws IOException {
        UserCredentials user;
        try (var source = Files.newInputStream(Path.of(env.getOrDefault("PERSONAL_CALENDAR_TOKEN_FILE", "./secrets/google-calendar-token.json")))) {
            user = UserCredentials.fromStream(source);
        } catch (IOException | RuntimeException failure) {
            throw new CalendarException("Сначала выполните run --args=calendar-auth для подключения Google Calendar.");
        }
        return new GoogleCalendarClient(URI.create("https://www.googleapis.com/calendar/v3/"),
                env.getOrDefault("PERSONAL_CALENDAR_ID", "primary"), zone, () -> {
                    user.refreshIfExpired(); return user.getAccessToken().getTokenValue();
                }, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }
    @Override public CalendarEvent.Page list(CalendarEvent.Range range, int limit) throws CalendarException, InterruptedException {
        var result = request("GET", URI.create(events + "?singleEvents=true&orderBy=startTime&showDeleted=false&maxResults="
                + limit + "&timeMin=" + encode(range.from().toString()) + "&timeMax=" + encode(range.to().toString())), null, false);
        try {
            var events = new ArrayList<CalendarEvent>();
            for (var item : result.getAsJsonArray("items")) events.add(decode(item.getAsJsonObject(), true));
            return new CalendarEvent.Page(events, result.has("nextPageToken"));
        } catch (RuntimeException invalid) { throw new CalendarException("Google Calendar вернул некорректный список событий."); }
    }
    @Override public CalendarEvent create(UUID operationId, CalendarEvent.Draft draft) throws CalendarException, InterruptedException {
        String id = operationId.toString().replace("-", "");
        var eventUrl = URI.create(events + "/" + id);
        var existing = request("GET", eventUrl, null, true);
        if (existing != null) return matching(existing, draft);
        var body = new JsonObject(); body.addProperty("id", id); body.addProperty("summary", draft.title());
        body.addProperty("location", draft.location());
        switch (draft.when()) {
            case CalendarEvent.Timed(var from, var to) -> {
                body.add("start", dateTime(from)); body.add("end", dateTime(to));
            }
            case CalendarEvent.AllDay(var from, var to) -> {
                var start = new JsonObject(); start.addProperty("date", from.toString()); body.add("start", start);
                var end = new JsonObject(); end.addProperty("date", to.toString()); body.add("end", end);
            }
        }
        var response = request("POST", events, body, true);
        if (response == null) response = request("GET", eventUrl, null, false); // Duplicate ID after an uncertain earlier insert.
        return matching(response, draft);
    }
    private CalendarEvent matching(JsonObject json, CalendarEvent.Draft draft) throws CalendarException {
        try {
            var event = decode(json, false);
            var actual = event.details();
            if (!actual.title().equals(draft.title()) || !actual.location().equals(draft.location())
                    || !actual.when().getClass().equals(draft.when().getClass())
                    || !actual.when().start(zone).equals(draft.when().start(zone))
                    || !actual.when().end(zone).equals(draft.when().end(zone)))
                throw new CalendarException("Существующее событие отличается от подтверждённого черновика.");
            return event;
        } catch (RuntimeException invalid) { throw new CalendarException("Google Calendar вернул некорректное событие."); }
    }
    private CalendarEvent decode(JsonObject event, boolean forDisplay) {
        var start = event.getAsJsonObject("start"); var end = event.getAsJsonObject("end");
        CalendarEvent.Time when = start.has("date")
                ? new CalendarEvent.AllDay(LocalDate.parse(start.get("date").getAsString()), LocalDate.parse(end.get("date").getAsString()))
                : new CalendarEvent.Timed(CalendarEvent.dateTime(start.get("dateTime").getAsString(), zone),
                        CalendarEvent.dateTime(end.get("dateTime").getAsString(), zone));
        String title = text(event, "summary", "Без названия");
        String location = text(event, "location", "");
        if (forDisplay) {
            title = title.isBlank() ? "Без названия" : title.substring(0, Math.min(title.length(), 200));
            location = location.substring(0, Math.min(location.length(), 500));
        }
        return new CalendarEvent(event.get("id").getAsString(), new CalendarEvent.Draft(title, when, location));
    }
    private static String text(JsonObject json, String field, String fallback) {
        return json.has(field) && !json.get(field).isJsonNull() ? json.get(field).getAsString() : fallback;
    }
    private static JsonObject dateTime(ZonedDateTime value) {
        var result = new JsonObject(); result.addProperty("dateTime", value.toOffsetDateTime().toString());
        result.addProperty("timeZone", value.getZone().getId()); return result;
    }
    private JsonObject request(String method, URI url, JsonObject body, boolean allowAbsent) throws CalendarException, InterruptedException {
        try {
            var builder = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + credentials.token()).header("Content-Type", "application/json");
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
            var response = CalendarHttp.send(http, builder.build());
            int status = response.statusCode();
            if (allowAbsent && (status == 404 && method.equals("GET") || status == 409 && method.equals("POST"))) return null;
            if (status / 100 != 2) throw new CalendarException("Google Calendar HTTP " + status + ". Проверьте доступ к календарю.");
            return JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (CalendarException safe) { throw safe; }
        catch (IOException | RuntimeException failure) { throw new CalendarException("Google Calendar временно недоступен."); }
    }
    private static String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8); }
    @Override public void close() { http.close(); }
}
