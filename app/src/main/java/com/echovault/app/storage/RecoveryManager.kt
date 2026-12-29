package com.echovault.app.storage

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.serialization.SerializationException

internal data class RecoveryOutcome(
    val session: SessionSidecar,
    val recoveredSegments: List<SegmentSidecar>,
    val gaps: List<RecordingGapEntity>,
    val markerFiles: List<File>,
)

internal class RecoveryManager(
    private val sessionsDirectory: File,
    private val crypto: SessionCrypto,
) {
    fun recover(nowElapsedRealtimeNanos: Long): List<RecoveryOutcome> {
        require(nowElapsedRealtimeNanos >= 0)
        if (!sessionsDirectory.exists()) return emptyList()
        if (!sessionsDirectory.isDirectory) throw IOException("Recording storage path is not a directory.")
        val outcomes = mutableListOf<RecoveryOutcome>()
        val directories = sessionsDirectory.listFiles()
            ?.filter(File::isDirectory)
            ?.sortedBy(File::getName)
            ?: throw IOException("Unable to list recording sessions for recovery.")
        directories.forEach { directory ->
            if (!SAFE_SESSION_ID.matches(directory.name) ||
                !directory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())
            ) {
                throw IOException("Invalid recording session directory during recovery.")
            }
            val markers = directory.listFiles()
                ?.filter { MARKER_PATTERN.matches(it.name) }
                ?.sortedBy(File::getName)
                ?: throw IOException("Unable to list recovery markers in ${directory.name}.")
            if (markers.isEmpty()) {
                recoverUnmarkedSession(directory, nowElapsedRealtimeNanos)?.let(outcomes::add)
            } else {
                markers.forEach { markerFile ->
                    outcomes += recoverMarker(directory, markerFile, nowElapsedRealtimeNanos)
                }
            }
        }
        return outcomes
    }

    fun complete(outcome: RecoveryOutcome) {
        outcome.markerFiles.forEach { marker ->
            if (marker.exists() && !marker.delete()) {
                throw IOException("Unable to remove recovered write marker ${marker.name}.")
            }
        }
    }

    private fun recoverMarker(
        directory: File,
        markerFile: File,
        nowElapsedRealtimeNanos: Long,
    ): RecoveryOutcome {
        val marker = readMarker(directory.name, markerFile)
        validateMarker(directory, marker)
        val target = File(directory, marker.fileName)
        val part = File(directory, "${marker.fileName}.part")
        val segmentMetadata = File(directory, "segment-%06d.json.ev".format(marker.segmentIndex))
        if (target.isFile && segmentMetadata.isFile) {
            val session = readSession(directory, marker)
            val segment = readSegment(directory, segmentMetadata)
            if (segment.sessionId != directory.name ||
                segment.segmentIndex != marker.segmentIndex ||
                segment.fileName != marker.fileName
            ) {
                throw IOException("Finalized segment metadata does not match ${marker.fileName}.")
            }
            val lostAudioStart = segment.startElapsedRealtimeNanos +
                samplesToNanos(segment.sampleCount, segment.sampleRateHz)
            val gap = killedGap(directory.name, lostAudioStart, nowElapsedRealtimeNanos)
            writeSession(directory, session)
            return RecoveryOutcome(session, emptyList(), listOf(gap), listOf(markerFile))
        }

        val source = part.takeIf(File::isFile) ?: target.takeIf(File::isFile)
        val plaintext = source?.let { decryptCompleteChunks(it, marker) }
        val truncation = plaintext?.let(AdtsFrameTruncator::truncate)
        val recoveredSegments = mutableListOf<SegmentSidecar>()
        val gaps = mutableListOf<RecordingGapEntity>()
        val session = readSession(directory, marker).copy(state = PersistedSessionState.RECOVERY_NEEDED)

        if (truncation != null && truncation.frameCount > 0) {
            val staged = File(directory, "${marker.fileName}.recovered")
            DurableFileOperations.writeEncryptedAtomically(
                staged,
                truncation.validBytes,
                crypto,
                RecordingAssociatedData.segment(directory.name, marker.fileName),
            )
            val verify = DurableFileOperations.readEncrypted(
                staged,
                crypto,
                RecordingAssociatedData.segment(directory.name, marker.fileName),
            )
            if (!verify.contentEquals(truncation.validBytes)) {
                throw IOException("Recovered audio verification failed for ${marker.fileName}.")
            }
            DurableFileOperations.moveFileAtomically(staged, target, replaceExisting = true)

            val sampleCount = truncation.frameCount.toLong() * AAC_SAMPLES_PER_ACCESS_UNIT
            val sidecar = SegmentSidecar(
                sessionId = directory.name,
                segmentIndex = marker.segmentIndex,
                fileName = marker.fileName,
                sessionStartedWallTimeMillis = session.startedWallTimeMillis,
                sessionStartedElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
                sessionTimeZoneId = session.timeZoneId,
                startWallTimeMillis = marker.startWallTimeMillis,
                startElapsedRealtimeNanos = marker.startElapsedRealtimeNanos,
                timeZoneId = marker.timeZoneId,
                sampleCount = sampleCount,
                sampleRateHz = SAMPLE_RATE_HZ,
                durationMillis = sampleCount * 1_000L / SAMPLE_RATE_HZ,
                byteCount = target.length(),
                sha256 = DurableFileOperations.sha256(target),
                state = SegmentFileState.RECOVERED,
            )
            writeEncryptedMetadata(
                directory,
                "segment-%06d.json.ev".format(marker.segmentIndex),
                RecordingMetadataCodec.encode(sidecar),
            )
            recoveredSegments += sidecar
            if (part.isFile && !part.delete()) {
                throw IOException("Unable to remove recovered partial file ${part.name}.")
            }
        }

        val lostAudioStart = marker.startElapsedRealtimeNanos +
            ((truncation?.frameCount ?: 0).toLong() * AAC_SAMPLES_PER_ACCESS_UNIT *
                NANOS_PER_SECOND / SAMPLE_RATE_HZ)
        gaps += killedGap(directory.name, lostAudioStart, nowElapsedRealtimeNanos)
        writeSession(directory, session)
        if (truncation == null || truncation.frameCount == 0) {
            val stagedPart = part.takeIf(File::isFile)
            if (stagedPart != null) {
                val corruptFile = File(directory, "${marker.fileName}.unrecoverable")
                DurableFileOperations.moveFileAtomically(stagedPart, corruptFile, replaceExisting = true)
            }
        }
        return RecoveryOutcome(session, recoveredSegments, gaps, listOf(markerFile))
    }

    private fun recoverUnmarkedSession(
        directory: File,
        nowElapsedRealtimeNanos: Long,
    ): RecoveryOutcome? {
        val encryptedSessionFile = File(directory, "$SESSION_SIDECAR_NAME.ev")
        val plainSessionFile = File(directory, SESSION_SIDECAR_NAME)
        val session = when {
            encryptedSessionFile.isFile -> {
                val bytes = DurableFileOperations.readEncrypted(
                    encryptedSessionFile,
                    crypto,
                    RecordingAssociatedData.metadata(directory.name, encryptedSessionFile.name),
                )
                RecordingMetadataCodec.decodeSession(bytes)
            }
            plainSessionFile.isFile -> RecordingMetadataCodec.readSession(plainSessionFile)
            else -> return null
        }
        if (session.sessionId != directory.name ||
            session.state !in setOf(PersistedSessionState.RECORDING, PersistedSessionState.FINALIZING)
        ) {
            return null
        }
        val sidecars = directory.listFiles()
            ?: throw IOException("Unable to inspect finalized segments in ${directory.name}.")
        val lastSegmentFile = sidecars
            .filter { SEGMENT_SIDECAR_PATTERN.matches(it.name) }
            .maxByOrNull { file ->
                SEGMENT_INDEX_PATTERN.find(file.name)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            }
        val lastSegment = lastSegmentFile?.let { readSegment(directory, it) }
        val killedStart = lastSegment?.let {
            it.startElapsedRealtimeNanos + samplesToNanos(it.sampleCount, it.sampleRateHz)
        } ?: session.startedElapsedRealtimeNanos
        val recoveredSession = session.copy(state = PersistedSessionState.RECOVERY_NEEDED)
        writeSession(directory, recoveredSession)
        return RecoveryOutcome(
            session = recoveredSession,
            recoveredSegments = emptyList(),
            gaps = listOf(killedGap(directory.name, killedStart, nowElapsedRealtimeNanos)),
            markerFiles = emptyList(),
        )
    }

    private fun decryptCompleteChunks(file: File, marker: SegmentWriteMarker): ByteArray {
        val plaintext = ByteArrayOutputStream()
        val associatedData = RecordingAssociatedData.segment(marker.sessionId, marker.fileName)
        try {
            FileInputStream(file).use { encryptedFile ->
                crypto.newDecryptingStream(encryptedFile, associatedData).use { decrypted ->
                    decrypted.copyTo(plaintext)
                }
            }
        } catch (exception: IOException) {
            if (plaintext.size() == 0) return ByteArray(0)
        }
        return plaintext.toByteArray()
    }

    private fun readMarker(sessionId: String, file: File): SegmentWriteMarker {
        val bytes = if (file.name.endsWith(ENCRYPTED_MARKER_SUFFIX)) {
            try {
                DurableFileOperations.readEncrypted(
                    file,
                    crypto,
                    RecordingAssociatedData.metadata(sessionId, file.name),
                )
            } catch (exception: Exception) {
                throw IOException("Unable to decrypt recovery marker ${file.name}.", exception)
            }
        } else {
            file.readBytes()
        }
        return try {
            RecordingMetadataCodec.decodeWriteMarker(bytes)
        } catch (exception: SerializationException) {
            throw IOException("Invalid recovery marker ${file.name}.", exception)
        }
    }

    private fun validateMarker(directory: File, marker: SegmentWriteMarker) {
        val expectedName = "segment-%06d.aac.ev".format(marker.segmentIndex)
        if (marker.schemaVersion != CURRENT_SCHEMA_VERSION ||
            marker.sessionId != directory.name ||
            marker.segmentIndex <= 0 ||
            marker.fileName != expectedName ||
            marker.startElapsedRealtimeNanos < 0 ||
            marker.startWallTimeMillis < 0 ||
            marker.startFrame < 0 ||
            marker.timeZoneId.isBlank()
        ) {
            throw IOException("Invalid segment recovery marker in ${directory.name}.")
        }
    }

    private fun readSession(directory: File, marker: SegmentWriteMarker): SessionSidecar {
        val encrypted = File(directory, "$SESSION_SIDECAR_NAME.ev")
        val plain = File(directory, SESSION_SIDECAR_NAME)
        val session = if (encrypted.isFile) {
            val bytes = DurableFileOperations.readEncrypted(
                encrypted,
                crypto,
                RecordingAssociatedData.metadata(directory.name, encrypted.name),
            )
            RecordingMetadataCodec.decodeSession(bytes)
        } else if (plain.isFile) {
            RecordingMetadataCodec.readSession(plain)
        } else {
            SessionSidecar(
                sessionId = directory.name,
                startedWallTimeMillis = marker.startWallTimeMillis -
                    marker.startFrame * 1_000L / SAMPLE_RATE_HZ,
                startedElapsedRealtimeNanos = marker.startElapsedRealtimeNanos -
                    marker.startFrame * NANOS_PER_SECOND / SAMPLE_RATE_HZ,
                timeZoneId = marker.timeZoneId,
                state = PersistedSessionState.RECOVERY_NEEDED,
            )
        }
        return session.copy(state = PersistedSessionState.RECOVERY_NEEDED)
    }

    private fun writeSession(directory: File, session: SessionSidecar) {
        val file = File(directory, "$SESSION_SIDECAR_NAME.ev")
        val bytes = RecordingMetadataCodec.encode(session)
        writeEncryptedMetadata(directory, file.name, bytes)
        val plain = File(directory, SESSION_SIDECAR_NAME)
        if (plain.isFile && !plain.delete()) {
            throw IOException("Unable to remove legacy plaintext session metadata.")
        }
    }

    private fun writeEncryptedMetadata(directory: File, fileName: String, bytes: ByteArray) {
        DurableFileOperations.writeEncryptedAtomically(
            File(directory, fileName),
            bytes,
            crypto,
            RecordingAssociatedData.metadata(directory.name, fileName),
        )
    }

    private fun readSegment(directory: File, file: File): SegmentSidecar {
        val bytes = try {
            if (file.name.endsWith(".ev")) {
                DurableFileOperations.readEncrypted(
                    file,
                    crypto,
                    RecordingAssociatedData.metadata(directory.name, file.name),
                )
            } else {
                file.readBytes()
            }
        } catch (exception: Exception) {
            throw IOException("Unable to decrypt finalized segment metadata ${file.name}.", exception)
        }
        return try {
            RecordingMetadataCodec.decodeSegment(bytes)
        } catch (exception: SerializationException) {
            throw IOException("Invalid finalized segment metadata ${file.name}.", exception)
        }
    }

    private fun killedGap(
        sessionId: String,
        startElapsedRealtimeNanos: Long,
        nowElapsedRealtimeNanos: Long,
    ) = RecordingGapEntity(
        gapId = java.util.UUID.randomUUID().toString(),
        sessionId = sessionId,
        startElapsedRealtimeNanos = startElapsedRealtimeNanos,
        endElapsedRealtimeNanos = nowElapsedRealtimeNanos.coerceAtLeast(startElapsedRealtimeNanos),
        reason = RecordingGapReason.KILLED,
        detectedBy = "startup_recovery",
        recovered = false,
    )

    private fun samplesToNanos(sampleCount: Long, sampleRateHz: Int): Long {
        require(sampleCount >= 0 && sampleRateHz > 0)
        return (sampleCount / sampleRateHz) * NANOS_PER_SECOND +
            (sampleCount % sampleRateHz) * NANOS_PER_SECOND / sampleRateHz
    }

    private companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val SESSION_SIDECAR_NAME = "session.json"
        const val ENCRYPTED_MARKER_SUFFIX = ".write.json.ev"
        const val SAMPLE_RATE_HZ = 16_000
        const val AAC_SAMPLES_PER_ACCESS_UNIT = 1_024
        const val NANOS_PER_SECOND = 1_000_000_000L
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
        val MARKER_PATTERN = Regex("segment-[0-9]{6}\\.write\\.json(\\.ev)?")
        val SEGMENT_SIDECAR_PATTERN = Regex("segment-[0-9]{6}\\.json(\\.ev)?")
        val SEGMENT_INDEX_PATTERN = Regex("segment-([0-9]{6})")
    }
}
