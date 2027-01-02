package com.echovault.app

import com.echovault.app.capture.CaptureEventRecord
import org.json.JSONArray
import org.json.JSONObject

internal data class DiagnosticsExportData(
    val appVersion: String,
    val androidApi: Int,
    val androidRelease: String,
    val manufacturer: String,
    val deviceModel: String,
    val captureState: String,
    val availableAppStorageBytes: Long,
    val microphonePermission: String,
    val notificationPermission: String,
    val recoveryKeyPresent: Boolean,
    val appLockEnabled: Boolean,
    val batteryOptimizationRestrictsApp: Boolean,
    val captureEvents: List<CaptureEventRecord> = emptyList(),
    val applicationEvents: List<AppDiagnosticRecord> = emptyList(),
)

/**
 * Builds diagnostics from an explicit allow-list. Exception messages and recording content are excluded.
 */
internal fun buildDiagnosticsExportJson(data: DiagnosticsExportData): String =
    JSONObject()
        .put("appVersion", data.appVersion)
        .put("androidApi", data.androidApi)
        .put("androidRelease", data.androidRelease)
        .put("manufacturer", data.manufacturer)
        .put("deviceModel", data.deviceModel)
        .put("captureState", data.captureState)
        .put("availableAppStorageBytes", data.availableAppStorageBytes)
        .put("microphonePermission", data.microphonePermission)
        .put("notificationPermission", data.notificationPermission)
        .put("recoveryKeyPresent", data.recoveryKeyPresent)
        .put("appLockEnabled", data.appLockEnabled)
        .put("batteryOptimizationRestrictsApp", data.batteryOptimizationRestrictsApp)
        .put(
            "applicationEvents",
            JSONArray().apply {
                data.applicationEvents.forEach { event ->
                    put(
                        JSONObject()
                            .put("schemaVersion", 1)
                            .put("wallTimeMillis", event.wallTimeMillis)
                            .put("elapsedRealtimeMillis", event.elapsedRealtimeMillis)
                            .put("component", event.component.name)
                            .put("event", event.event.name)
                            .put("severity", event.severity.name)
                            .put(
                                "exceptions",
                                JSONArray().apply {
                                    event.exceptions.forEach { exception ->
                                        put(
                                            JSONObject()
                                                .put("type", exception.type)
                                                .put("stackFrames", JSONArray(exception.stackFrames)),
                                        )
                                    }
                                },
                            ),
                    )
                }
            },
        )
        .put(
            "captureEvents",
            JSONArray().apply {
                data.captureEvents.forEach { event ->
                    put(
                        JSONObject()
                            .put("wallTimeMillis", event.wallTimeMillis)
                            .put("elapsedRealtimeMillis", event.elapsedRealtimeMillis)
                            .put("event", event.type.name)
                            .apply { event.reason?.let { put("reason", it.name) } },
                    )
                }
            },
        )
        .put("includesAudio", false)
        .put("includesTranscriptText", false)
        .put("includesExceptionMessages", false)
        .toString(2)
