package dev.burmalda.reminder;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReminderTest {
    @Test
    void dailyRepeatKeepsLocalTimeAcrossDaylightSavingAndSkipsMissedDays() {
        var schedule = new Reminder.Schedule(LocalDateTime.parse("2026-03-28T09:00"),
                ZoneId.of("Europe/Paris"), Reminder.Recurrence.DAILY);
        assertEquals(Instant.parse("2026-03-28T08:00:00Z"), schedule.firstRun());
        assertEquals(Instant.parse("2026-03-29T07:00:00Z"), schedule.nextAfter(schedule.firstRun()).orElseThrow());
        assertEquals(Instant.parse("2026-04-04T07:00:00Z"),
                schedule.nextAfter(Instant.parse("2026-04-03T22:00:00Z")).orElseThrow());
    }

    @Test
    void weeklyRepeatKeepsWeekdayAndOnceHasNoNextOccurrence() {
        var weekly = new Reminder.Schedule(LocalDateTime.parse("2026-12-07T19:00"),
                ZoneId.of("Europe/Minsk"), Reminder.Recurrence.WEEKLY);
        assertEquals(Instant.parse("2026-12-14T16:00:00Z"),
                weekly.nextAfter(Instant.parse("2026-12-08T10:00:00Z")).orElseThrow());
        var once = new Reminder.Schedule(weekly.startsAt(), weekly.zone(), Reminder.Recurrence.ONCE);
        assertTrue(once.nextAfter(once.firstRun()).isEmpty());
    }

    @Test
    void rejectsAmbiguousInitialTimeAndResolvesFutureGapsWithoutPermanentDrift() {
        var zone = ZoneId.of("Europe/Paris");
        for (String at : new String[]{"2026-03-29T02:30", "2026-10-25T02:30"}) {
            var schedule = new Reminder.Schedule(LocalDateTime.parse(at), zone, Reminder.Recurrence.ONCE);
            assertThrows(IllegalArgumentException.class, schedule::firstRun);
        }
        var daily = new Reminder.Schedule(LocalDateTime.parse("2026-03-28T02:30"), zone, Reminder.Recurrence.DAILY);
        var onGapDay = daily.nextAfter(daily.firstRun()).orElseThrow();
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), onGapDay);
        assertEquals(Instant.parse("2026-03-30T00:30:00Z"), daily.nextAfter(onGapDay).orElseThrow());
    }
}
