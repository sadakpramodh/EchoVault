package com.echovault.app.storage

import android.content.Context
import android.util.Log
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.DiagnosticSeverity
import com.echovault.app.recordAppDiagnostic
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.transcription.TranscriptionJob
import com.echovault.app.transcription.TranscriptionJobSpec
import com.echovault.app.transcription.TranscriptionJobState
import com.echovault.app.transcription.TranscriptionJobStore
import com.echovault.app.transcription.TranscriptSpan
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal class RecordingCatalogRepository(
    context: Context,
    sessionCrypto: SessionCrypto? = null,
    databaseOverride: RecordingCatalogDatabase? = null,
) : TranscriptionJobStore {
    private val appContext = context.applicationContext
    private val sessionsDirectory = File(appContext.filesDir, SESSIONS_DIRECTORY)
    private val crypto = sessionCrypto
    private val database = databaseOverride ?: RecordingCatalogDatabase.get(
        appContext,
        sessionCrypto ?: throw IllegalStateException("Unlock the recovery key before opening the catalog."),
    )
    private val dao = database.catalogDao()

    fun persistSession(sidecar: SessionSidecar) {
        val directory = File(sessionsDirectory, sidecar.sessionId)
        writeMetadata(
            directory,
            SESSION_SIDECAR_NAME,
            RecordingMetadataCodec.encode(sidecar),
            sidecar.sessionId,
        )
        dao.upsertSession(sidecar.toEntity())
    }

    fun persistSegment(sidecar: SegmentSidecar) {
        val directory = File(sessionsDirectory, sidecar.sessionId)
        writeMetadata(
            directory,
            "segment-%06d.json".format(sidecar.segmentIndex),
            RecordingMetadataCodec.encode(sidecar),
            sidecar.sessionId,
        )
        dao.upsertSegment(sidecar.toEntity())
    }

    fun persistGap(gap: RecordingGapEntity) {
        synchronized(GAP_WRITE_MUTEX) {
            persistGapLocked(gap)
        }
    }

    private fun persistGapLocked(gap: RecordingGapEntity) {
        if (!SAFE_SESSION_ID.matches(gap.sessionId)) {
            throw IOException("Invalid recording session identifier for gap metadata.")
        }
        val sessionDirectory = File(sessionsDirectory, gap.sessionId)
        if (!sessionDirectory.isDirectory ||
            !sessionDirectory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())
        ) {
            throw IOException("Recording session directory is unavailable for gap metadata.")
        }
        recoverGapSidecarParts(sessionDirectory, gap.sessionId)
        val encryptedSidecar = File(sessionDirectory, "$GAPS_SIDECAR_NAME.ev")
        val plainSidecar = File(sessionDirectory, GAPS_SIDECAR_NAME)
        val sidecarFile = encryptedSidecar.takeIf(File::isFile) ?: plainSidecar
        val current = if (sidecarFile.isFile) {
            try {
                decodeGaps(sidecarFile, gap.sessionId)
            } catch (exception: IOException) {
                if (sidecarFile == encryptedSidecar) {
                    preserveMetadataFile(gap.sessionId, sidecarFile, "UNDECRYPTABLE_METADATA")
                }
                throw IOException("Gap metadata is unreadable; the original was preserved.", exception)
            }
        } else {
            RecordingGapsSidecar(sessionId = gap.sessionId, gaps = emptyList())
        }
        val updated = current.copy(
            gaps = current.gaps.filterNot { it.gapId == gap.gapId } + gap.toRecord(),
        )
        writeMetadata(
            sessionDirectory,
            GAPS_SIDECAR_NAME,
            RecordingMetadataCodec.encode(updated),
            gap.sessionId,
            useUniqueTemporaryFile = true,
        )
        dao.upsertGap(gap)
    }

    fun gaps(sessionId: String): List<RecordingGapEntity> = dao.gaps(sessionId)

    fun sessions(): List<RecordingSessionEntity> = dao.sessions()

    fun segments(sessionId: String): List<AudioSegmentEntity> = dao.segments(sessionId)

    fun finalizedSegmentsAfter(minimumFinalizeTimeMillis: Long): List<AudioSegmentEntity> =
        dao.finalizedSegmentsAfter(minimumFinalizeTimeMillis)

    fun bookmarks(sessionId: String): List<RecordingBookmarkEntity> = dao.bookmarks(sessionId)

    fun transcript(sessionId: String, segmentIndex: Int): TranscriptEntity? =
        dao.transcript(sessionId, segmentIndex)

    fun transcripts(): List<TranscriptEntity> = dao.transcripts()

    fun transcriptRevisions(transcriptId: Long): List<TranscriptRevisionEntity> =
        dao.transcriptRevisions(transcriptId)

    fun transcriptSegments(transcriptId: Long): List<TranscriptSegmentEntity> =
        dao.transcriptSegments(transcriptId)

    fun searchTranscripts(query: String): List<TranscriptEntity> =
        if (query.isBlank()) emptyList() else dao.searchTranscripts(query)

    fun metadataRecoveryNotes(sessionId: String): List<MetadataRecoveryNoteEntity> =
        dao.metadataRecoveryNotes(sessionId)

    fun saveTranscript(
        sessionId: String,
        segmentIndex: Int,
        languageTag: String?,
        modelId: String,
        modelRevision: String,
        text: String,
        createdWallTimeMillis: Long,
    ): TranscriptEntity {
        if (!SAFE_SESSION_ID.matches(sessionId) || segmentIndex <= 0 ||
            modelId.isBlank() || modelRevision.isBlank() || createdWallTimeMillis < 0
        ) {
            throw IllegalArgumentException("Transcript metadata is invalid.")
        }
        val segment = dao.segment(sessionId, segmentIndex)
            ?: throw IOException("The selected audio segment is no longer in the library.")
        var saved: TranscriptEntity? = null
        database.runInTransaction {
            saved = saveTranscriptInTransaction(
                segment = segment,
                languageTag = languageTag,
                modelId = modelId,
                modelRevision = modelRevision,
                text = text,
                createdWallTimeMillis = createdWallTimeMillis,
            )
        }
        return saved ?: throw IllegalStateException("Transcript transaction did not save a result.")
    }

    override fun enqueue(spec: TranscriptionJobSpec, nowMillis: Long): TranscriptionJob {
        if (!SAFE_SESSION_ID.matches(spec.sessionId) || nowMillis < 0) {
            throw IllegalArgumentException("Transcription job metadata is invalid.")
        }
        val segment = dao.segment(spec.sessionId, spec.segmentIndex)
            ?: throw IOException("The selected audio segment is no longer in the library.")
        if (segment.state == SegmentFileState.CORRUPT ||
            !segment.sha256.equals(spec.segmentSha256, ignoreCase = true)
        ) {
            throw IOException("The selected audio segment is not a matching, usable recording.")
        }

        database.runInTransaction {
            dao.insertTranscriptionJob(
                TranscriptionJobEntity(
                    jobId = spec.jobId,
                    sessionId = spec.sessionId,
                    segmentIndex = spec.segmentIndex,
                    segmentSha256 = spec.segmentSha256.lowercase(),
                    modelId = spec.modelId,
                    modelRevision = spec.modelRevision,
                    pipelineParameters = spec.pipelineParameters,
                    state = TranscriptionJobState.QUEUED.name,
                    attemptCount = 0,
                    errorCode = null,
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                ),
            )
        }
        return get(spec.jobId)
            ?: throw IllegalStateException("The transcription job could not be queued.")
    }

    override fun get(jobId: String): TranscriptionJob? =
        dao.transcriptionJob(jobId)?.toTranscriptionJob()

    override fun all(): List<TranscriptionJob> =
        dao.transcriptionJobs().map { it.toTranscriptionJob() }

    fun hasActiveTranscriptionJob(modelId: String, revision: String): Boolean =
        dao.hasActiveTranscriptionJob(modelId, revision)

    override fun tryStart(jobId: String, nowMillis: Long): Boolean {
        if (nowMillis < 0) return false
        return dao.tryStartTranscriptionJob(jobId, nowMillis) == 1
    }

    override fun checkpoints(jobId: String): Map<Int, List<TranscriptSpan>> =
        dao.transcriptionCheckpoints(jobId).associate { checkpoint ->
            checkpoint.chunkIndex to TRANSCRIPT_SPANS_JSON.decodeFromString(
                ListSerializer(TranscriptSpan.serializer()),
                checkpoint.spansJson,
            )
        }

    override fun checkpoint(
        jobId: String,
        chunkIndex: Int,
        spans: List<TranscriptSpan>,
        nowMillis: Long,
    ): Boolean {
        if (chunkIndex < 0 || nowMillis < 0) return false
        validateTranscriptSpans(spans)
        var saved = false
        database.runInTransaction {
            if (dao.transcriptionJob(jobId)?.state == TranscriptionJobState.RUNNING.name) {
                dao.upsertTranscriptionCheckpoint(
                    TranscriptionCheckpointEntity(
                        jobId = jobId,
                        chunkIndex = chunkIndex,
                        spansJson = TRANSCRIPT_SPANS_JSON.encodeToString(
                            ListSerializer(TranscriptSpan.serializer()),
                            spans,
                        ),
                        completedAtMillis = nowMillis,
                    ),
                )
                saved = true
            }
        }
        return saved
    }

    override fun complete(jobId: String, spans: List<TranscriptSpan>, nowMillis: Long): Boolean {
        if (nowMillis < 0) return false
        validateTranscriptSpans(spans)
        var completed = false
        database.runInTransaction {
            val job = dao.transcriptionJob(jobId)
            if (job?.state == TranscriptionJobState.RUNNING.name) {
                val segment = dao.segment(job.sessionId, job.segmentIndex)
                if (segment != null && segment.state != SegmentFileState.CORRUPT &&
                    segment.sha256.equals(job.segmentSha256, ignoreCase = true)
                ) {
                    val transcript = saveTranscriptInTransaction(
                        segment = segment,
                        languageTag = spans.mapNotNull(TranscriptSpan::languageTag).distinct()
                            .singleOrNull(),
                        modelId = job.modelId,
                        modelRevision = job.modelRevision,
                        text = spans.joinToString(" ") { it.text },
                        createdWallTimeMillis = nowMillis,
                    )
                    dao.deleteTranscriptSegments(transcript.transcriptId)
                    if (spans.isNotEmpty()) {
                        dao.insertTranscriptSegments(
                            spans.mapIndexed { index, span ->
                                TranscriptSegmentEntity(
                                    transcriptId = transcript.transcriptId,
                                    ordinal = index,
                                    startTimeMillis = span.startTimeMillis,
                                    endTimeMillis = span.endTimeMillis,
                                    text = span.text,
                                    languageTag = span.languageTag,
                                    confidence = span.confidence,
                                    modelId = job.modelId,
                                    modelRevision = job.modelRevision,
                                )
                            },
                        )
                    }
                    completed = dao.changeTranscriptionJobState(
                        jobId = jobId,
                        allowedStates = listOf(TranscriptionJobState.RUNNING.name),
                        state = TranscriptionJobState.COMPLETED.name,
                        errorCode = null,
                        nowMillis = nowMillis,
                    ) == 1
                }
            }
        }
        return completed
    }

    override fun fail(jobId: String, errorCode: String, nowMillis: Long): Boolean {
        if (nowMillis < 0 || errorCode.isBlank()) return false
        return dao.changeTranscriptionJobState(
            jobId = jobId,
            allowedStates = listOf(TranscriptionJobState.RUNNING.name),
            state = TranscriptionJobState.FAILED.name,
            errorCode = errorCode,
            nowMillis = nowMillis,
        ) == 1
    }

    override fun cancel(jobId: String, nowMillis: Long): Boolean {
        if (nowMillis < 0) return false
        return dao.changeTranscriptionJobState(
            jobId = jobId,
            allowedStates = listOf(
                TranscriptionJobState.QUEUED.name,
                TranscriptionJobState.RUNNING.name,
            ),
            state = TranscriptionJobState.CANCELLED.name,
            errorCode = null,
            nowMillis = nowMillis,
        ) == 1
    }

    override fun retry(jobId: String, nowMillis: Long): Boolean {
        if (nowMillis < 0) return false
        return dao.changeTranscriptionJobState(
            jobId = jobId,
            allowedStates = listOf(
                TranscriptionJobState.FAILED.name,
                TranscriptionJobState.CANCELLED.name,
            ),
            state = TranscriptionJobState.QUEUED.name,
            errorCode = null,
            nowMillis = nowMillis,
        ) == 1
    }

    override fun requeueInterrupted(jobId: String, nowMillis: Long): Boolean {
        if (nowMillis < 0) return false
        return dao.requeueInterruptedTranscriptionJob(jobId, nowMillis) == 1
    }

    fun waveformPeaks(segment: AudioSegmentEntity): ByteArray? {
        val sidecarFile = safeRecordingFile(segment.sidecarRelativePath)
        val expectedName = "segment-%06d.json".format(segment.segmentIndex)
        if (sidecarFile.parentFile?.name != segment.sessionId ||
            sidecarFile.name !in setOf(expectedName, "$expectedName.ev")
        ) {
            throw IOException("Segment metadata path does not match the selected library item.")
        }
        if (!sidecarFile.isFile) throw IOException("Segment metadata is unavailable.")
        val bytes = if (sidecarFile.name.endsWith(".ev")) {
            val sessionCrypto = crypto
                ?: throw IOException("Unlock the recovery key to read encrypted waveform metadata.")
            DurableFileOperations.readEncrypted(
                sidecarFile,
                sessionCrypto,
                RecordingAssociatedData.metadata(segment.sessionId, sidecarFile.name),
            )
        } else {
            sidecarFile.readBytes()
        }
        val sidecar = RecordingMetadataCodec.decodeSegment(bytes)
        if (sidecar.sessionId != segment.sessionId || sidecar.segmentIndex != segment.segmentIndex) {
            throw IOException("Waveform metadata does not match the selected audio segment.")
        }
        if (sidecar.waveformSampleIntervalMillis <= 0) {
            throw IOException("Segment waveform metadata has an invalid sample interval.")
        }
        return sidecar.waveformPeakDataBase64?.let(WaveformEnvelope::decode)
    }

    fun addBookmark(
        sessionId: String,
        segmentIndex: Int,
        positionMillis: Long,
        createdWallTimeMillis: Long,
    ): RecordingBookmarkEntity {
        val segment = dao.segment(sessionId, segmentIndex)
            ?: throw IOException("The selected audio segment is no longer in the library.")
        if (positionMillis !in 0..segment.durationMillis || createdWallTimeMillis < 0) {
            throw IllegalArgumentException("Bookmark position is outside the selected audio segment.")
        }
        val record = RecordingBookmarkRecord(
            bookmarkId = UUID.randomUUID().toString(),
            segmentIndex = segmentIndex,
            positionMillis = positionMillis,
            createdWallTimeMillis = createdWallTimeMillis,
        )
        val directory = safeSessionDirectory(sessionId)
        val sidecarFile = File(directory, metadataFileName(BOOKMARKS_SIDECAR_NAME))
        val current = if (sidecarFile.isFile) {
            decodeBookmarks(sidecarFile, sessionId)
        } else {
            RecordingBookmarksSidecar(sessionId = sessionId, bookmarks = emptyList())
        }
        val updated = current.copy(bookmarks = current.bookmarks + record)
        writeMetadata(
            directory,
            BOOKMARKS_SIDECAR_NAME,
            RecordingMetadataCodec.encode(updated),
            sessionId,
        )
        val entity = record.toEntity(sessionId)
        dao.upsertBookmark(entity)
        return entity
    }

    fun deleteSegments(keys: Set<SegmentKey>): Int {
        if (keys.isEmpty()) return 0
        val selected = keys.map { key ->
            val segment = dao.segment(key.sessionId, key.segmentIndex)
                ?: throw IOException("A selected audio segment is no longer in the library.")
            key to segment
        }
        val selectedFiles = selected.map { (key, segment) ->
            val sessionDirectory = safeSessionDirectory(key.sessionId)
            val audioFile = safeRecordingFile(segment.audioFileRelativePath)
            val sidecarFile = safeRecordingFile(segment.sidecarRelativePath)
            if (audioFile.parentFile?.canonicalFile != sessionDirectory ||
                sidecarFile.parentFile?.canonicalFile != sessionDirectory ||
                audioFile.name !in setOf(
                    "segment-%06d.aac".format(key.segmentIndex),
                    "segment-%06d.aac.ev".format(key.segmentIndex),
                ) ||
                sidecarFile.name !in setOf(
                    "segment-%06d.json".format(key.segmentIndex),
                    "segment-%06d.json.ev".format(key.segmentIndex),
                )
            ) {
                throw IOException("Segment paths do not match the selected library item.")
            }
            if (!audioFile.isFile || !sidecarFile.isFile) {
                throw IOException("Audio or metadata is missing for segment ${segment.segmentIndex}.")
            }
            Triple(key, audioFile, sidecarFile)
        }
        val keysBySession = selectedFiles.map { it.first }.groupBy(SegmentKey::sessionId)
        keysBySession.forEach { (sessionId, sessionKeys) ->
            val existingFile = File(safeSessionDirectory(sessionId), metadataFileName(BOOKMARKS_SIDECAR_NAME))
            if (existingFile.isFile) {
                val current = decodeBookmarks(existingFile, sessionId)
                val removedIndexes = sessionKeys.map(SegmentKey::segmentIndex).toSet()
                val updated = current.copy(
                    bookmarks = current.bookmarks.filterNot { it.segmentIndex in removedIndexes },
                )
                writeMetadata(
                    existingFile.parentFile ?: throw IOException("Bookmarks sidecar directory is unavailable."),
                    BOOKMARKS_SIDECAR_NAME,
                    RecordingMetadataCodec.encode(updated),
                    sessionId,
                )
            }
        }
        selectedFiles.forEach { (_, audio, sidecar) ->
            if (!sidecar.delete()) throw IOException("Unable to delete segment metadata ${sidecar.name}.")
            if (!audio.delete()) throw IOException("Unable to delete audio segment ${audio.name}.")
        }
        database.runInTransaction {
            selectedFiles.forEach { (key, _, _) ->
                dao.deleteBookmarksForSegment(key.sessionId, key.segmentIndex)
                dao.deleteSegment(key.sessionId, key.segmentIndex)
            }
        }
        return selectedFiles.size
    }

    fun deleteBookmark(bookmark: RecordingBookmarkEntity) {
        val directory = safeSessionDirectory(bookmark.sessionId)
        val sidecarFile = File(directory, metadataFileName(BOOKMARKS_SIDECAR_NAME))
        if (sidecarFile.isFile) {
            val current = decodeBookmarks(sidecarFile, bookmark.sessionId)
            writeMetadata(
                directory,
                BOOKMARKS_SIDECAR_NAME,
                RecordingMetadataCodec.encode(
                    current.copy(bookmarks = current.bookmarks.filterNot {
                        it.bookmarkId == bookmark.bookmarkId
                    }),
                ),
                bookmark.sessionId,
            )
        }
        dao.deleteBookmark(bookmark.bookmarkId)
    }

    fun deleteRecordingSession(sessionId: String): Boolean {
        if (!SAFE_SESSION_ID.matches(sessionId)) {
            throw IllegalArgumentException("Recording session identifier is invalid.")
        }
        val session = dao.sessions().firstOrNull { it.sessionId == sessionId } ?: return false
        if (session.state != PersistedSessionState.STOPPED) {
            throw IOException("Only a fully stopped recording can be removed by retention.")
        }
        val directory = safeSessionDirectory(sessionId)
        val retiredDirectory = File(sessionsDirectory, ".retired-$sessionId-${UUID.randomUUID()}")
        val moved = directory.exists()
        if (moved && !directory.renameTo(retiredDirectory)) {
            throw IOException("Recording files could not be safely staged for retention deletion.")
        }
        try {
            database.runInTransaction { dao.deleteSession(sessionId) }
        } catch (exception: Exception) {
            if (moved && !retiredDirectory.renameTo(directory)) {
                exception.addSuppressed(IOException("The recording folder could not be restored after deletion failed."))
            }
            throw IOException("Recording metadata could not be safely removed.", exception)
        }
        if (moved) deleteRetiredDirectory(retiredDirectory)
        return true
    }

    fun cleanupRetiredRecordingDirectories() {
        if (!sessionsDirectory.isDirectory) return
        val retiredDirectories = sessionsDirectory.listFiles()
            ?.filter { it.isDirectory && RETIRED_DIRECTORY_PATTERN.matches(it.name) }
            ?: throw IOException("Unable to inspect retired recording folders.")
        retiredDirectories.forEach(::deleteRetiredDirectory)
    }

    fun initialize() {
        synchronized(INITIALIZATION_MUTEX) {
            cleanupRetiredRecordingDirectories()
            synchronized(GAP_WRITE_MUTEX) {
                recoverGapSidecarParts()
            }
            val snapshot = rebuildFromSidecars()
            if (crypto != null && !dao.isCatalogMigrationComplete(LEGACY_METADATA_MIGRATION_ID)) {
                migrateLegacyMetadata(snapshot)
                dao.insertCatalogMigration(
                    CatalogMigrationEntity(
                        migrationId = LEGACY_METADATA_MIGRATION_ID,
                        completedAtMillis = System.currentTimeMillis().coerceAtLeast(0),
                    ),
                )
            }
            dao.unfinishedSessions().forEach { entity ->
                val sessionDirectory = File(sessionsDirectory, entity.sessionId)
                val sidecarFile = File(sessionDirectory, metadataFileName(SESSION_SIDECAR_NAME))
                val sidecar = if (sidecarFile.isFile) {
                    decodeSession(sidecarFile, entity.sessionId)
                } else {
                    SessionSidecar(
                        sessionId = entity.sessionId,
                        startedWallTimeMillis = entity.startedWallTimeMillis,
                        startedElapsedRealtimeNanos = entity.startedElapsedRealtimeNanos,
                        timeZoneId = entity.timeZoneId,
                        state = entity.state,
                        endedWallTimeMillis = entity.endedWallTimeMillis,
                    )
                }
                persistSession(sidecar.copy(state = PersistedSessionState.RECOVERY_NEEDED))
            }
            RecordingCatalogDatabase.completeLegacyMigration()
        }
    }

    fun rebuildFromSidecars(): CatalogSnapshot {
        val snapshot = CatalogRebuilder(
            sessionsDirectory,
            crypto,
            ::preserveUndecryptableMetadata,
        ).rebuild()
        val desiredSegments = snapshot.segments.associateBy {
            SegmentKey(it.sessionId, it.segmentIndex)
        }
        val desiredSessionIds = snapshot.sessions.map { it.sessionId }.toSet()
        database.runInTransaction {
            val existingSessions = dao.sessions()
            existingSessions
                .flatMap { session -> dao.segments(session.sessionId) }
                .forEach { existing ->
                    val key = SegmentKey(existing.sessionId, existing.segmentIndex)
                    val rebuilt = desiredSegments[key]
                    if (rebuilt == null || !rebuilt.sha256.equals(existing.sha256, ignoreCase = true)) {
                        dao.deleteSegment(key.sessionId, key.segmentIndex)
                    }
                }
            existingSessions
                .filterNot { it.sessionId in desiredSessionIds }
                .forEach { dao.deleteSession(it.sessionId) }
            dao.deleteAllGaps()
            dao.deleteAllBookmarks()
            dao.upsertSessions(snapshot.sessions.map { it.toEntity() })
            dao.upsertSegments(snapshot.segments.map { it.toEntity() })
            dao.upsertGaps(snapshot.gaps)
            dao.upsertBookmarks(snapshot.bookmarks)
        }
        return snapshot
    }

    private fun saveTranscriptInTransaction(
        segment: AudioSegmentEntity,
        languageTag: String?,
        modelId: String,
        modelRevision: String,
        text: String,
        createdWallTimeMillis: Long,
    ): TranscriptEntity {
        val existing = dao.transcript(segment.sessionId, segment.segmentIndex)
        val updated = if (existing == null) {
            val candidate = TranscriptEntity(
                sessionId = segment.sessionId,
                segmentIndex = segment.segmentIndex,
                languageTag = languageTag,
                modelId = modelId,
                modelRevision = modelRevision,
                text = text,
                createdWallTimeMillis = createdWallTimeMillis,
                updatedWallTimeMillis = createdWallTimeMillis,
            )
            candidate.copy(transcriptId = dao.insertTranscript(candidate))
        } else {
            existing.copy(
                languageTag = languageTag,
                modelId = modelId,
                modelRevision = modelRevision,
                text = text,
                updatedWallTimeMillis = createdWallTimeMillis,
            ).also(dao::updateTranscript)
        }
        dao.insertTranscriptRevision(
            TranscriptRevisionEntity(
                transcriptId = updated.transcriptId,
                revisionNumber = dao.transcriptRevisions(updated.transcriptId).size + 1,
                languageTag = languageTag,
                modelId = modelId,
                modelRevision = modelRevision,
                text = text,
                createdWallTimeMillis = createdWallTimeMillis,
            ),
        )
        return updated
    }

    private fun validateTranscriptSpans(spans: List<TranscriptSpan>) {
        require(spans.all { span ->
            span.startTimeMillis >= 0 &&
                span.endTimeMillis > span.startTimeMillis &&
                span.text.isNotBlank() &&
                (span.confidence == null || span.confidence in 0f..1f)
        }) { "Transcript segment metadata is invalid." }
    }

    private fun TranscriptionJobEntity.toTranscriptionJob(): TranscriptionJob =
        TranscriptionJob(
            spec = TranscriptionJobSpec(
                sessionId = sessionId,
                segmentIndex = segmentIndex,
                segmentSha256 = segmentSha256,
                modelId = modelId,
                modelRevision = modelRevision,
                pipelineParameters = pipelineParameters,
            ),
            state = TranscriptionJobState.valueOf(state),
            attemptCount = attemptCount,
            errorCode = errorCode,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
        )

    private fun SessionSidecar.toEntity() = RecordingSessionEntity(
        sessionId = sessionId,
        startedWallTimeMillis = startedWallTimeMillis,
        startedElapsedRealtimeNanos = startedElapsedRealtimeNanos,
        timeZoneId = timeZoneId,
        state = state,
        endedWallTimeMillis = endedWallTimeMillis,
    )

    private fun RecordingGapEntity.toRecord() = RecordingGapRecord(
        gapId = gapId,
        startElapsedRealtimeNanos = startElapsedRealtimeNanos,
        endElapsedRealtimeNanos = endElapsedRealtimeNanos,
        reason = reason.name,
        detectedBy = detectedBy,
        recovered = recovered,
    )

    private fun RecordingBookmarkRecord.toEntity(sessionId: String) = RecordingBookmarkEntity(
        bookmarkId = bookmarkId,
        sessionId = sessionId,
        segmentIndex = segmentIndex,
        positionMillis = positionMillis,
        createdWallTimeMillis = createdWallTimeMillis,
        label = label,
    )

    private fun writeMetadata(
        directory: File,
        baseName: String,
        bytes: ByteArray,
        sessionId: String,
        useUniqueTemporaryFile: Boolean = false,
    ) {
        val file = File(directory, metadataFileName(baseName))
        val temporaryFile = if (useUniqueTemporaryFile) {
            File(directory, "${file.name}.${System.currentTimeMillis()}-${UUID.randomUUID()}.part")
        } else {
            null
        }
        val sessionCrypto = crypto
        if (sessionCrypto == null) {
            DurableFileOperations.writeAtomically(file, bytes, temporaryFile)
        } else {
            DurableFileOperations.writeEncryptedAtomically(
                file,
                bytes,
                sessionCrypto,
                RecordingAssociatedData.metadata(sessionId, file.name),
                temporaryFile,
            )
            val legacyFile = File(directory, baseName)
            if (legacyFile.isFile && !legacyFile.delete()) {
                throw IOException("Unable to remove plaintext metadata file ${legacyFile.name}.")
            }
        }
    }

    private fun metadataFileName(baseName: String): String =
        if (crypto == null) baseName else "$baseName.ev"

    private fun decodeSession(file: File, sessionId: String): SessionSidecar {
        val sessionCrypto = crypto
        val bytes = if (file.name.endsWith(ENCRYPTED_METADATA_SUFFIX)) {
            sessionCrypto?.let {
                DurableFileOperations.readEncrypted(
                    file,
                    it,
                    RecordingAssociatedData.metadata(sessionId, file.name),
                )
            } ?: throw IOException("Unlock the recovery key to read encrypted session metadata.")
        } else {
            file.readBytes()
        }
        return RecordingMetadataCodec.decodeSession(bytes)
    }

    private fun decodeGaps(file: File, sessionId: String): RecordingGapsSidecar {
        val bytes = if (file.name.endsWith(ENCRYPTED_METADATA_SUFFIX)) {
            readEncryptedMetadata(file, sessionId, listOf(file.name))
        } else {
            file.readBytes()
        }
        return decodeGapSidecar(bytes, sessionId)
    }

    private fun decodeGapSidecar(bytes: ByteArray, sessionId: String): RecordingGapsSidecar {
        val sidecar = try {
            RecordingMetadataCodec.decodeGaps(bytes)
        } catch (exception: SerializationException) {
            throw IOException("Gap metadata is invalid.", exception)
        }
        if (sidecar.schemaVersion != GAP_SIDECAR_SCHEMA_VERSION ||
            sidecar.sessionId != sessionId ||
            sidecar.gaps.map(RecordingGapRecord::gapId).toSet().size != sidecar.gaps.size ||
            sidecar.gaps.any { gap ->
                gap.gapId.isBlank() ||
                    gap.startElapsedRealtimeNanos < 0 ||
                    gap.endElapsedRealtimeNanos?.let { it < gap.startElapsedRealtimeNanos } == true ||
                    gap.detectedBy.isBlank() ||
                    RecordingGapReason.values().none { it.name == gap.reason }
            }
        ) {
            throw IOException("Gap sidecar does not match the recording session.")
        }
        return sidecar
    }

    private fun readEncryptedMetadata(
        file: File,
        sessionId: String,
        associatedFileNames: List<String>,
    ): ByteArray {
        val sessionCrypto = crypto
            ?: throw IOException("Unlock the recovery key to read encrypted recording metadata.")
        var lastFailure: IOException? = null
        val aadCandidates = associatedFileNames
            .flatMap { RecordingAssociatedData.metadataReadCandidates(sessionId, it) }
            .distinctBy { it.contentToString() }
        aadCandidates.forEach { aad ->
            try {
                return DurableFileOperations.readEncrypted(file, sessionCrypto, aad)
            } catch (exception: IOException) {
                if (!file.isFile) throw exception
                lastFailure = exception
            }
        }
        throw IOException("Unable to decrypt metadata file ${file.name}.", lastFailure)
    }

    private fun recoverGapSidecarParts() {
        if (crypto == null || !sessionsDirectory.isDirectory) return
        val directories = sessionsDirectory.listFiles()
            ?.filter(File::isDirectory)
            ?.sortedBy(File::getName)
            ?: throw IOException("Unable to list recording sessions for gap recovery.")
        directories.forEach { directory ->
            if (!SAFE_SESSION_ID.matches(directory.name) ||
                !directory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())
            ) {
                throw IOException("Invalid recording session directory during gap recovery.")
            }
            recoverGapSidecarParts(directory, directory.name)
        }
    }

    private fun recoverGapSidecarParts(sessionDirectory: File, sessionId: String) {
        val parts = sessionDirectory.listFiles()
            ?.filter { it.isFile && isGapSidecarPart(it.name) }
            ?.sortedBy(File::getName)
            ?: throw IOException("Unable to inspect gap metadata writes.")
        if (parts.isEmpty()) return

        val target = File(sessionDirectory, "$GAPS_SIDECAR_NAME.ev")
        val targetIsReadable = if (target.isFile) {
            try {
                decodeGaps(target, sessionId)
                true
            } catch (exception: IOException) {
                preserveMetadataFile(sessionId, target, "UNDECRYPTABLE_METADATA")
                false
            }
        } else {
            false
        }

        val validParts = mutableListOf<File>()
        parts.forEach { part ->
            try {
                decodeGapPart(part, sessionId, target.name)
                validParts += part
            } catch (exception: IOException) {
                preserveMetadataFile(sessionId, part, "UNDECRYPTABLE_GAP_PART")
            }
        }

        if (target.exists()) {
            val reason = if (targetIsReadable) {
                "UNCOMMITTED_GAP_PART"
            } else {
                "PART_BLOCKED_BY_UNREADABLE_TARGET"
            }
            validParts.forEach { preserveMetadataFile(sessionId, it, reason) }
            return
        }
        if (validParts.isEmpty()) return

        val selected = validParts.maxWithOrNull(
            compareBy<File> { it.lastModified() }.thenBy { it.name },
        ) ?: return
        DurableFileOperations.moveFileAtomically(selected, target, replaceExisting = false)
        validParts.filterNot { it == selected }.forEach {
            preserveMetadataFile(sessionId, it, "SUPERSEDED_GAP_PART")
        }
    }

    private fun decodeGapPart(partFile: File, sessionId: String, finalFileName: String) {
        val bytes = readEncryptedMetadata(
            partFile,
            sessionId,
            listOf(finalFileName, partFile.name),
        )
        decodeGapSidecar(bytes, sessionId)
    }

    private fun isGapSidecarPart(fileName: String): Boolean =
        fileName == "$GAPS_SIDECAR_NAME.ev.part" ||
            fileName == "$GAPS_SIDECAR_NAME.part" ||
            (fileName.startsWith("$GAPS_SIDECAR_NAME.ev.") && fileName.endsWith(".part"))

    private fun preserveUndecryptableMetadata(sessionId: String, file: File) {
        preserveMetadataFile(sessionId, file, "UNDECRYPTABLE_METADATA")
    }

    private fun preserveMetadataFile(sessionId: String, file: File, reasonCode: String) {
        if (!file.isFile) return
        val directory = safeSessionDirectory(sessionId)
        val original = file.canonicalFile
        if (original.parentFile != directory.canonicalFile ||
            !original.name.matches(Regex("[A-Za-z0-9_.-]{1,160}"))
        ) {
            throw IOException("Refusing to quarantine metadata outside its session directory.")
        }
        val byteCount = original.length()
        val sha256 = DurableFileOperations.sha256(original)
        val quarantineDirectory = File(directory, RECOVERY_QUARANTINE_DIRECTORY)
        if (!quarantineDirectory.isDirectory && !quarantineDirectory.mkdirs()) {
            throw IOException("Unable to create metadata recovery quarantine.")
        }
        val baseName = "${original.name}.$sha256.copy"
        var quarantinedFile = File(quarantineDirectory, baseName)
        if (quarantinedFile.exists() &&
            (quarantinedFile.length() != byteCount ||
                DurableFileOperations.sha256(quarantinedFile) != sha256)
        ) {
            quarantinedFile = File(quarantineDirectory, "${original.name}.$sha256.${UUID.randomUUID()}.copy")
        }
        if (!quarantinedFile.isFile) {
            val temporary = File(quarantineDirectory, ".${UUID.randomUUID()}.part")
            try {
                FileInputStream(original).use { input ->
                    FileOutputStream(temporary, false).use { output ->
                        input.copyTo(output)
                        output.flush()
                        output.fd.sync()
                    }
                }
                if (temporary.length() != byteCount ||
                    DurableFileOperations.sha256(temporary) != sha256 ||
                    DurableFileOperations.sha256(original) != sha256
                ) {
                    throw IOException("Metadata changed while being preserved.")
                }
                try {
                    DurableFileOperations.moveFileAtomically(
                        temporary,
                        quarantinedFile,
                        replaceExisting = false,
                    )
                } catch (exception: IOException) {
                    if (!quarantinedFile.isFile ||
                        quarantinedFile.length() != byteCount ||
                        DurableFileOperations.sha256(quarantinedFile) != sha256
                    ) {
                        throw exception
                    }
                }
            } finally {
                if (temporary.exists() && !temporary.delete()) {
                    throw IOException("Unable to clean a temporary metadata quarantine copy.")
                }
            }
        }

        val relativePath = "$sessionId/$RECOVERY_QUARANTINE_DIRECTORY/${quarantinedFile.name}"
        val noteId = UUID.nameUUIDFromBytes(
            "$sessionId\u0000${original.name}\u0000$sha256".toByteArray(),
        ).toString()
        dao.insertMetadataRecoveryNote(
            MetadataRecoveryNoteEntity(
                noteId = noteId,
                sessionId = sessionId,
                fileName = original.name,
                quarantineRelativePath = relativePath,
                byteCount = byteCount,
                sha256 = sha256,
                reasonCode = reasonCode,
                createdAtMillis = System.currentTimeMillis().coerceAtLeast(0),
            ),
        )
        recordAppDiagnostic(
            appContext,
            DiagnosticComponent.STORAGE,
            DiagnosticEvent.CATALOG_METADATA_QUARANTINED,
            DiagnosticSeverity.WARNING,
        )
        Log.w(
            RECOVERY_LOG_TAG,
            "Preserved unreadable recording metadata: bytes=$byteCount reason=$reasonCode",
        )
    }

    private fun decodeBookmarks(file: File, sessionId: String): RecordingBookmarksSidecar {
        val sessionCrypto = crypto
        val bytes = if (file.name.endsWith(ENCRYPTED_METADATA_SUFFIX)) {
            sessionCrypto?.let {
                DurableFileOperations.readEncrypted(
                    file,
                    it,
                    RecordingAssociatedData.metadata(sessionId, file.name),
                )
            } ?: throw IOException("Unlock the recovery key to read encrypted bookmarks.")
        } else {
            file.readBytes()
        }
        return RecordingMetadataCodec.decodeBookmarks(bytes)
    }

    private fun safeSessionDirectory(sessionId: String): File {
        if (!SAFE_SESSION_ID.matches(sessionId)) {
            throw IOException("Invalid recording session identifier.")
        }
        val directory = File(sessionsDirectory, sessionId).canonicalFile
        if (!directory.isDirectory ||
            !directory.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())
        ) {
            throw IOException("Recording session directory is unavailable.")
        }
        return directory
    }

    private fun deleteRetiredDirectory(directory: File) {
        val sessionsRoot = sessionsDirectory.canonicalFile.toPath()
        val canonicalDirectory = directory.canonicalFile.toPath()
        if (!canonicalDirectory.startsWith(sessionsRoot) ||
            !RETIRED_DIRECTORY_PATTERN.matches(directory.name)
        ) {
            throw IOException("Retired recording path is outside the app recording directory.")
        }
        fun deleteTree(current: File) {
            if (Files.isSymbolicLink(current.toPath())) {
                throw IOException("Refusing to follow a link in a retired recording folder.")
            }
            val canonicalCurrent = current.canonicalFile.toPath()
            if (!canonicalCurrent.startsWith(canonicalDirectory)) {
                throw IOException("Retired recording entry resolves outside its staged directory.")
            }
            val children = current.listFiles()
                ?: if (current.isDirectory) throw IOException("Unable to inspect retired recording directory.")
                else null
            children?.forEach { child ->
                if (child.isDirectory) deleteTree(child)
                else if (!child.delete()) throw IOException("Retired recording file could not be deleted.")
            }
            if (!current.delete()) throw IOException("Retired recording directory could not be deleted.")
        }
        deleteTree(directory)
    }

    private fun safeRecordingFile(relativePath: String): File {
        val file = File(sessionsDirectory, relativePath).canonicalFile
        if (!file.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())) {
            throw IOException("Recording file path escapes private storage.")
        }
        return file
    }

    private fun migrateLegacyMetadata(snapshot: CatalogSnapshot) {
        if (crypto == null || !sessionsDirectory.isDirectory) return
        snapshot.sessions.forEach { sidecar ->
            val directory = File(sessionsDirectory, sidecar.sessionId)
            if (File(directory, SESSION_SIDECAR_NAME).isFile &&
                !File(directory, "$SESSION_SIDECAR_NAME.ev").exists()
            ) {
                persistSession(sidecar)
            }
        }
        snapshot.segments.forEach { sidecar ->
            val directory = File(sessionsDirectory, sidecar.sessionId)
            val sidecarName = "segment-%06d.json".format(sidecar.segmentIndex)
            if (File(directory, sidecarName).isFile &&
                !File(directory, "$sidecarName.ev").exists()
            ) {
                persistSegment(sidecar)
            }
        }
        snapshot.gaps.groupBy(RecordingGapEntity::sessionId).forEach { (sessionId, gaps) ->
            val directory = File(sessionsDirectory, sessionId)
            if (File(directory, GAPS_SIDECAR_NAME).isFile &&
                !File(directory, "$GAPS_SIDECAR_NAME.ev").exists()
            ) {
                gaps.forEach(::persistGap)
            }
        }
    }

    private fun SegmentSidecar.toEntity(): AudioSegmentEntity {
        val prefix = "$sessionId/"
        val sidecarName = "segment-%06d.json".format(segmentIndex)
        val encryptedSidecar = File(File(sessionsDirectory, sessionId), "$sidecarName.ev")
        val sidecarFileName = if (encryptedSidecar.isFile) encryptedSidecar.name else sidecarName
        return AudioSegmentEntity(
            sessionId = sessionId,
            segmentIndex = segmentIndex,
            audioFileRelativePath = prefix + fileName,
            sidecarRelativePath = prefix + sidecarFileName,
            startWallTimeMillis = startWallTimeMillis,
            startElapsedRealtimeNanos = startElapsedRealtimeNanos,
            timeZoneId = timeZoneId,
            sampleCount = sampleCount,
            sampleRateHz = sampleRateHz,
            durationMillis = durationMillis,
            byteCount = byteCount,
            sha256 = sha256,
            state = state,
        )
    }

    private companion object {
        val TRANSCRIPT_SPANS_JSON = Json { encodeDefaults = true }
        val INITIALIZATION_MUTEX = Any()
        val GAP_WRITE_MUTEX = Any()
        const val SESSIONS_DIRECTORY = "sessions"
        const val SESSION_SIDECAR_NAME = "session.json"
        const val GAPS_SIDECAR_NAME = "gaps.json"
        const val BOOKMARKS_SIDECAR_NAME = "bookmarks.json"
        const val GAP_SIDECAR_SCHEMA_VERSION = 1
        const val ENCRYPTED_METADATA_SUFFIX = ".json.ev"
        const val LEGACY_METADATA_MIGRATION_ID = "legacy-sidecars-to-encrypted-v1"
        const val RECOVERY_QUARANTINE_DIRECTORY = ".recovery-quarantine"
        const val RECOVERY_LOG_TAG = "EchoVaultMetadata"
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
        val RETIRED_DIRECTORY_PATTERN = Regex("\\.retired-[A-Za-z0-9_-]+-[0-9a-f-]{36}")
    }
}

internal data class SegmentKey(val sessionId: String, val segmentIndex: Int)
