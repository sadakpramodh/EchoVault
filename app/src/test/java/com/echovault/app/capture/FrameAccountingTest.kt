package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FrameAccountingTest {
    @Test
    fun recordedFramesTrackMonotonicTime() {
        val start = 1_000_000_000L
        val accounting = FrameAccounting(sampleRateHz = 16_000, startElapsedRealtimeNanos = start)

        val first = accounting.recordRead(frames = 1_600, elapsedRealtimeNanos = start + 100_000_000L)
        val second = accounting.recordRead(frames = 1_600, elapsedRealtimeNanos = start + 200_000_000L)

        assertEquals(1_600L, first.expectedFrames)
        assertEquals(3_200L, second.capturedFrames)
        assertEquals(3_200L, second.expectedFrames)
        assertEquals(0L, second.framesBehindMonotonicClock)
    }

    @Test
    fun reportsFramesMissingAgainstMonotonicClock() {
        val start = 1_000_000_000L
        val accounting = FrameAccounting(sampleRateHz = 16_000, startElapsedRealtimeNanos = start)

        val snapshot = accounting.recordRead(frames = 8_000, elapsedRealtimeNanos = start + 1_000_000_000L)

        assertEquals(16_000L, snapshot.expectedFrames)
        assertEquals(8_000L, snapshot.framesBehindMonotonicClock)
    }

    @Test
    fun rejectsBackwardsMonotonicTimestamp() {
        val start = 2_000_000_000L
        val accounting = FrameAccounting(sampleRateHz = 16_000, startElapsedRealtimeNanos = start)
        accounting.recordRead(frames = 1, elapsedRealtimeNanos = start + 1)

        assertThrows(IllegalArgumentException::class.java) {
            accounting.recordRead(frames = 1, elapsedRealtimeNanos = start)
        }
    }
}
