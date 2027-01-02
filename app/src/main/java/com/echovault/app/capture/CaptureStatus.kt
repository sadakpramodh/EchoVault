package com.echovault.app.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CaptureSnapshot(
    val state: CaptureState = CaptureState.IDLE,
    val sessionId: String? = null,
    val capturedFrames: Long = 0,
    val encodedFrames: Long = 0,
    val segmentCount: Int = 0,
    val framesBehindMonotonicClock: Long = 0,
    val coveragePercent: Int? = null,
    val gaps: List<CaptureGapSnapshot> = emptyList(),
    val storageWarning: String? = null,
    val detail: String? = null,
    val liveWaveform: List<Int> = emptyList(),
    val lastAudioFrameElapsedRealtimeMillis: Long = 0,
)

internal object CaptureStatusStore {
    private val mutableSnapshot = MutableStateFlow(CaptureSnapshot())
    val snapshot: StateFlow<CaptureSnapshot> = mutableSnapshot.asStateFlow()

    fun publish(snapshot: CaptureSnapshot) {
        mutableSnapshot.value = snapshot
    }
}
