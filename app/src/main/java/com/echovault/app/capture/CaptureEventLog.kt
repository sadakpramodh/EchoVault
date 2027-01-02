package com.echovault.app.capture

import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal enum class CaptureEventType {
    STARTED,
    PAUSED,
    RESUMED,
    STOPPED,
    FAILED,
    GAP,
    SERVICE_DESTROYED,
    TASK_REMOVED,
}

internal enum class CaptureEventReason {
    USER_ACTION,
    AUDIO_STALL,
    FOREGROUND_STATUS_LOST,
    MICROPHONE_PERMISSION,
    STORAGE_LOW,
    AUDIO_READ_FAILURE,
    ENCODER_FAILURE,
    SILENCED,
    FRAME_GAP,
    SERVICE_DESTROYED,
    UNKNOWN_FAILURE,
}

internal data class CaptureEventRecord(
    val wallTimeMillis: Long,
    val elapsedRealtimeMillis: Long,
    val type: CaptureEventType,
    val reason: CaptureEventReason?,
)

internal class CaptureEventLog(
    private val file: File,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
    private val elapsedRealtimeMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    private val lock = locks.computeIfAbsent(file.absolutePath) { Any() }

    @Throws(IOException::class)
    fun append(type: CaptureEventType, reason: CaptureEventReason? = null) {
        synchronized(lock) {
            val record = CaptureEventRecord(
                wallTimeMillis = wallClockMillis(),
                elapsedRealtimeMillis = elapsedRealtimeMillis(),
                type = type,
                reason = reason,
            )
            val records = (readLocked() + record).takeLast(MAX_EVENTS)
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                throw IOException("Capture event directory could not be created.")
            }
            FileOutputStream(file, false).use { output ->
                output.write(
                    records.joinToString(separator = "\n", postfix = "\n", transform = ::encode)
                        .toByteArray(Charsets.UTF_8),
                )
                output.fd.sync()
            }
        }
    }

    @Throws(IOException::class)
    fun readRecent(): List<CaptureEventRecord> = synchronized(lock) { readLocked() }

    private fun readLocked(): List<CaptureEventRecord> {
        if (!file.isFile) return emptyList()
        return file.readLines(Charsets.UTF_8).takeLast(MAX_EVENTS).mapNotNull { line ->
            try {
                val json = JSONObject(line)
                val type = CaptureEventType.entries.firstOrNull { it.name == json.optString("event") }
                    ?: return@mapNotNull null
                val reasonValue = json.optString("reason").takeIf(String::isNotBlank)
                val reason = reasonValue?.let { value ->
                    CaptureEventReason.entries.firstOrNull { it.name == value }
                }
                CaptureEventRecord(
                    wallTimeMillis = json.getLong("wallTimeMillis"),
                    elapsedRealtimeMillis = json.getLong("elapsedRealtimeMillis"),
                    type = type,
                    reason = reason,
                )
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun encode(record: CaptureEventRecord): String =
        JSONObject()
            .put("wallTimeMillis", record.wallTimeMillis)
            .put("elapsedRealtimeMillis", record.elapsedRealtimeMillis)
            .put("event", record.type.name)
            .apply { record.reason?.let { put("reason", it.name) } }
            .toString()

    private companion object {
        const val MAX_EVENTS = 128
        val locks = ConcurrentHashMap<String, Any>()
    }
}
