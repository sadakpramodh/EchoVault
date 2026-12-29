package com.echovault.app.capture

internal object CaptureConfig {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNEL_COUNT = 1
    const val BYTES_PER_SAMPLE = 2
    const val AAC_BIT_RATE_BPS = 32_000
    const val SEGMENT_DURATION_MILLIS = 5 * 60 * 1_000L
    const val AAC_SAMPLES_PER_ACCESS_UNIT = 1_024
    const val READ_BUFFER_BYTES = 4_096
    const val QUEUED_PCM_BUFFERS = 16
    const val FRAME_DRIFT_WARNING_FRAMES = SAMPLE_RATE_HZ / 2L

    val segmentTargetFrames: Long
        get() = SAMPLE_RATE_HZ * SEGMENT_DURATION_MILLIS / 1_000L
}
