package com.echovault.app.capture

import com.echovault.app.storage.RecordingGapReason
import java.io.IOException

internal class CaptureInterruptionException(
    val reason: RecordingGapReason,
    val detectedBy: String,
    val startElapsedRealtimeNanos: Long,
    val endElapsedRealtimeNanos: Long,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)
