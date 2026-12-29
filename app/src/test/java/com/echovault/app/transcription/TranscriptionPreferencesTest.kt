package com.echovault.app.transcription

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TranscriptionPreferencesTest {
    private lateinit var preferences: TranscriptionPreferences

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("transcription_preferences", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        preferences = TranscriptionPreferences(context)
    }

    @Test
    fun defaultsToChargingAndPersistsExplicitModes() {
        assertEquals(AutoTranscribeMode.WHILE_CHARGING, preferences.autoTranscribeMode())

        listOf(
            AutoTranscribeMode.OFF,
            AutoTranscribeMode.ANYTIME,
            AutoTranscribeMode.WHILE_CHARGING,
        ).forEach { mode ->
            preferences.setAutoTranscribeMode(mode)
            assertEquals(mode, TranscriptionPreferences(RuntimeEnvironment.getApplication()).autoTranscribeMode())
        }
    }

    @Test
    fun unknownStoredModeFallsBackToSafeDefault() {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("transcription_preferences", Context.MODE_PRIVATE)
            .edit()
            .putString("auto_transcribe_mode", "future-mode")
            .commit()

        assertEquals(AutoTranscribeMode.WHILE_CHARGING, preferences.autoTranscribeMode())
    }

    @Test
    fun enabledSinceIsRecordedAndResetWhenAutomaticTranscriptionIsDisabled() {
        var now = 1_000L
        preferences = TranscriptionPreferences(RuntimeEnvironment.getApplication()) { now }

        assertEquals(1_000L, preferences.autoTranscribeEnabledSinceMillis())
        now = 2_000L
        preferences.setAutoTranscribeMode(AutoTranscribeMode.ANYTIME)
        assertEquals(1_000L, preferences.autoTranscribeEnabledSinceMillis())

        preferences.setAutoTranscribeMode(AutoTranscribeMode.OFF)
        assertEquals(null, preferences.autoTranscribeEnabledSinceMillis())
        now = 3_000L
        preferences.setAutoTranscribeMode(AutoTranscribeMode.WHILE_CHARGING)
        assertEquals(3_000L, preferences.autoTranscribeEnabledSinceMillis())
    }
}
