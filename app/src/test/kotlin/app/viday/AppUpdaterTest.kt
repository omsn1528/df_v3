package app.viday

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun snoozeUntilRespectsLaterTomorrowThreeDaysAndNextWeek() {
        val now = 1_700_000_000_000L
        assertEquals(now + 12L * 3_600_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.LATER, now))
        assertEquals(now + 24L * 3_600_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.TOMORROW, now))
        assertEquals(now + 3L * 86_400_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.THREE_DAYS, now))
        assertEquals(now + 7L * 86_400_000L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.NEXT_WEEK, now))
        assertEquals(0L, UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.SKIP_VERSION, now))
    }

    @Test
    fun nextWeekReminderSuppressesDailyPromptsIncludingNewBuildsUntilSevenDaysPass() {
        val day0 = 1_700_000_000_000L
        val until = UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.NEXT_WEEK, day0)

        // Day 1, Day 3, Day 6: remain quiet even if CI pushes build 111
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 1L * 86_400_000L, until, 0L, -1L, 110L))
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 3L * 86_400_000L, until, 0L, -1L, 111L))
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(day0 + 7L * 86_400_000L - 1_000L, until, 0L, -1L, 111L))

        // Day 7 arrives: popup resumes automatically
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(until, until, 0L, -1L, 111L))
    }

    @Test
    fun tomorrowReminderSuppressesUntilTwentyFourHoursElapsed() {
        val t0 = 1_700_000_000_000L
        val until = UpdateSnoozePolicy.snoozeUntilFor(UpdateReminder.TOMORROW, t0)

        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(t0 + 23L * 3_600_000L, until, 0L, -1L, 110L))
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(t0 + 24L * 3_600_000L, until, 0L, -1L, 110L))
    }

    @Test
    fun skipVersionBlocksCurrentReleaseUntilStrictlyNewerVersionAppears() {
        val now = 1_700_000_000_000L
        assertTrue(UpdateSnoozePolicy.shouldSuppressAutoPrompt(now, 0L, skippedVersionCode = 110L, -1L, remoteVersionCode = 110L))
        assertFalse(UpdateSnoozePolicy.shouldSuppressAutoPrompt(now, 0L, skippedVersionCode = 110L, -1L, remoteVersionCode = 111L))
    }
}
