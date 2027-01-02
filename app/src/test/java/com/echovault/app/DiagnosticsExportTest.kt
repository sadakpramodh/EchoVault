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
                "applicationEvents",
                "captureEvents",
                "includesAudio",
                "includesTranscriptText",
                "includesExceptionMessages",
            ),
            exported.keys().asSequence().toSet(),
        )
        assertFalse(exported.getBoolean("includesAudio"))
        assertFalse(exported.getBoolean("includesTranscriptText"))
        assertFalse(exported.getBoolean("includesExceptionMessages"))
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
        val applicationEvents = exported.getJSONArray("applicationEvents")
        assertEquals(0, applicationEvents.length())
    }

    @Test
    fun exportIncludesStructuredApplicationFailuresWithoutMessageOrContent() {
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
                    batteryOptimizationRestrictsApp = false,
                    applicationEvents = listOf(
                        AppDiagnosticRecord(
                            wallTimeMillis = 123,
                            elapsedRealtimeMillis = 45,
                            component = DiagnosticComponent.TRANSCRIPTION,
                            event = DiagnosticEvent.TRANSCRIPTION_WORKER_FAILED,
                            severity = DiagnosticSeverity.ERROR,
                            exceptions = listOf(
                                DiagnosticException(
                                    type = "IOException",
                                    stackFrames = listOf("com.echovault.app.Worker#run:42"),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val events = exported.getJSONArray("applicationEvents")
        assertEquals(1, events.length())
        assertEquals(
            "TRANSCRIPTION_WORKER_FAILED",
            events.getJSONObject(0).getString("event"),
        )
        assertEquals(
            "IOException",
            events.getJSONObject(0).getJSONArray("exceptions").getJSONObject(0).getString("type"),
        )
        assertFalse(exported.toString().contains("message"))
        assertFalse(exported.toString().contains("transcript"))
        assertFalse(exported.toString().contains("audio"))
    }
}
