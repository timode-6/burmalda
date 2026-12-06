package dev.burmalda.session;

import dev.burmalda.calendar.*;
import java.sql.*;
import java.time.*;
import java.util.Optional;
import java.util.UUID;

/** Proposals become confirmable only after their canonical question was committed with its task. */
public record PostgresCalendarDraftStore(PostgresSessionStore sessions) implements CalendarDraftStore {
    @Override public void save(Pending pending) throws CalendarException {
        String start;
        String end;
        boolean allDay = pending.draft().when() instanceof CalendarEvent.AllDay;
        if (pending.draft().when() instanceof CalendarEvent.Timed(var from, var to)) {
            start = from.toString(); end = to.toString();
        } else {
            var dates = (CalendarEvent.AllDay) pending.draft().when();
            start = dates.from().toString(); end = dates.to().toString();
        }
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                INSERT INTO calendar_drafts (session_id, id, title, starts_at, ends_at, all_day, location, expires_at, state)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT')
                ON CONFLICT (session_id) DO UPDATE SET id=EXCLUDED.id, title=EXCLUDED.title, starts_at=EXCLUDED.starts_at,
                    ends_at=EXCLUDED.ends_at, all_day=EXCLUDED.all_day, location=EXCLUDED.location,
                    expires_at=EXCLUDED.expires_at, state='DRAFT', origin_task_id=NULL
                """)) {
            query.setObject(1, pending.session()); query.setObject(2, pending.id());
            query.setString(3, pending.draft().title()); query.setString(4, start); query.setString(5, end);
            query.setBoolean(6, allDay); query.setString(7, pending.draft().location());
            query.setObject(8, pending.expiresAt().atOffset(ZoneOffset.UTC)); query.executeUpdate();
        } catch (SQLException failure) { throw unavailable(); }
    }
    @Override public Optional<Pending> find(UUID session) throws CalendarException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("SELECT * FROM calendar_drafts WHERE session_id=?")) {
            query.setObject(1, session);
            try (var row = query.executeQuery()) {
                if (!row.next()) return Optional.empty();
                CalendarEvent.Time when = row.getBoolean("all_day")
                        ? new CalendarEvent.AllDay(LocalDate.parse(row.getString("starts_at")), LocalDate.parse(row.getString("ends_at")))
                        : new CalendarEvent.Timed(ZonedDateTime.parse(row.getString("starts_at")), ZonedDateTime.parse(row.getString("ends_at")));
                return Optional.of(new Pending(row.getObject("id", UUID.class), session,
                        new CalendarEvent.Draft(row.getString("title"), when, row.getString("location")),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant(), State.valueOf(row.getString("state"))));
            }
        } catch (SQLException failure) { throw unavailable(); }
    }
    @Override public void offer(UUID session, UUID task) throws CalendarException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement(
                "UPDATE calendar_drafts SET state='WAITING', origin_task_id=? WHERE session_id=? AND state='DRAFT'")) {
            query.setObject(1, task); query.setObject(2, session);
            if (query.executeUpdate() != 1) throw new CalendarException("Черновик уже изменён.");
        } catch (SQLException failure) { throw unavailable(); }
    }
    @Override public boolean wasOfferedBefore(UUID session, UUID id, Instant inputAt) throws CalendarException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("""
                SELECT 1 FROM calendar_drafts d JOIN tasks t ON t.id=d.origin_task_id AND t.session_id=d.session_id
                WHERE d.session_id=? AND d.id=? AND d.state IN ('WAITING','APPLYING')
                    AND t.status='SUCCEEDED' AND t.finished_at <= ?
                """)) {
            query.setObject(1, session); query.setObject(2, id); query.setObject(3, inputAt.atOffset(ZoneOffset.UTC));
            try (var rows = query.executeQuery()) { return rows.next(); }
        } catch (SQLException failure) { throw unavailable(); }
    }
    @Override public void applying(UUID session, UUID id) throws CalendarException { state(session, id, State.APPLYING); }
    @Override public void applied(UUID session, UUID id) throws CalendarException { state(session, id, State.APPLIED); }
    private void state(UUID session, UUID id, State state) throws CalendarException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement(
                "UPDATE calendar_drafts SET state=? WHERE session_id=? AND id=? AND state IN ('WAITING','APPLYING')")) {
            query.setString(1, state.name()); query.setObject(2, session); query.setObject(3, id);
            if (query.executeUpdate() != 1) throw new CalendarException("Черновик уже изменён.");
        } catch (SQLException failure) { throw unavailable(); }
    }
    @Override public void cancel(UUID session) throws CalendarException {
        try (var connection = sessions.connect(); var query = connection.prepareStatement("DELETE FROM calendar_drafts WHERE session_id=?")) {
            query.setObject(1, session); query.executeUpdate();
        } catch (SQLException failure) { throw unavailable(); }
    }
    private static CalendarException unavailable() { return new CalendarException("Хранилище черновиков временно недоступно."); }
}
