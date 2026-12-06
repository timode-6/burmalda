package dev.burmalda.engine;

import dev.burmalda.calendar.*;
import dev.burmalda.contract.*;
import dev.burmalda.mcp.GitHubTools;
import dev.burmalda.reminder.*;
import dev.burmalda.session.MemoryTools;
import dev.burmalda.workspace.WorkspaceTools;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeToolBudgetTest {
    @Test
    void fullToolSetLeavesRoomForBoundedCalendarResults() throws Exception {
        var zone = ZoneId.of("Europe/Minsk");
        PersonalCalendar personal = new PersonalCalendar() {
            public CalendarEvent.Page list(CalendarEvent.Range range, int limit) { throw new AssertionError("No live reads"); }
            public CalendarEvent create(UUID operation, CalendarEvent.Draft draft) { throw new AssertionError("No live writes"); }
        };
        try (var reminders = new ReminderService(null, Optional.empty(), zone, Clock.systemUTC(), Duration.ofSeconds(1));
             var calendar = new CalendarService(personal, null, null, Clock.systemUTC(), zone, false)) {
            var reminderTools = new ReminderTools((session, call) -> call.result(false, "unused"), reminders);
            var memory = new MemoryTools(null, null, reminderTools);
            var calendarTools = new CalendarTools(calendar, memory);
            var github = new GitHubTools(calendarTools, Map.of("BURMALDA_GITHUB_REPO", "team/demo", "GITHUB_MCP_TOKEN", "fixture-token"));
            var tools = new ArrayList<>(WorkspaceTools.TOOLS);
            tools.addAll(reminderTools.definitions()); tools.addAll(memory.definitions(false)); tools.addAll(calendarTools.definitions());
            tools.addAll(github.definitions());
            assertEquals(tools.size(), tools.stream().map(ModelGateway.ToolDefinition::name).distinct().count());
            assertEquals("unused", github.execute(UUID.randomUUID(), new ToolCall("native", "read_file", "{}")).content());
            String instructions = WorkspaceTools.GUIDANCE + ReminderTools.GUIDANCE + CalendarTools.GUIDANCE;
            var history = List.<Message>of(new Message.User("Show my calendar"),
                    new Message.Assistant(null, List.of(new ToolCall("read", "calendar_list", "{}"))),
                    new Message.ToolResult("read", true, "x".repeat(4100)));
            long estimate = ContextWindow.estimate(instructions, history, tools);
            assertTrue(estimate < ContextWindow.DEFAULT_TOKENS - 512, "Native tools and bounded result need " + estimate + " estimated tokens");
        }
    }
}
