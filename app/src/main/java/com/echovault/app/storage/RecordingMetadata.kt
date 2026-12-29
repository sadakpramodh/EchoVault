package com.echovault.app.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val CURRENT_SCHEMA_VERSION = 1

@Serializable
internal enum class PersistedSessionState {
    RECORDING,
    PAUSED,
    FINALIZING,
    STOPPED,
    RECOVERY_NEEDED,
}

@Serializable
internal enum class SegmentFileState {
    FINALIZED,
    RECOVERED,
    CORRUPT,
}

@Serializable
internal data class SessionSidecar(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val sessionId: String,
    val startedWallTimeMillis: Long,
    val startedElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val state: PersistedSessionState,
    val endedWallTimeMillis: Long? = null,
)

@Serializable
internal data class SegmentSidecar(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val sessionId: String,
    val segmentIndex: Int,
    val fileName: String,
    val sessionStartedWallTimeMillis: Long,
    val sessionStartedElapsedRealtimeNanos: Long,
    val sessionTimeZoneId: String,
    val startWallTimeMillis: Long,
    val startElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val sampleCount: Long,
    val sampleRateHz: Int,
    val durationMillis: Long,
    val byteCount: Long,
    val sha256: String,
    val state: SegmentFileState = SegmentFileState.FINALIZED,
    val waveformPeakDataBase64: String? = null,
    val waveformSampleIntervalMillis: Int = 250,
)

internal object WaveformEnvelope {
    fun encode(peaks: ByteArray): String =
        java.util.Base64.getEncoder().withoutPadding().encodeToString(peaks)

    fun decode(encoded: String): ByteArray = try {
        java.util.Base64.getDecoder().decode(encoded)
    } catch (exception: IllegalArgumentException) {
        throw IOException("Invalid segment waveform metadata.", exception)
    }
}

@Serializable
internal data class RecordingGapRecord(
    val gapId: String,
    val startElapsedRealtimeNanos: Long,
    val endElapsedRealtimeNanos: Long?,
    val reason: String,
    val detectedBy: String,
    val recovered: Boolean,
)

@Serializable
internal data class RecordingGapsSidecar(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val sessionId: String,
    val gaps: List<RecordingGapRecord>,
)

@Serializable
internal data class RecordingBookmarkRecord(
    val bookmarkId: String,
    val segmentIndex: Int,
    val positionMillis: Long,
    val createdWallTimeMillis: Long,
    val label: String? = null,
)

@Serializable
internal data class RecordingBookmarksSidecar(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val sessionId: String,
    val bookmarks: List<RecordingBookmarkRecord>,
)

@Serializable
internal data class SegmentWriteMarker(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val sessionId: String,
    val segmentIndex: Int,
    val fileName: String,
    val startElapsedRealtimeNanos: Long,
    val startWallTimeMillis: Long,
    val timeZoneId: String,
    val startFrame: Long,
)

internal object RecordingMetadataCodec {
    private val json = Json { encodeDefaults = true }

    fun encode(sidecar: SessionSidecar): ByteArray =
        json.encodeToString(SessionSidecar.serializer(), sidecar).encodeToByteArray()

    fun encode(sidecar: SegmentSidecar): ByteArray =
        json.encodeToString(SegmentSidecar.serializer(), sidecar).encodeToByteArray()

    fun encode(sidecar: RecordingGapsSidecar): ByteArray =
        json.encodeToString(RecordingGapsSidecar.serializer(), sidecar).encodeToByteArray()

    fun encode(sidecar: RecordingBookmarksSidecar): ByteArray =
        json.encodeToString(RecordingBookmarksSidecar.serializer(), sidecar).encodeToByteArray()

    fun encode(marker: SegmentWriteMarker): ByteArray =
        json.encodeToString(SegmentWriteMarker.serializer(), marker).encodeToByteArray()

    fun readSession(file: File): SessionSidecar = try {
        decodeSession(file.readBytes())
    } catch (exception: SerializationException) {
        throw IOException("Invalid session sidecar ${file.name}.", exception)
    }

    fun readSegment(file: File): SegmentSidecar = try {
        decodeSegment(file.readBytes())
    } catch (exception: SerializationException) {
        throw IOException("Invalid segment sidecar ${file.name}.", exception)
    }

    fun readGaps(file: File): RecordingGapsSidecar = try {
        decodeGaps(file.readBytes())
    } catch (exception: SerializationException) {
        throw IOException("Invalid gap sidecar ${file.name}.", exception)
    }

    fun decodeSession(bytes: ByteArray): SessionSidecar =
        json.decodeFromString(SessionSidecar.serializer(), bytes.decodeToString())

    fun decodeSegment(bytes: ByteArray): SegmentSidecar =
        json.decodeFromString(SegmentSidecar.serializer(), bytes.decodeToString())

    fun decodeGaps(bytes: ByteArray): RecordingGapsSidecar =
        json.decodeFromString(RecordingGapsSidecar.serializer(), bytes.decodeToString())

    fun decodeBookmarks(bytes: ByteArray): RecordingBookmarksSidecar =
        json.decodeFromString(RecordingBookmarksSidecar.serializer(), bytes.decodeToString())

    fun decodeWriteMarker(bytes: ByteArray): SegmentWriteMarker =
        json.decodeFromString(SegmentWriteMarker.serializer(), bytes.decodeToString())
}
