package com.echovault.app.settings

import android.content.Context
import android.net.Uri
import java.io.IOException

internal class EchoVaultPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun retentionDays(): Int? =
        preferences.getInt(KEY_RETENTION_DAYS, KEEP_EVERYTHING).takeIf { it in MIN_RETENTION_DAYS..MAX_RETENTION_DAYS }

    fun setRetentionDays(days: Int?) {
        require(days == null || days in MIN_RETENTION_DAYS..MAX_RETENTION_DAYS) {
            "Retention must keep everything or use between $MIN_RETENTION_DAYS and $MAX_RETENTION_DAYS days."
        }
        val value = days ?: KEEP_EVERYTHING
        val editor = preferences.edit().putInt(KEY_RETENTION_DAYS, value)
        if (retentionDays() != days) {
            preferences.all.keys
                .filter { it.startsWith(KEY_RETENTION_REMINDER_AT_PREFIX) }
                .forEach(editor::remove)
        }
        commit(editor)
    }

    fun deletionReminderEnabled(): Boolean =
        preferences.getBoolean(KEY_DELETION_REMINDER_ENABLED, true)

    fun setDeletionReminderEnabled(enabled: Boolean) {
        commit(preferences.edit().putBoolean(KEY_DELETION_REMINDER_ENABLED, enabled))
    }

    fun dailyTranscriptExportFolder(): Uri? =
        preferences.getString(KEY_DAILY_EXPORT_FOLDER, null)?.let(Uri::parse)

    fun setDailyTranscriptExportFolder(uri: Uri?) {
        val editor = preferences.edit()
        if (uri == null) {
            editor.remove(KEY_DAILY_EXPORT_FOLDER)
            editor.putBoolean(KEY_DAILY_EXPORT_ENABLED, false)
        } else {
            editor.putString(KEY_DAILY_EXPORT_FOLDER, uri.toString())
        }
        commit(editor)
    }

    fun dailyTranscriptExportEnabled(): Boolean =
        preferences.getBoolean(KEY_DAILY_EXPORT_ENABLED, false)

    fun setDailyTranscriptExportEnabled(enabled: Boolean) {
        require(!enabled || dailyTranscriptExportFolder() != null) {
            "Choose an export folder before enabling daily transcript export."
        }
        commit(preferences.edit().putBoolean(KEY_DAILY_EXPORT_ENABLED, enabled))
    }

    fun dailyTranscriptExportEnabledSinceMillis(): Long? =
        preferences.getLong(KEY_DAILY_EXPORT_ENABLED_SINCE_MILLIS, -1L).takeIf { it >= 0 }

    fun setDailyTranscriptExportEnabledSinceMillis(timestampMillis: Long?) {
        val editor = preferences.edit()
        if (timestampMillis == null) editor.remove(KEY_DAILY_EXPORT_ENABLED_SINCE_MILLIS)
        else {
            require(timestampMillis >= 0) { "Export start time cannot be negative." }
            editor.putLong(KEY_DAILY_EXPORT_ENABLED_SINCE_MILLIS, timestampMillis)
        }
        commit(editor)
    }

    fun lastDailyTranscriptExportDate(): String? =
        preferences.getString(KEY_LAST_DAILY_EXPORT_DATE, null)

    fun setLastDailyTranscriptExportDate(date: String?) {
        val editor = preferences.edit()
        if (date == null) editor.remove(KEY_LAST_DAILY_EXPORT_DATE)
        else editor.putString(KEY_LAST_DAILY_EXPORT_DATE, date)
        commit(editor)
    }

    fun scheduledDailyPromptEnabled(): Boolean =
        preferences.getBoolean(KEY_SCHEDULED_DAILY_PROMPT_ENABLED, false)

    fun scheduledDailyPromptMinuteOfDay(): Int =
        preferences.getInt(KEY_SCHEDULED_DAILY_PROMPT_MINUTE, DEFAULT_SCHEDULE_MINUTE_OF_DAY)
            .coerceIn(0, MINUTES_PER_DAY - 1)

    fun setScheduledDailyPrompt(enabled: Boolean, minuteOfDay: Int = scheduledDailyPromptMinuteOfDay()) {
        require(minuteOfDay in 0 until MINUTES_PER_DAY) { "Scheduled time must be within the day." }
        commit(
            preferences.edit()
                .putBoolean(KEY_SCHEDULED_DAILY_PROMPT_ENABLED, enabled)
                .putInt(KEY_SCHEDULED_DAILY_PROMPT_MINUTE, minuteOfDay),
        )
    }

    fun resumeAfterRestartEnabled(): Boolean =
        preferences.getBoolean(KEY_RESUME_AFTER_RESTART, false)

    fun setResumeAfterRestartEnabled(enabled: Boolean) {
        commit(preferences.edit().putBoolean(KEY_RESUME_AFTER_RESTART, enabled))
    }

    fun aiDiaryEnabled(): Boolean =
        preferences.getBoolean(KEY_AI_DIARY_ENABLED, false)

    fun setAiDiaryEnabled(enabled: Boolean) {
        commit(preferences.edit().putBoolean(KEY_AI_DIARY_ENABLED, enabled))
    }

    fun retentionReminderAtMillis(sessionId: String): Long? =
        preferences.getLong("$KEY_RETENTION_REMINDER_AT_PREFIX$sessionId", -1L).takeIf { it >= 0 }

    fun markRetentionReminderSent(sessionId: String, atMillis: Long) {
        require(atMillis >= 0) { "Reminder timestamp cannot be negative." }
        commit(preferences.edit().putLong("$KEY_RETENTION_REMINDER_AT_PREFIX$sessionId", atMillis))
    }

    fun clearRetentionReminder(sessionId: String) {
        commit(preferences.edit().remove("$KEY_RETENTION_REMINDER_AT_PREFIX$sessionId"))
    }

    fun markDayArchived(day: String) {
        val updated = preferences.getStringSet(KEY_ARCHIVED_DAYS, emptySet())
            .orEmpty()
            .toMutableSet()
            .apply { add(day) }
        commit(preferences.edit().putStringSet(KEY_ARCHIVED_DAYS, updated))
    }

    fun isDayArchived(day: String): Boolean =
        day in preferences.getStringSet(KEY_ARCHIVED_DAYS, emptySet()).orEmpty()

    private fun commit(editor: android.content.SharedPreferences.Editor) {
        if (!editor.commit()) throw IOException("EchoVault settings could not be saved.")
    }

    private companion object {
        const val PREFERENCES_NAME = "echovault_settings"
        const val KEY_RETENTION_DAYS = "retention_days"
        const val KEEP_EVERYTHING = -1
        const val MIN_RETENTION_DAYS = 1
        const val MAX_RETENTION_DAYS = 3_650
        const val KEY_DELETION_REMINDER_ENABLED = "deletion_reminder_enabled"
        const val KEY_DAILY_EXPORT_FOLDER = "daily_transcript_export_folder"
        const val KEY_DAILY_EXPORT_ENABLED = "daily_transcript_export_enabled"
        const val KEY_DAILY_EXPORT_ENABLED_SINCE_MILLIS = "daily_transcript_export_enabled_since_millis"
        const val KEY_LAST_DAILY_EXPORT_DATE = "last_daily_transcript_export_date"
        const val KEY_SCHEDULED_DAILY_PROMPT_ENABLED = "scheduled_daily_prompt_enabled"
        const val KEY_SCHEDULED_DAILY_PROMPT_MINUTE = "scheduled_daily_prompt_minute"
        const val DEFAULT_SCHEDULE_MINUTE_OF_DAY = 8 * 60
        const val MINUTES_PER_DAY = 24 * 60
        const val KEY_RESUME_AFTER_RESTART = "resume_after_restart"
        const val KEY_AI_DIARY_ENABLED = "ai_diary_enabled"
        const val KEY_RETENTION_REMINDER_AT_PREFIX = "retention_reminder_at_"
        const val KEY_ARCHIVED_DAYS = "archived_days"
    }
}
