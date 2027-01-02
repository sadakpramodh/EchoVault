package com.echovault.app.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureHealthPolicyTest {
    @Test
    fun captureRequiresAllMicrophoneForegroundChecks() {
        assertTrue(CaptureHealthPolicy.hasMicrophoneForegroundStatus(true, true, true))
        assertFalse(CaptureHealthPolicy.hasMicrophoneForegroundStatus(false, true, true))
        assertFalse(CaptureHealthPolicy.hasMicrophoneForegroundStatus(true, false, true))
        assertFalse(CaptureHealthPolicy.hasMicrophoneForegroundStatus(true, true, false))
    }

    @Test
    fun stallThresholdAppliesOnlyToRecordingAndAfterLastFrame() {
        val lastFrame = 10_000L

        assertFalse(
            CaptureHealthPolicy.isAudioStalled(
                CaptureState.RECORDING,
                lastFrame,
                lastFrame + CaptureHealthPolicy.AUDIO_STALL_TIMEOUT_MILLIS - 1,
            ),
        )
        assertTrue(
            CaptureHealthPolicy.isAudioStalled(
                CaptureState.RECORDING,
                lastFrame,
                lastFrame + CaptureHealthPolicy.AUDIO_STALL_TIMEOUT_MILLIS,
            ),
        )
        assertFalse(
            CaptureHealthPolicy.isAudioStalled(
                CaptureState.PAUSED,
                lastFrame,
                lastFrame + CaptureHealthPolicy.AUDIO_STALL_TIMEOUT_MILLIS,
            ),
        )
        assertFalse(CaptureHealthPolicy.isAudioStalled(CaptureState.RECORDING, 0, 50_000))
    }
}
