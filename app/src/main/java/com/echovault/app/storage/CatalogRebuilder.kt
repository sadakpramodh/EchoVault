package com.echovault.app.storage

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.io.IOException

internal data class CatalogSnapshot(
    val sessions: List<SessionSidecar>,
    val segments: List<SegmentSidecar>,
    val gaps: List<RecordingGapEntity> = emptyList(),
    val bookmarks: List<RecordingBookmarkEntity> = emptyList(),
)

internal class CatalogRebuilder(
    private val sessionsDirectory: File,
    private val crypto: SessionCrypto? = null,
    private val onUndecryptableMetadata: (String, File) -> Unit = { _, _ -> },
) {
    fun rebuild(): CatalogSnapshot {
        if (!sessionsDirectory.exists()) return CatalogSnapshot(emptyList(), emptyList())
        if (!sessionsDirectory.isDirectory) throw IOException("Recording storage path is not a directory.")

        val sessions = mutableMapOf<String, SessionSidecar>()
        val segments = mutableListOf<SegmentSidecar>()
        val bookmarks = mutableListOf<RecordingBookmarkEntity>()
        val sessionDirectories = sessionsDirectory.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedBy { it.name }
            ?: throw IOException("Unable to list recording sessions.")

        for (directory in sessionDirectories) {
            if (!SAFE_SESSION_ID.matches(directory.name)) {
                throw IOException("Invalid recording session directory name ${directory.name}.")
            }
            if (!directory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())) {
                throw IOException("Recording session directory escapes private storage.")
            }
            val persistedSession = readSession(directory)
            val sessionSegments = readSegmentSidecars(directory)
            sessionSegments.forEach(segments::add)
            bookmarks += readBookmarks(directory, sessionSegments)

            val reconstructedSession = persistedSession ?: sessionSegments.firstOrNull()?.let { first ->
                SessionSidecar(
                    sessionId = first.sessionId,
                    startedWallTimeMillis = first.sessionStartedWallTimeMillis,
                    startedElapsedRealtimeNanos = first.sessionStartedElapsedRealtimeNanos,
                    timeZoneId = first.sessionTimeZoneId,
                    state = PersistedSessionState.RECOVERY_NEEDED,
                )
            }
            if (reconstructedSession != null) {
                sessionSegments.forEach { segment ->
                    if (segment.sessionStartedWallTimeMillis != reconstructedSession.startedWallTimeMillis ||
                        segment.sessionStartedElapsedRealtimeNanos != reconstructedSession.startedElapsedRealtimeNanos ||
                        segment.sessionTimeZoneId != reconstructedSession.timeZoneId
                    ) {
                        throw IOException("Segment session metadata does not match ${directory.name}.")
                    }
                }
                val hasUnfinishedWrite = directory.listFiles()
                    ?.any { file ->
                        file.name.endsWith(".part") && !isGapSidecarPart(file.name)
                    }
                    ?: throw IOException("Unable to inspect unfinished writes in ${directory.name}.")
                val needsRecovery = hasUnfinishedWrite ||
                    reconstructedSession.state == PersistedSessionState.RECORDING ||
                    reconstructedSession.state == PersistedSessionState.FINALIZING
                sessions[directory.name] = if (
                    needsRecovery &&
                    reconstructedSession.state != PersistedSessionState.RECOVERY_NEEDED
                ) {
                    reconstructedSession.copy(state = PersistedSessionState.RECOVERY_NEEDED)
                } else {
                    reconstructedSession
                }
            }
        }
        return CatalogSnapshot(
            sessions = sessions.values.sortedBy { it.startedWallTimeMillis },
            segments = segments.sortedWith(compareBy(SegmentSidecar::sessionId, SegmentSidecar::segmentIndex)),
            gaps = rebuildGaps(),
            bookmarks = bookmarks.sortedBy(RecordingBookmarkEntity::createdWallTimeMillis),
        )
    }

    fun rebuildGaps(): List<RecordingGapEntity> {
        if (!sessionsDirectory.exists()) return emptyList()
        if (!sessionsDirectory.isDirectory) throw IOException("Recording storage path is not a directory.")
        val sessionDirectories = listSessionDirectories()
        return sessionDirectories.flatMap { directory ->
            validateSessionDirectory(directory)
            val sidecarBytes = readMetadata(directory, GAPS_SIDECAR_NAME)
                ?: return@flatMap emptyList()
            val sidecar = try {
                RecordingMetadataCodec.decodeGaps(sidecarBytes)
            } catch (exception: kotlinx.serialization.SerializationException) {
                throw IOException("Invalid gap sidecar in ${directory.name}.", exception)
            }
            if (sidecar.schemaVersion != CURRENT_SCHEMA_VERSION ||
                sidecar.sessionId != directory.name ||
                sidecar.gaps.map(RecordingGapRecord::gapId).toSet().size != sidecar.gaps.size
            ) {
                throw IOException("Invalid gap metadata in ${directory.name}.")
            }
            sidecar.gaps.map { gap ->
                val reason = try {
                    RecordingGapReason.valueOf(gap.reason)
                } catch (exception: IllegalArgumentException) {
                    throw IOException("Invalid gap reason in ${directory.name}.", exception)
                }
                if (gap.gapId.isBlank() ||
                    gap.startElapsedRealtimeNanos < 0 ||
                    gap.endElapsedRealtimeNanos?.let { it < gap.startElapsedRealtimeNanos } == true ||
                    gap.detectedBy.isBlank()
                ) {
                    throw IOException("Invalid gap metadata in ${directory.name}.")
                }
                RecordingGapEntity(
                    gapId = gap.gapId,
                    sessionId = sidecar.sessionId,
                    startElapsedRealtimeNanos = gap.startElapsedRealtimeNanos,
                    endElapsedRealtimeNanos = gap.endElapsedRealtimeNanos,
                    reason = reason,
                    detectedBy = gap.detectedBy,
                    recovered = gap.recovered,
                )
            }
        }
    }

    private fun readSession(directory: File): SessionSidecar? {
        val sidecarBytes = readMetadata(directory, SESSION_SIDECAR_NAME) ?: return null
        return try {
            RecordingMetadataCodec.decodeSession(sidecarBytes).also { sidecar ->
                validateSession(sidecar, directory)
            }
        } catch (exception: kotlinx.serialization.SerializationException) {
            throw IOException("Invalid session sidecar in ${directory.name}.", exception)
        }
    }

    private fun readSegmentSidecars(directory: File): List<SegmentSidecar> {
        val segmentFiles = listSessionSidecars(directory)
        return segmentFiles.mapNotNull { segmentFile ->
            val encrypted = segmentFile.name.endsWith(ENCRYPTED_JSON_SUFFIX)
            val baseName = if (encrypted) {
                segmentFile.name.removeSuffix(ENCRYPTED_JSON_SUFFIX)
            } else {
                segmentFile.name.removeSuffix(JSON_SUFFIX)
            }
            val bytes = if (encrypted) {
                readMetadata(directory, baseName + JSON_SUFFIX)
                    ?: return@mapNotNull null
            } else {
                segmentFile.readBytes()
            }
            val sidecar = try {
                RecordingMetadataCodec.decodeSegment(bytes)
            } catch (exception: kotlinx.serialization.SerializationException) {
                throw IOException("Invalid segment sidecar ${segmentFile.name}.", exception)
            }
            validateSegment(sidecar, directory, segmentFile)
            sidecar
        }
    }

    private fun readBookmarks(
        directory: File,
        segments: List<SegmentSidecar>,
    ): List<RecordingBookmarkEntity> {
        val bytes = readMetadata(directory, BOOKMARKS_SIDECAR_NAME) ?: return emptyList()
        val sidecar = try {
            RecordingMetadataCodec.decodeBookmarks(bytes)
        } catch (exception: kotlinx.serialization.SerializationException) {
            throw IOException("Invalid bookmarks sidecar in ${directory.name}.", exception)
        }
        if (sidecar.schemaVersion != CURRENT_SCHEMA_VERSION ||
            sidecar.sessionId != directory.name ||
            sidecar.bookmarks.map(RecordingBookmarkRecord::bookmarkId).toSet().size != sidecar.bookmarks.size
        ) {
            throw IOException("Invalid bookmark metadata in ${directory.name}.")
        }
        val segmentsByIndex = segments.associateBy(SegmentSidecar::segmentIndex)
        return sidecar.bookmarks.map { bookmark ->
            val segment = segmentsByIndex[bookmark.segmentIndex]
            if (bookmark.bookmarkId.isBlank() ||
                bookmark.createdWallTimeMillis < 0 ||
                bookmark.positionMillis < 0 ||
                bookmark.label?.length?.let { it > MAX_BOOKMARK_LABEL_LENGTH } == true ||
                segment == null ||
                bookmark.positionMillis > segment.durationMillis
            ) {
                throw IOException("Invalid bookmark metadata in ${directory.name}.")
            }
            RecordingBookmarkEntity(
                bookmarkId = bookmark.bookmarkId,
                sessionId = directory.name,
                segmentIndex = bookmark.segmentIndex,
                positionMillis = bookmark.positionMillis,
                createdWallTimeMillis = bookmark.createdWallTimeMillis,
                label = bookmark.label,
            )
        }
    }

    private fun readMetadata(directory: File, baseName: String): ByteArray? {
        val encryptedName = "$baseName.ev"
        val encryptedFile = File(directory, encryptedName)
        if (encryptedFile.isFile) {
            val sessionCrypto = crypto
                ?: throw IOException("Unlock the recovery key to read encrypted recording metadata.")
            val sessionId = directory.name
            RecordingAssociatedData.metadataReadCandidates(sessionId, encryptedName).forEach { aad ->
                try {
                    return DurableFileOperations.readEncrypted(encryptedFile, sessionCrypto, aad)
                } catch (_: IOException) {
                    if (!encryptedFile.isFile) return null
                }
            }
            onUndecryptableMetadata(sessionId, encryptedFile)
            return null
        }
        val plainFile = File(directory, baseName)
        return plainFile.takeIf(File::isFile)?.readBytes()
    }

    private fun isGapSidecarPart(fileName: String): Boolean =
        fileName == "$GAPS_SIDECAR_NAME.ev.part" ||
            fileName == "$GAPS_SIDECAR_NAME.part" ||
            (fileName.startsWith("$GAPS_SIDECAR_NAME.ev.") && fileName.endsWith(".part"))

    private fun listSessionDirectories(): List<File> = sessionsDirectory.listFiles()
        ?.filter { it.isDirectory }
        ?.sortedBy { it.name }
        ?: throw IOException("Unable to list recording sessions.")

    private fun listSessionSidecars(directory: File): List<File> =
        directory.listFiles()
            ?.filter { file ->
                SEGMENT_SIDECAR_PATTERN.matches(file.name) &&
                    (file.name.endsWith(ENCRYPTED_JSON_SUFFIX) ||
                        !File(directory, file.name + ".ev").isFile)
            }
            ?.sortedBy { it.name }
            ?: throw IOException("Unable to list sidecars in ${directory.name}.")

    private fun validateSessionDirectory(directory: File) {
        if (!SAFE_SESSION_ID.matches(directory.name)) {
            throw IOException("Invalid recording session directory name ${directory.name}.")
        }
        if (!directory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())) {
            throw IOException("Recording session directory escapes private storage.")
        }
    }

    private fun validateSession(sidecar: SessionSidecar, directory: File) {
        if (sidecar.schemaVersion != CURRENT_SCHEMA_VERSION ||
            sidecar.sessionId != directory.name ||
            !SAFE_SESSION_ID.matches(sidecar.sessionId) ||
            sidecar.startedElapsedRealtimeNanos < 0 ||
            sidecar.startedWallTimeMillis < 0 ||
            sidecar.timeZoneId.isBlank()
        ) {
            throw IOException("Invalid session metadata in ${directory.name}.")
        }
    }

    private fun validateSegment(sidecar: SegmentSidecar, directory: File, sidecarFile: File) {
        val expectedNames = setOf(
            "segment-%06d.aac".format(sidecar.segmentIndex),
            "segment-%06d.aac.ev".format(sidecar.segmentIndex),
        )
        if (sidecar.schemaVersion != CURRENT_SCHEMA_VERSION ||
            sidecar.sessionId != directory.name ||
            sidecar.segmentIndex <= 0 ||
            sidecar.fileName !in expectedNames ||
            sidecar.sessionStartedElapsedRealtimeNanos < 0 ||
            sidecar.sessionStartedWallTimeMillis < 0 ||
            sidecar.startElapsedRealtimeNanos < sidecar.sessionStartedElapsedRealtimeNanos ||
            sidecar.startWallTimeMillis < 0 ||
            sidecar.timeZoneId.isBlank() ||
            sidecar.sampleCount <= 0 ||
            sidecar.sampleRateHz <= 0 ||
            sidecar.durationMillis <= 0 ||
            sidecar.durationMillis != sidecar.sampleCount * 1_000L / sidecar.sampleRateHz ||
            sidecar.byteCount <= 0 ||
            !SHA256_PATTERN.matches(sidecar.sha256) ||
            sidecar.state !in setOf(SegmentFileState.FINALIZED, SegmentFileState.RECOVERED)
        ) {
            throw IOException("Invalid segment metadata in ${sidecarFile.name}.")
        }
        val audioFile = File(directory, sidecar.fileName)
        if (!audioFile.isFile || audioFile.length() != sidecar.byteCount) {
            throw IOException("Segment file is missing or has an unexpected size: ${audioFile.name}.")
        }
    }

    private companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val SESSION_SIDECAR_NAME = "session.json"
        const val GAPS_SIDECAR_NAME = "gaps.json"
        const val BOOKMARKS_SIDECAR_NAME = "bookmarks.json"
        const val JSON_SUFFIX = ".json"
        const val ENCRYPTED_JSON_SUFFIX = ".json.ev"
        const val MAX_BOOKMARK_LABEL_LENGTH = 120
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
        val SEGMENT_SIDECAR_PATTERN = Regex("segment-[0-9]{6}\\.json(\\.ev)?")
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
