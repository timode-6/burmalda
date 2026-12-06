package dev.burmalda.calendar;

public interface CalendarReader extends AutoCloseable {
    CalendarEvent.Page list(CalendarEvent.Range range, int limit) throws CalendarException, InterruptedException;
    @Override default void close() { /* Fake readers may own no resources. */ }
}
