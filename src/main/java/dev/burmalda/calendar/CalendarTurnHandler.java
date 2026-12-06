package dev.burmalda.calendar;

import dev.burmalda.contract.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import static dev.burmalda.calendar.CalendarDraftStore.State.DRAFT;

/** Only actual queued owner input can approve; model/tool text never enters this decision path. */
public record CalendarTurnHandler(CalendarService calendar, TurnHandler delegate) implements TurnHandler {
    @Override public List<Message> run(Turn turn, String instructions, List<Message> history, List<ModelGateway.ToolDefinition> tools)
            throws IOException, InterruptedException {
        String input = ((Message.User) history.getLast()).text().strip().toLowerCase(Locale.ROOT);
        var pending = calendar.pending(turn.sessionId());
        if (pending.isPresent() && pending.get().state() != DRAFT && (input.equals("да") || input.equals("нет"))) {
            String answer;
            try { answer = input.equals("да") ? calendar.confirm(turn.sessionId(), turn.receivedAt()) : calendar.cancel(turn.sessionId()); }
            catch (CalendarException failure) { answer = failure.getMessage(); }
            var completed = new ArrayList<>(history);
            completed.add(new Message.Assistant(answer, List.of()));
            return List.copyOf(completed);
        }
        String cancellation = pending.isPresent() ? calendar.cancel(turn.sessionId()) : "";
        var completed = new ArrayList<>(delegate.run(turn, instructions, history, tools));
        var proposed = calendar.pending(turn.sessionId());
        if (proposed.isPresent() && proposed.get().state() == DRAFT) {
            completed.set(completed.size() - 1, new Message.Assistant(calendar.offer(turn.sessionId(), turn.taskId()), List.of()));
        }
        if (pending.isPresent() && pending.get().state() == CalendarDraftStore.State.APPLYING) {
            var answer = (Message.Assistant) completed.getLast();
            completed.set(completed.size() - 1, new Message.Assistant(cancellation + "\n" + answer.text(), List.of()));
        }
        return List.copyOf(completed);
    }
}
