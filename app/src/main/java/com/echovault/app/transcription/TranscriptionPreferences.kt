package com.echovault.app.transcription

import android.content.Context
import java.io.IOException

internal enum class AutoTranscribeMode {
    OFF,
    WHILE_CHARGING,
    ANYTIME,
}

internal class TranscriptionPreferences(
    context: Context,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun autoTranscribeMode(): AutoTranscribeMode {
        val value = preferences.getString(AUTO_TRANSCRIBE_MODE_KEY, null)
            ?: return DEFAULT_AUTO_TRANSCRIBE_MODE
        return AutoTranscribeMode.entries.firstOrNull { it.name == value }
            ?: DEFAULT_AUTO_TRANSCRIBE_MODE
    }

    fun autoTranscribeEnabledSinceMillis(): Long? {
        if (autoTranscribeMode() == AutoTranscribeMode.OFF) return null
        val saved = preferences.getLong(AUTO_TRANSCRIBE_ENABLED_SINCE_KEY, -1L)
        if (saved >= 0) return saved
        val createdAt = nowMillis().coerceAtLeast(0)
        if (!preferences.edit().putLong(AUTO_TRANSCRIBE_ENABLED_SINCE_KEY, createdAt).commit()) {
            throw IOException("Auto-transcription start time could not be saved.")
        }
        return createdAt
    }

    fun setAutoTranscribeMode(mode: AutoTranscribeMode) {
        val edit = preferences.edit().putString(AUTO_TRANSCRIBE_MODE_KEY, mode.name)
        if (mode == AutoTranscribeMode.OFF) {
            edit.remove(AUTO_TRANSCRIBE_ENABLED_SINCE_KEY)
        } else if (!preferences.contains(AUTO_TRANSCRIBE_ENABLED_SINCE_KEY)) {
            edit.putLong(AUTO_TRANSCRIBE_ENABLED_SINCE_KEY, nowMillis().coerceAtLeast(0))
        }
        if (!edit.commit()) {
            throw IOException("Auto-transcription preference could not be saved.")
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "transcription_preferences"
        const val AUTO_TRANSCRIBE_MODE_KEY = "auto_transcribe_mode"
        const val AUTO_TRANSCRIBE_ENABLED_SINCE_KEY = "auto_transcribe_enabled_since"
        val DEFAULT_AUTO_TRANSCRIBE_MODE = AutoTranscribeMode.WHILE_CHARGING
    }
}
