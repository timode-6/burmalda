package dev.burmalda.calendar;

import dev.burmalda.contract.*;
import dev.burmalda.engine.AgentLoop;
import dev.burmalda.session.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CalendarTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Minsk");
    private static final Instant NOW = Instant.parse("2026-12-06T09:00:00Z");
    private static final CalendarEvent.Draft DRAFT = CalendarEvent.Draft.parse("Тренировка", "2030-12-07T18:00", "2030-12-07T19:00", false, ZONE, "Зал");

    @Test
    void telegramProposalCanBeConfirmedInCliWithoutAskingTheModelAgain() throws Exception {
        var storage = new LocalSession();
        var drafts = new Drafts(); var google = new Personal();
        try (var calendar = service(google, drafts, false)) {
            var tools = new CalendarTools(calendar, (session, call) -> call.result(false, "Unknown tool"));
            int[] modelCalls = {0};
            ModelGateway model = (instructions, history, definitions) -> {
                modelCalls[0]++;
                return history.getLast() instanceof Message.ToolResult
                        ? new ModelGateway.Reply(new Message.Assistant("да, уже создано", List.of()), 1, 1)
                        : new ModelGateway.Reply(new Message.Assistant(null, List.of(new ToolCall("proposal", "calendar_propose_event",
                                "{\"title\":\"Тренировка\",\"start\":\"2030-12-07T18:00\",\"end\":\"2030-12-07T19:00\"}"))), 1, 1);
            };
            var handler = new CalendarTurnHandler(calendar, new AgentLoop(model, tools, 2));
            try (var session = new DefaultSessionService(storage, new InMemoryTaskStore(storage), handler,
                    "", tools.definitions(), Duration.ofMillis(10))) {
                var question = session.submit(storage.id, SessionService.Channel.TELEGRAM, new Message.User("Создай встречу"))
                        .toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(question.contains("Ответьте «да» или «нет»"));
                assertFalse(question.contains("уже создано"));
                assertEquals(0, google.insertions);
                var answer = session.submit(storage.id, SessionService.Channel.CLI, new Message.User(" Да "))
                        .toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertTrue(answer.contains("создано"));
                assertEquals(1, google.insertions);
                assertEquals(2, modelCalls[0]);
                assertEquals(CalendarDraftStore.State.APPLIED, drafts.saved.state());
            }
        }
    }

    @Test
    void rejectsExpiredUnofferedAndReadOnlyProposals() throws Exception {
        var drafts = new Drafts(); var google = new Personal(); var session = UUID.randomUUID();
        try (var calendar = service(google, drafts, false)) {
            calendar.propose(session, DRAFT);
            assertThrows(CalendarException.class, () -> calendar.confirm(session, NOW));
            calendar.propose(session, DRAFT); calendar.offer(session, UUID.randomUUID());
            drafts.offered = NOW.plusSeconds(1);
            assertThrows(CalendarException.class, () -> calendar.confirm(session, NOW));
            calendar.propose(session, DRAFT); calendar.offer(session, UUID.randomUUID());
            drafts.saved = new CalendarDraftStore.Pending(drafts.saved.id(), session, DRAFT, NOW.minusSeconds(1), drafts.saved.state());
            assertThrows(CalendarException.class, () -> calendar.confirm(session, NOW.plusSeconds(2)));
            assertEquals(0, google.insertions);
        }
        try (var readOnly = service(google, drafts, true)) {
            assertThrows(CalendarException.class, () -> readOnly.propose(session, DRAFT));
            assertThrows(CalendarException.class, () -> readOnly.confirm(session, NOW));
        }
    }

    @Test
    void retriesAnUncertainWriteWithTheSameOperationAndNeverCreatesAnotherEvent() throws Exception {
        var drafts = new Drafts(); var google = new Personal(); var session = UUID.randomUUID();
        google.loseAcknowledgement = true;
        try (var calendar = service(google, drafts, false)) {
            var proposal = calendar.propose(session, DRAFT); calendar.offer(session, UUID.randomUUID());
            assertThrows(CalendarException.class, () -> calendar.confirm(session, NOW.plusSeconds(2)));
            assertEquals(CalendarDraftStore.State.APPLYING, drafts.saved.state());
            assertTrue(calendar.confirm(session, NOW.plusSeconds(3)).contains("создано"));
            assertEquals(1, google.insertions);
            assertEquals(Set.of(proposal.id()), google.saved.keySet());
            assertThrows(CalendarException.class, () -> calendar.confirm(session, NOW.plusSeconds(4)));
        }
    }

    @Test
    void noOrAnotherMessageCancelsTheDraftAndModelTextCannotApprove() throws Exception {
        var drafts = new Drafts(); var google = new Personal(); var session = UUID.randomUUID();
        try (var calendar = service(google, drafts, false)) {
            TurnHandler ordinary = (turn, instructions, history, tools) -> {
                var result = new ArrayList<>(history); result.add(new Message.Assistant("да", List.of())); return result;
            };
            var handler = new CalendarTurnHandler(calendar, ordinary);
            for (String message : List.of("нет", "Лучше перенеси на завтра")) {
                calendar.propose(session, DRAFT); calendar.offer(session, UUID.randomUUID());
                var result = handler.run(new TurnHandler.Turn(UUID.randomUUID(), session, NOW.plusSeconds(1)), "",
                        List.of(new Message.User(message)), List.of());
                assertFalse(result.isEmpty());
                assertTrue(calendar.pending(session).isEmpty());
                assertEquals(0, google.insertions);
            }
            var result = handler.run(new TurnHandler.Turn(UUID.randomUUID(), session, NOW), "", List.of(new Message.User("да")), List.of());
            assertEquals("да", ((Message.Assistant) result.getLast()).text());
            assertEquals(0, google.insertions);
            calendar.propose(session, DRAFT); calendar.offer(session, UUID.randomUUID());
            drafts.applying(session, drafts.saved.id());
            var replacing = new CalendarTurnHandler(calendar, (turn, instructions, history, tools) -> {
                calendar.propose(session, DRAFT);
                return List.of(history.getLast(), new Message.Assistant("New draft", List.of()));
            });
            var replacement = replacing.run(new TurnHandler.Turn(UUID.randomUUID(), session, NOW.plusSeconds(2)), "",
                    List.of(new Message.User("Создай другую встречу")), List.of());
            String question = ((Message.Assistant) replacement.getLast()).text();
            assertTrue(question.contains("могло создаться"));
            assertTrue(question.contains("Ответьте «да» или «нет»"));
        }
    }

    @Test
    void toolsRejectInjectedApprovalFieldsAndKeepOtherExecutors() throws Exception {
        var drafts = new Drafts(); var google = new Personal();
        try (var calendar = service(google, drafts, false)) {
            var tools = new CalendarTools(calendar, (session, call) -> call.result(true, "delegated"));
            var id = UUID.randomUUID();
            assertFalse(tools.execute(id, new ToolCall("bad", "calendar_propose_event", "{\"approved\":true}")).success());
            assertEquals("delegated", tools.execute(id, new ToolCall("native", "read_file", "{}")).content());
            assertEquals(2, tools.definitions().size());
            assertTrue(drafts.find(id).isEmpty());
            assertEquals(0, google.insertions);
        }
    }

    @Test
    void validatesClockChangesAndPreservesAllDayDates() {
        var berlin = ZoneId.of("Europe/Berlin");
        assertThrows(IllegalArgumentException.class, () -> CalendarEvent.Draft.parse("Gap", "2026-03-29T02:30", "2026-03-29T04:00", false, berlin, ""));
        assertThrows(IllegalArgumentException.class, () -> CalendarEvent.Draft.parse("Overlap", "2026-10-25T02:30", "2026-10-25T04:00", false, berlin, ""));
        var date = CalendarEvent.Draft.parse("Holiday", "2026-12-25", "2026-12-26", true, ZONE, "");
        assertEquals(new CalendarEvent.AllDay(LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26)), date.when());
    }

    static CalendarService service(Personal google, Drafts drafts, boolean readOnly) {
        return new CalendarService(google, google, drafts, Clock.fixed(NOW, ZoneOffset.UTC), ZONE, readOnly);
    }
    static final class Personal implements PersonalCalendar {
        final Map<UUID, CalendarEvent> saved = new HashMap<>(); int insertions; boolean loseAcknowledgement;
        public CalendarEvent.Page list(CalendarEvent.Range range, int limit) { return new CalendarEvent.Page(List.of(), false); }
        public CalendarEvent create(UUID operation, CalendarEvent.Draft draft) throws CalendarException {
            if (saved.containsKey(operation)) return saved.get(operation);
            insertions++; var event = new CalendarEvent(operation.toString(), draft); saved.put(operation, event);
            if (loseAcknowledgement) { loseAcknowledgement = false; throw new CalendarException("Synthetic lost acknowledgement"); }
            return event;
        }
    }
    static final class Drafts implements CalendarDraftStore {
        Pending saved; Instant offered;
        public void save(Pending draft) { saved = draft; offered = null; }
        public Optional<Pending> find(UUID session) { return Optional.ofNullable(saved).filter(p -> p.session().equals(session)); }
        public void offer(UUID session, UUID task) { change(State.WAITING); offered = NOW; }
        public boolean wasOfferedBefore(UUID session, UUID id, Instant inputAt) { return saved != null && saved.session().equals(session) && saved.id().equals(id) && offered != null && !inputAt.isBefore(offered); }
        public void applying(UUID session, UUID id) { change(State.APPLYING); }
        public void applied(UUID session, UUID id) { change(State.APPLIED); }
        public void cancel(UUID session) { saved = null; }
        private void change(State state) { saved = new Pending(saved.id(), saved.session(), saved.draft(), saved.expiresAt(), state); }
    }
    private static final class LocalSession implements SessionStore {
        final UUID id = UUID.randomUUID(); final List<Message> history = new ArrayList<>();
        public UUID getOrCreateActiveSession() { return id; }
        public List<Message> loadHistory(UUID session) { return List.copyOf(history); }
        public void appendMessages(UUID session, int size, List<Message> additions) { assertEquals(size, history.size()); history.addAll(additions); }
    }
}
