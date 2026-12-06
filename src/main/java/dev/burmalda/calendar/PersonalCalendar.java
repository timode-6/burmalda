package dev.burmalda.calendar;

import java.util.UUID;

public interface PersonalCalendar extends CalendarReader {
    /** Reconcile an earlier attempt with this ID before attempting another insertion. */
    CalendarEvent create(UUID operationId, CalendarEvent.Draft draft) throws CalendarException, InterruptedException;
}
