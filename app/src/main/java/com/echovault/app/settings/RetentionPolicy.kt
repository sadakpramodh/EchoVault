package com.echovault.app.settings

import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.RecordingSessionEntity

internal enum class RetentionAction {
    KEEP,
    REMIND,
    DELETE,
}

internal fun retentionAction(
    session: RecordingSessionEntity,
    retentionDays: Int?,
    nowMillis: Long,
    reminderAtMillis: Long?,
    reminderEnabled: Boolean,
): RetentionAction {
    if (retentionDays == null || session.state != PersistedSessionState.STOPPED) {
        return RetentionAction.KEEP
    }
    require(retentionDays in MIN_RETENTION_DAYS..MAX_RETENTION_DAYS)
    require(nowMillis >= 0)
    val endedAtMillis = session.endedWallTimeMillis ?: return RetentionAction.KEEP
    val retentionMillis = retentionDays.toLong() * MILLIS_PER_DAY
    if (endedAtMillis > Long.MAX_VALUE - retentionMillis) return RetentionAction.KEEP
    val deleteAtMillis = endedAtMillis + retentionMillis

    if (reminderEnabled && reminderAtMillis == null &&
        nowMillis >= deleteAtMillis - MILLIS_PER_DAY
    ) {
        return RetentionAction.REMIND
    }
    if (reminderEnabled && reminderAtMillis != null) {
        if (reminderAtMillis > Long.MAX_VALUE - MILLIS_PER_DAY) return RetentionAction.KEEP
        if (nowMillis < reminderAtMillis + MILLIS_PER_DAY) return RetentionAction.KEEP
    }
    return if (nowMillis >= deleteAtMillis) RetentionAction.DELETE else RetentionAction.KEEP
}

private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1_000
private const val MIN_RETENTION_DAYS = 1
private const val MAX_RETENTION_DAYS = 3_650
