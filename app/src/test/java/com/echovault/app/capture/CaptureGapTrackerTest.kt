package com.echovault.app.capture

import com.echovault.app.storage.RecordingGapEntity
import com.echovault.app.storage.RecordingGapReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureGapTrackerTest {
    @Test
    fun persistsOpenAndClosedGapWithStableIdAndClampedEnd() {
        val persisted = mutableListOf<RecordingGapEntity>()
        val tracker = tracker(persisted)

        tracker.begin(RecordingGapReason.SILENCED, "audio-callback", 100)
        tracker.begin(RecordingGapReason.SILENCED, "duplicate-callback", 150)
        val active = tracker.snapshot().single()
        assertNull(active.endElapsedRealtimeNanos)
        assertEquals(100L, active.startElapsedRealtimeNanos)
        assertEquals(1, persisted.size)

        tracker.end(RecordingGapReason.SILENCED, recovered = true, endElapsedRealtimeNanos = 50)

        val closed = tracker.snapshot().single()
        assertEquals(active.gapId, closed.gapId)
        assertEquals(100L, closed.endElapsedRealtimeNanos)
        assertTrue(closed.recovered)
        assertEquals(2, persisted.size)
    }

    @Test
    fun recordsBoundedIntervalsAndClosesEveryActiveReason() {
        val persisted = mutableListOf<RecordingGapEntity>()
        val tracker = tracker(persisted)
        tracker.recordInterval(
            RecordingGapReason.UNKNOWN,
            "frame-accounting",
            startElapsedRealtimeNanos = 200,
            endElapsedRealtimeNanos = 400,
            recovered = true,
        )
        tracker.begin(RecordingGapReason.CALL, "telephony", 500)
        tracker.begin(RecordingGapReason.SILENCED, "audio-callback", 550)

        tracker.closeAll(recovered = false, endElapsedRealtimeNanos = 700)

        val snapshot = tracker.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(200L, snapshot[0].startElapsedRealtimeNanos)
        assertEquals(400L, snapshot[0].endElapsedRealtimeNanos)
        assertEquals(700L, snapshot[1].endElapsedRealtimeNanos)
        assertEquals(700L, snapshot[2].endElapsedRealtimeNanos)
        assertFalse(snapshot[1].recovered)
        assertFalse(snapshot[2].recovered)
    }

    private fun tracker(persisted: MutableList<RecordingGapEntity>) = CaptureGapTracker(
        sessionId = "session",
        persist = persisted::add,
        onChanged = {},
        onPersistenceFailure = { throw it },
    )
}
