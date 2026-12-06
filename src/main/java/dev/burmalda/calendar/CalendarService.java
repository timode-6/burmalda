package dev.burmalda.calendar;

import java.time.*;
import java.util.Optional;
import java.util.UUID;
import static dev.burmalda.calendar.CalendarDraftStore.State.*;

/** Calendar rules and consent. Called only by the single session worker. */
public final class CalendarService implements AutoCloseable {
    private final PersonalCalendar personal;
    private final CalendarReader external;
    private final CalendarDraftStore drafts;
    private final Clock clock;
    private final ZoneId zone;
    private final boolean readOnly;

    public CalendarService(PersonalCalendar personal, CalendarReader external, CalendarDraftStore drafts,
                           Clock clock, ZoneId zone, boolean readOnly) {
        this.personal = personal; this.external = external; this.drafts = drafts;
        this.clock = clock; this.zone = zone; this.readOnly = readOnly;
    }
    public ZoneId zone() { return zone; }
    public boolean writable() { return personal != null && !readOnly; }
    public boolean enabled() { return personal != null || external != null; }
    public CalendarEvent.Page list(CalendarEvent.Source source, CalendarEvent.Range range) throws CalendarException, InterruptedException {
        var reader = source == CalendarEvent.Source.PERSONAL ? personal : external;
        if (reader == null) throw new CalendarException("Этот календарь не настроен.");
        return reader.list(range, 20);
    }
    public CalendarDraftStore.Pending propose(UUID session, CalendarEvent.Draft draft) throws CalendarException {
        requireWrite();
        var pending = new CalendarDraftStore.Pending(UUID.randomUUID(), session, draft, clock.instant().plusSeconds(600), DRAFT);
        drafts.save(pending);
        return pending;
    }
    public Optional<CalendarDraftStore.Pending> pending(UUID session) throws CalendarException {
        return drafts.find(session).filter(p -> p.state() != APPLIED);
    }
    public String offer(UUID session, UUID task) throws CalendarException {
        var pending = pending(session).orElseThrow();
        drafts.offer(session, task);
        var draft = pending.draft();
        String time = switch (draft.when()) {
            case CalendarEvent.Timed(var from, var to) -> from + " — " + to;
            case CalendarEvent.AllDay(var from, var to) -> from + " — " + to + " (весь день; дата окончания не включается)";
        };
        return "Создать в Google Calendar «" + draft.title() + "»?\n" + time + "\nЧасовой пояс: " + zone
                + (draft.location().isBlank() ? "" : "\nМесто: " + draft.location())
                + "\nОтветьте «да» или «нет» в течение 10 минут. Другой ответ отменит этот черновик.";
    }
    public String confirm(UUID session, Instant inputAt) throws CalendarException, InterruptedException {
        requireWrite();
        var pending = pending(session).orElseThrow(() -> new CalendarException("Нет ожидающего подтверждения."));
        if (!pending.expiresAt().isAfter(clock.instant()) || !drafts.wasOfferedBefore(session, pending.id(), inputAt)) {
            String cancelled = cancel(session);
            throw new CalendarException("Предложение устарело или не было успешно показано. Повторите запрос."
                    + (pending.state() == APPLYING ? " " + cancelled : ""));
        }
        drafts.applying(session, pending.id());
        try {
            var event = personal.create(pending.id(), pending.draft());
            drafts.applied(session, pending.id());
            return "Событие «" + event.details().title() + "» создано в Google Calendar.";
        } catch (CalendarException uncertain) {
            throw new CalendarException("Не удалось подтвердить результат записи: " + uncertain.getMessage()
                    + " Ответьте «да» для проверки того же события или проверьте Google Calendar.");
        }
    }
    public String cancel(UUID session) throws CalendarException {
        boolean uncertain = pending(session).map(p -> p.state() == APPLYING).orElse(false);
        drafts.cancel(session);
        return uncertain ? "Повтор отменён. Ранее отправленное событие могло создаться; проверьте Google Calendar." : "Черновик отменён.";
    }
    private void requireWrite() throws CalendarException {
        if (!writable()) throw new CalendarException("Запись в личный календарь не настроена или отключена в этом режиме.");
    }
    @Override public void close() {
        try { if (personal != null) personal.close(); }
        finally { if (external != null) external.close(); }
    }
}
