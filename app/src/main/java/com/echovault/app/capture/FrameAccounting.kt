package com.echovault.app.capture

internal data class FrameAccountingSnapshot(
    val capturedFrames: Long,
    val expectedFrames: Long,
) {
    val framesBehindMonotonicClock: Long
        get() = (expectedFrames - capturedFrames).coerceAtLeast(0L)
}

internal class FrameAccounting(
    private val sampleRateHz: Int,
    private val startElapsedRealtimeNanos: Long,
) {
    var capturedFrames: Long = 0
        private set

    private var previousElapsedRealtimeNanos = startElapsedRealtimeNanos

    init {
        require(sampleRateHz > 0)
        require(startElapsedRealtimeNanos >= 0)
    }

    fun recordRead(frames: Int, elapsedRealtimeNanos: Long): FrameAccountingSnapshot {
        require(frames > 0)
        require(elapsedRealtimeNanos >= previousElapsedRealtimeNanos) {
            "Capture timestamps must be monotonic"
        }
        previousElapsedRealtimeNanos = elapsedRealtimeNanos
        capturedFrames += frames

        val elapsedNanos = elapsedRealtimeNanos - startElapsedRealtimeNanos
        val elapsedSeconds = elapsedNanos / NANOS_PER_SECOND
        val remainderNanos = elapsedNanos % NANOS_PER_SECOND
        val expectedFrames = elapsedSeconds * sampleRateHz +
            remainderNanos * sampleRateHz / NANOS_PER_SECOND
        return FrameAccountingSnapshot(capturedFrames, expectedFrames)
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
