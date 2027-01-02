package com.echovault.app.export

import java.io.File
import kotlinx.serialization.Serializable

internal data class ExportSourceTranscript(
    val sessionId: String,
    val segmentIndex: Int,
    val languageTags: List<String>,
    val modelId: String,
    val modelRevision: String,
    val revisionCount: Int,
    val qualityFlags: List<String>,
    val text: String,
    val spans: List<ExportTranscriptSpan>,
)

@Serializable
internal data class ExportTranscriptSpan(
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val text: String,
    val languageTag: String?,
    val confidence: Float?,
    val romanizedText: String = text,
)

internal data class ExportSourceSegment(
    val sessionId: String,
    val segmentIndex: Int,
    val sourceFile: File,
    val sessionStartedWallTimeMillis: Long,
    val sessionStartedElapsedRealtimeNanos: Long,
    val startWallTimeMillis: Long,
    val startElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val sampleCount: Long,
    val sampleRateHz: Int,
    val durationMillis: Long,
    val expectedSourceSha256: String,
)

internal data class ExportSourceGap(
    val sessionId: String,
    val startElapsedRealtimeNanos: Long,
    val startWallTimeMillis: Long,
    val endElapsedRealtimeNanos: Long?,
    val endWallTimeMillis: Long?,
    val reason: String,
    val detectedBy: String,
    val recovered: Boolean,
)

@Serializable
internal data class ExportManifest(
    val schemaVersion: Int = 1,
    val createdWallTimeMillis: Long,
    val encryptedBundle: Boolean,
    val m4aCopiesIncluded: Boolean = false,
    val files: List<ExportFileRecord>,
    val segments: List<ExportSegmentRecord>,
    val gaps: List<ExportGapRecord>,
    val transcripts: List<ExportTranscriptRecord> = emptyList(),
)

@Serializable
internal data class ExportFileRecord(
    val path: String,
    val byteCount: Long,
    val sha256: String,
)

@Serializable
internal data class ExportSegmentRecord(
    val sessionId: String,
    val segmentIndex: Int,
    val path: String,
    val sessionStartedWallTimeMillis: Long,
    val sessionStartedElapsedRealtimeNanos: Long,
    val startWallTimeMillis: Long,
    val startElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val sampleCount: Long,
    val sampleRateHz: Int,
    val durationMillis: Long,
    val encrypted: Boolean,
    val m4aPath: String? = null,
)

@Serializable
internal data class ExportGapRecord(
    val sessionId: String,
    val startElapsedRealtimeNanos: Long,
    val startWallTimeMillis: Long,
    val endElapsedRealtimeNanos: Long?,
    val endWallTimeMillis: Long?,
    val reason: String,
    val detectedBy: String,
    val recovered: Boolean,
)

@Serializable
internal data class ExportTranscriptRecord(
    val sessionId: String,
    val segmentIndex: Int,
    val languageTags: List<String>,
    val modelId: String,
    val modelRevision: String,
    val revisionCount: Int,
    val qualityFlags: List<String>,
    val txtPath: String,
    val srtPath: String,
    val jsonPath: String,
)

@Serializable
internal data class ExportTranscriptDocument(
    val schemaVersion: Int = 2,
    val sessionId: String,
    val segmentIndex: Int,
    val languageTags: List<String>,
    val modelId: String,
    val modelRevision: String,
    val revisionCount: Int,
    val qualityFlags: List<String>,
    val text: String,
    val romanizedText: String = text,
    val spans: List<ExportTranscriptSpan>,
)

internal data class ExportResult(
    val folderName: String,
    val segmentCount: Int,
    val encryptedBundle: Boolean,
    val m4aCopyCount: Int,
    val manifestSha256: String,
    val transcriptCount: Int = 0,
)
