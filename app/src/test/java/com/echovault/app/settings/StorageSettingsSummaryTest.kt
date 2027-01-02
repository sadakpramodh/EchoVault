package com.echovault.app.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageSettingsSummaryTest {
    @Test
    fun scheduledReminderSummaryDescribesDailyPromptAndResumeReminder() {
        assertEquals(
            "Daily prompt · 07:30 · Resume reminder on",
            scheduledRemindersSummary(
                scheduledPromptEnabled = true,
                minuteOfDay = 7 * 60 + 30,
                resumeAfterRestart = true,
            ),
        )
    }

    @Test
    fun disabledRemindersHaveACompactOffSummary() {
        assertEquals(
            "Daily prompt off · Resume reminder off",
            scheduledRemindersSummary(
                scheduledPromptEnabled = false,
                minuteOfDay = 8 * 60,
                resumeAfterRestart = false,
            ),
        )
    }
}
