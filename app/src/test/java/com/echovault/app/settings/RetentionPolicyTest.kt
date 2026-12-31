package com.echovault.app.settings

import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.RecordingSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class RetentionPolicyTest {
    private val endedAt = 10_000_000L
    private val oneDay = 24L * 60 * 60 * 1_000

    @Test
    fun keepingEverythingAndUnfinishedSessionsAreNeverRemoved() {
        assertEquals(
            RetentionAction.KEEP,
            retentionAction(session(), null, endedAt + oneDay * 30, null, true),
        )
        assertEquals(
            RetentionAction.KEEP,
            retentionAction(session(state = PersistedSessionState.RECOVERY_NEEDED), 1, endedAt + oneDay * 3, null, true),
        )
    }

    @Test
    fun sendsReminderBeforeDeletionAndWaitsAtLeastOneDayAfterReminder() {
        assertEquals(
            RetentionAction.REMIND,
            retentionAction(session(), 2, endedAt + oneDay, null, true),
        )
        assertEquals(
            RetentionAction.KEEP,
            retentionAction(session(), 2, endedAt + oneDay * 2, endedAt + oneDay * 2, true),
        )
        assertEquals(
            RetentionAction.DELETE,
            retentionAction(session(), 2, endedAt + oneDay * 3, endedAt + oneDay * 2, true),
        )
    }

    @Test
    fun withoutReminderDeletesOnlyAfterConfiguredRetention() {
        assertEquals(
            RetentionAction.KEEP,
            retentionAction(session(), 2, endedAt + oneDay * 2 - 1, null, false),
        )
        assertEquals(
            RetentionAction.DELETE,
            retentionAction(session(), 2, endedAt + oneDay * 2, null, false),
        )
    }

    private fun session(
        state: PersistedSessionState = PersistedSessionState.STOPPED,
    ) = RecordingSessionEntity(
        sessionId = "session-1",
        startedWallTimeMillis = endedAt - oneDay,
        startedElapsedRealtimeNanos = 1,
        timeZoneId = "UTC",
        state = state,
        endedWallTimeMillis = endedAt,
    )
}
