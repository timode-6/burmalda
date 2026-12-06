package dev.burmalda.calendar;

import java.io.IOException;

/** Safe owner-facing error; provider response bodies and credentials must never be included. */
public final class CalendarException extends IOException {
    @java.io.Serial private static final long serialVersionUID = 1L;
    public CalendarException(String message) { super(message); }
}
