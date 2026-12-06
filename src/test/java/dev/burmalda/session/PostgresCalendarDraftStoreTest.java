package dev.burmalda.session;

import dev.burmalda.calendar.*;
import dev.burmalda.contract.Message;
import dev.burmalda.contract.SessionService.Channel;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "BURMALDA_DB_TESTS", matches = "true")
class PostgresCalendarDraftStoreTest {
    @Test
    void consentRequiresACommittedQuestionAndSurvivesReopeningWithoutCrossSessionAccess() throws Exception {
        try (var db = new PostgresTestDatabase(); var tasks = new PostgresTaskStore(db.sessions)) {
            tasks.start(db.session);
            var task = db.task(Channel.TELEGRAM, "Synthetic calendar proposal");
            tasks.enqueue(task); tasks.claimNext().orElseThrow();
            var store = new PostgresCalendarDraftStore(db.sessions);
            var draft = CalendarEvent.Draft.parse("Synthetic meeting", "2030-12-07T18:00", "2030-12-07T19:00", false, ZoneId.of("Europe/Minsk"), "Room");
            var id = UUID.randomUUID();
            store.save(new CalendarDraftStore.Pending(id, db.session, draft, Instant.now().plusSeconds(600), CalendarDraftStore.State.DRAFT));
            store.offer(db.session, task.id());
            assertFalse(store.wasOfferedBefore(db.session, id, Instant.now().plusSeconds(10)));
            tasks.complete(task, 0, List.of(task.message(), new Message.Assistant("Synthetic exact question", List.of())));
            var reopened = new PostgresCalendarDraftStore(db.sessions);
            assertEquals(draft, reopened.find(db.session).orElseThrow().draft());
            assertTrue(reopened.wasOfferedBefore(db.session, id, Instant.now().plusSeconds(10)));
            assertFalse(reopened.wasOfferedBefore(db.session, id, Instant.EPOCH));
            assertFalse(reopened.wasOfferedBefore(UUID.randomUUID(), id, Instant.now().plusSeconds(10)));
            reopened.applying(db.session, id); reopened.applied(db.session, id);
            assertThrows(CalendarException.class, () -> reopened.applying(db.session, id));
            assertEquals(CalendarDraftStore.State.APPLIED, reopened.find(db.session).orElseThrow().state());
        }
    }
}
