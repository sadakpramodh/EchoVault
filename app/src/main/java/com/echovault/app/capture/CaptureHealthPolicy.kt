package com.echovault.app.capture

internal object CaptureHealthPolicy {
    const val AUDIO_STALL_TIMEOUT_MILLIS = 30_000L

    fun hasMicrophoneForegroundStatus(
        localForegroundActive: Boolean,
        frameworkForeground: Boolean,
        microphoneTypeDeclared: Boolean,
    ): Boolean =
        localForegroundActive && frameworkForeground && microphoneTypeDeclared

    fun isAudioStalled(
        state: CaptureState,
        lastAudioFrameElapsedRealtimeMillis: Long,
        nowElapsedRealtimeMillis: Long,
        timeoutMillis: Long = AUDIO_STALL_TIMEOUT_MILLIS,
    ): Boolean =
        state == CaptureState.RECORDING &&
            lastAudioFrameElapsedRealtimeMillis > 0 &&
            nowElapsedRealtimeMillis - lastAudioFrameElapsedRealtimeMillis >= timeoutMillis
}
