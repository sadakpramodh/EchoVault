package com.echovault.app

import com.echovault.app.capture.CaptureEventReason
import com.echovault.app.capture.CaptureEventRecord
import com.echovault.app.capture.CaptureEventType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiagnosticsExportTest {
    @Test
    fun exportContainsOnlyAllowListedDeviceAndAppDiagnostics() {
        val exported = JSONObject(
            buildDiagnosticsExportJson(
                DiagnosticsExportData(
                    appVersion = "test",
                    androidApi = 37,
                    androidRelease = "test-release",
                    manufacturer = "test-maker",
                    deviceModel = "test-device",
                    captureState = "STOPPED",
                    availableAppStorageBytes = 1234,
                    microphonePermission = "granted",
                    notificationPermission = "not-required",
                    recoveryKeyPresent = true,
                    appLockEnabled = false,
                    batteryOptimizationRestrictsApp = true,
                    captureEvents = listOf(
                        CaptureEventRecord(
                            wallTimeMillis = 123,
                            elapsedRealtimeMillis = 45,
                            type = CaptureEventType.GAP,
                            reason = CaptureEventReason.AUDIO_STALL,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            setOf(
                "appVersion",
                "androidApi",
                "androidRelease",
                "manufacturer",
                "deviceModel",
                "captureState",
                "availableAppStorageBytes",
                "microphonePermission",
                "notificationPermission",
                "recoveryKeyPresent",
                "appLockEnabled",
                "batteryOptimizationRestrictsApp",
                "captureEvents",
                "includesAudio",
                "includesTranscriptText",
            ),
            exported.keys().asSequence().toSet(),
        )
        assertFalse(exported.getBoolean("includesAudio"))
        assertFalse(exported.getBoolean("includesTranscriptText"))
        assertFalse(exported.has("recordingName"))
        assertFalse(exported.has("recordingTimestamp"))
        assertFalse(exported.has("audio"))
        assertFalse(exported.has("transcript"))
        val events = exported.getJSONArray("captureEvents")
        assertEquals(1, events.length())
        assertEquals("GAP", events.getJSONObject(0).getString("event"))
        assertEquals("AUDIO_STALL", events.getJSONObject(0).getString("reason"))
        assertTrue(events.toString().contains("elapsedRealtimeMillis"))
        assertFalse(events.toString().contains("sessionId"))
    }
}
