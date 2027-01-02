package com.echovault.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.echovault.app.storage.DurableFileOperations
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

internal const val APP_DIAGNOSTIC_LOG_FILE_NAME = "app-diagnostics.jsonl"

internal enum class DiagnosticComponent {
    APPLICATION,
    CAPTURE,
    STORAGE,
    TRANSCRIPTION,
    MODEL,
    SCHEDULER,
    EXPORT,
    UI,
}

internal enum class DiagnosticSeverity {
    INFO,
    WARNING,
    ERROR,
    FATAL,
}

internal enum class DiagnosticEvent {
    APPLICATION_STARTED,
    APPLICATION_SCHEDULER_SETUP_FAILED,
    UNCAUGHT_EXCEPTION,
    AUTO_TRANSCRIPTION_OBSERVER_FAILED,
    AUTO_TRANSCRIPTION_SCAN_FAILED,
    CAPTURE_SERVICE_STARTED,
    CAPTURE_TASK_REMOVED,
    CAPTURE_SERVICE_DESTROYED,
    CAPTURE_FAILED,
    CAPTURE_CLEANUP_FAILED,
    CAPTURE_EVENT_LOG_FAILED,
    CAPTURE_PERMISSION_DENIED,
    CAPTURE_PERMISSION_REQUEST_FAILED,
    CAPTURE_SERVICE_START_FAILED,
    CAPTURE_COMMAND_FAILED,
    RECOVERY_KEY_UNLOCK_FAILED,
    LIBRARY_CATALOG_LOAD_FAILED,
    LIBRARY_QUEUE_REFRESH_FAILED,
    TRANSCRIPT_CATALOG_LOAD_FAILED,
    TRANSCRIPT_QUEUE_REFRESH_FAILED,
    TRANSCRIPT_MODEL_LOAD_FAILED,
    TRANSCRIPTION_WORKER_FAILED,
    TRANSCRIPTION_STATE_SAVE_FAILED,
    TRANSCRIPTION_WORKER_RETRY_KEY_UNAVAILABLE,
    TRANSCRIPTION_WORKER_DEFERRED_THERMAL,
    TRANSCRIPTION_WORKER_RETRY_ALREADY_RUNNING,
    MODEL_IMPORT_FAILED,
    MODEL_CATALOG_LOAD_FAILED,
    MODEL_DELETE_FAILED,
    RETENTION_WORK_FAILED,
    RETENTION_WORK_RETRY_KEY_UNAVAILABLE,
    RETENTION_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
    DAILY_EXPORT_WORK_FAILED,
    DAILY_EXPORT_WORK_RETRY_DESTINATION_UNAVAILABLE,
    DAILY_EXPORT_WORK_RETRY_KEY_UNAVAILABLE,
    RECOVERY_PROMPT_WORK_FAILED,
    RECOVERY_PROMPT_WORK_RETRY_KEY_UNAVAILABLE,
    RECOVERY_PROMPT_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
    SCHEDULED_CAPTURE_WORK_FAILED,
    SCHEDULED_CAPTURE_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
    CATALOG_METADATA_QUARANTINED,
    SCHEDULED_CAPTURE_PROMPT_POSTED,
}

internal data class DiagnosticException(
    val type: String,
    val stackFrames: List<String>,
)

internal data class AppDiagnosticRecord(
    val wallTimeMillis: Long,
    val elapsedRealtimeMillis: Long,
    val component: DiagnosticComponent,
    val event: DiagnosticEvent,
    val severity: DiagnosticSeverity,
    val exceptions: List<DiagnosticException>,
)

internal class AppDiagnosticLog(
    private val file: File,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
    private val elapsedRealtimeMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    private val lock = locks.computeIfAbsent(file.absolutePath) { Any() }

    fun record(
        component: DiagnosticComponent,
        event: DiagnosticEvent,
        severity: DiagnosticSeverity = DiagnosticSeverity.ERROR,
        failure: Throwable? = null,
    ) {
        try {
            val record = AppDiagnosticRecord(
                wallTimeMillis = wallClockMillis(),
                elapsedRealtimeMillis = elapsedRealtimeMillis(),
                component = component,
                event = event,
                severity = severity,
                exceptions = exceptionDetails(failure),
            )
            synchronized(lock) {
                val records = readLocked()
                if (records.size < MAX_RECORDS) {
                    val parent = file.parentFile
                    if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                        throw IOException("Diagnostic directory could not be created.")
                    }
                    FileOutputStream(file, true).use { output ->
                        output.write((encode(record) + "\n").toByteArray(Charsets.UTF_8))
                        output.fd.sync()
                    }
                } else {
                    val retainedRecords = records.drop(TRIM_RECORDS) + record
                    val bytes = retainedRecords.joinToString(
                        separator = "\n",
                        postfix = "\n",
                        transform = ::encode,
                    ).toByteArray(Charsets.UTF_8)
                    DurableFileOperations.writeAtomically(file, bytes)
                }
            }
        } catch (exception: Exception) {
            Log.e(TAG, "Diagnostic event could not be persisted: ${exception.javaClass.simpleName}")
        }
    }

    @Throws(IOException::class, SecurityException::class)
    fun readRecent(): List<AppDiagnosticRecord> = synchronized(lock) { readLocked() }

    private fun readLocked(): List<AppDiagnosticRecord> {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull(::decode).takeLast(MAX_RECORDS)
    }

    private fun encode(record: AppDiagnosticRecord): String =
        JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("wallTimeMillis", record.wallTimeMillis)
            .put("elapsedRealtimeMillis", record.elapsedRealtimeMillis)
            .put("component", record.component.name)
            .put("event", record.event.name)
            .put("severity", record.severity.name)
            .put(
                "exceptions",
                JSONArray().apply {
                    record.exceptions.forEach { detail ->
                        put(
                            JSONObject()
                                .put("type", detail.type)
                                .put("stackFrames", JSONArray(detail.stackFrames)),
                        )
                    }
                },
            )
            .toString()

    private fun decode(line: String): AppDiagnosticRecord? {
        return try {
            val json = JSONObject(line)
            val component = DiagnosticComponent.entries.firstOrNull {
                it.name == json.optString("component")
            } ?: return null
            val event = DiagnosticEvent.entries.firstOrNull {
                it.name == json.optString("event")
            } ?: return null
            val severity = DiagnosticSeverity.entries.firstOrNull {
                it.name == json.optString("severity")
            } ?: return null
            val exceptionArray = json.optJSONArray("exceptions") ?: JSONArray()
            AppDiagnosticRecord(
                wallTimeMillis = json.getLong("wallTimeMillis"),
                elapsedRealtimeMillis = json.getLong("elapsedRealtimeMillis"),
                component = component,
                event = event,
                severity = severity,
                exceptions = (0 until exceptionArray.length()).mapNotNull { index ->
                    exceptionArray.optJSONObject(index)?.let { exception ->
                        val frames = exception.optJSONArray("stackFrames") ?: JSONArray()
                        DiagnosticException(
                            type = exception.optString("type"),
                            stackFrames = (0 until frames.length()).mapNotNull(frames::optString),
                        )
                    }
                },
            )
        } catch (_: JSONException) {
            null
        }
    }

    private fun exceptionDetails(failure: Throwable?): List<DiagnosticException> {
        if (failure == null) return emptyList()
        val details = mutableListOf<DiagnosticException>()
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val pending = ArrayDeque<Throwable>().apply { addLast(failure) }
        while (pending.isNotEmpty() && details.size < MAX_EXCEPTION_DEPTH) {
            val current = pending.removeFirst()
            if (!seen.add(current)) continue
            details += DiagnosticException(
                type = current.javaClass.simpleName.take(MAX_EXCEPTION_TYPE_CHARS),
                stackFrames = current.stackTrace
                    .take(MAX_STACK_FRAMES)
                    .map { frame ->
                        "${frame.className.take(MAX_FRAME_CLASS_CHARS)}#" +
                            "${frame.methodName.take(MAX_FRAME_METHOD_CHARS)}:${frame.lineNumber}"
                    },
            )
            current.cause?.let(pending::addLast)
            current.suppressed.forEach(pending::addLast)
        }
        return details
    }

    private companion object {
        const val TAG = "EchoVaultDiagnostics"
        const val SCHEMA_VERSION = 1
        const val MAX_RECORDS = 256
        const val TRIM_RECORDS = 32
        const val MAX_EXCEPTION_DEPTH = 4
        const val MAX_STACK_FRAMES = 8
        const val MAX_EXCEPTION_TYPE_CHARS = 96
        const val MAX_FRAME_CLASS_CHARS = 128
        const val MAX_FRAME_METHOD_CHARS = 80
        val locks = ConcurrentHashMap<String, Any>()
    }
}

internal fun recordAppDiagnostic(
    context: Context,
    component: DiagnosticComponent,
    event: DiagnosticEvent,
    severity: DiagnosticSeverity = DiagnosticSeverity.ERROR,
    failure: Throwable? = null,
) {
    AppDiagnosticLog(File(context.applicationContext.filesDir, APP_DIAGNOSTIC_LOG_FILE_NAME))
        .record(component, event, severity, failure)
}
