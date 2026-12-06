package dev.burmalda.calendar;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One current proposal per session; state changes use the immutable operation ID. */
public interface CalendarDraftStore {
    enum State { DRAFT, WAITING, APPLYING, APPLIED }
    record Pending(UUID id, UUID session, CalendarEvent.Draft draft, Instant expiresAt, State state) {}
    void save(Pending draft) throws CalendarException;
    Optional<Pending> find(UUID session) throws CalendarException;
    void offer(UUID session, UUID task) throws CalendarException;
    boolean wasOfferedBefore(UUID session, UUID id, Instant inputAt) throws CalendarException;
    void applying(UUID session, UUID id) throws CalendarException;
    void applied(UUID session, UUID id) throws CalendarException;
    void cancel(UUID session) throws CalendarException;
}
