package com.echovault.app.capture

internal data class RecordingCapacityEstimate(
    val availableBytes: Long,
    val estimatedHoursRemaining: Long,
)

internal fun estimateRecordingCapacity(
    availableBytes: Long,
    bitrateBitsPerSecond: Int = CaptureConfig.AAC_BIT_RATE_BPS,
): RecordingCapacityEstimate {
    require(availableBytes >= 0) { "Available storage cannot be negative." }
    require(bitrateBitsPerSecond > 0) { "Recording bitrate must be positive." }
    val bytesPerHour = bitrateBitsPerSecond.toLong() * SECONDS_PER_HOUR / BITS_PER_BYTE
    return RecordingCapacityEstimate(
        availableBytes = availableBytes,
        estimatedHoursRemaining = availableBytes / bytesPerHour,
    )
}

private const val SECONDS_PER_HOUR = 3_600
private const val BITS_PER_BYTE = 8
