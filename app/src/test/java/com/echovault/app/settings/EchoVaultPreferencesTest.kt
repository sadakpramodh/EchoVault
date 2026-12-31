package com.echovault.app.settings

import android.content.Context
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EchoVaultPreferencesTest {
    private lateinit var preferences: EchoVaultPreferences

    @Before
    fun setUp() {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("echovault_settings", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        preferences = EchoVaultPreferences(RuntimeEnvironment.getApplication())
    }

    @Test
    fun retentionDefaultsToKeepingEverythingAndPersistsExplicitLimit() {
        assertNull(preferences.retentionDays())
        preferences.setRetentionDays(30)
        assertEquals(30, EchoVaultPreferences(RuntimeEnvironment.getApplication()).retentionDays())
        preferences.setRetentionDays(null)
        assertNull(preferences.retentionDays())
    }

    @Test(expected = IllegalArgumentException::class)
    fun retentionRejectsZeroDays() {
        preferences.setRetentionDays(0)
    }

    @Test
    fun scheduledPromptDefaultsOffAndUsesDailyTime() {
        assertFalse(preferences.scheduledDailyPromptEnabled())
        assertEquals(8 * 60, preferences.scheduledDailyPromptMinuteOfDay())
        preferences.setScheduledDailyPrompt(enabled = true, minuteOfDay = 7 * 60 + 30)
        assertTrue(EchoVaultPreferences(RuntimeEnvironment.getApplication()).scheduledDailyPromptEnabled())
        assertEquals(7 * 60 + 30, preferences.scheduledDailyPromptMinuteOfDay())
    }

    @Test
    fun dailyExportRequiresAndPersistsChosenFolder() {
        assertFalse(preferences.dailyTranscriptExportEnabled())
        try {
            preferences.setDailyTranscriptExportEnabled(true)
            throw AssertionError("Export was enabled without a selected folder.")
        } catch (_: IllegalArgumentException) {
            // Expected: the system folder picker must provide the destination first.
        }
        val folder = Uri.parse("content://com.example.documents/tree/primary%3AEchoVault")
        preferences.setDailyTranscriptExportFolder(folder)
        preferences.setDailyTranscriptExportEnabled(true)

        assertEquals(folder, EchoVaultPreferences(RuntimeEnvironment.getApplication()).dailyTranscriptExportFolder())
        assertTrue(preferences.dailyTranscriptExportEnabled())
    }

    @Test
    fun retentionRemindersPersistPerSessionAndResetWhenPolicyChanges() {
        preferences.setRetentionDays(30)
        preferences.markRetentionReminderSent("session-1", 1234L)
        assertEquals(1234L, preferences.retentionReminderAtMillis("session-1"))

        preferences.setRetentionDays(14)

        assertNull(preferences.retentionReminderAtMillis("session-1"))
        preferences.markDayArchived("2026-01-01")
        assertTrue(preferences.isDayArchived("2026-01-01"))
        assertFalse(preferences.isDayArchived("2026-01-02"))
    }
}
