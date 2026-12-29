package com.echovault.app.storage

import android.content.Context
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.transcription.TranscriptionJob
import com.echovault.app.transcription.TranscriptionJobSpec
import com.echovault.app.transcription.TranscriptionJobState
import com.echovault.app.transcription.TranscriptionJobStore
import com.echovault.app.transcription.TranscriptSpan
import java.io.File
import java.io.IOException
import java.util.UUID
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
        if (!SAFE_SESSION_ID.matches(gap.sessionId)) {
            throw IOException("Invalid recording session identifier for gap metadata.")
        }
        val sessionDirectory = File(sessionsDirectory, gap.sessionId)
        if (!sessionDirectory.isDirectory ||
            !sessionDirectory.canonicalFile.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())
        ) {
            throw IOException("Recording session directory is unavailable for gap metadata.")
        }
        val encryptedSidecar = File(sessionDirectory, "$GAPS_SIDECAR_NAME.ev")
        val plainSidecar = File(sessionDirectory, GAPS_SIDECAR_NAME)
        val sidecarFile = encryptedSidecar.takeIf(File::isFile) ?: plainSidecar
        val current = if (sidecarFile.isFile) {
            decodeGaps(sidecarFile, gap.sessionId).also { sidecar ->
                if (sidecar.schemaVersion != GAP_SIDECAR_SCHEMA_VERSION || sidecar.sessionId != gap.sessionId) {
                    throw IOException("Gap sidecar does not match the recording session.")
                }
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
        )
        dao.upsertGap(gap)
    }

    fun gaps(sessionId: String): List<RecordingGapEntity> = dao.gaps(sessionId)

    fun sessions(): List<RecordingSessionEntity> = dao.sessions()

    fun segments(sessionId: String): List<AudioSegmentEntity> = dao.segments(sessionId)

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

    fun initialize() {
        rebuildFromSidecars()
        migrateLegacyMetadata()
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

    fun rebuildFromSidecars(): CatalogSnapshot {
        val snapshot = CatalogRebuilder(sessionsDirectory, crypto).rebuild()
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
    ) {
        val file = File(directory, metadataFileName(baseName))
        val sessionCrypto = crypto
        if (sessionCrypto == null) {
            DurableFileOperations.writeAtomically(file, bytes)
        } else {
            DurableFileOperations.writeEncryptedAtomically(
                file,
                bytes,
                sessionCrypto,
                RecordingAssociatedData.metadata(sessionId, file.name),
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
        val sessionCrypto = crypto
        val bytes = if (file.name.endsWith(ENCRYPTED_METADATA_SUFFIX)) {
            sessionCrypto?.let {
                DurableFileOperations.readEncrypted(
                    file,
                    it,
                    RecordingAssociatedData.metadata(sessionId, file.name),
                )
            } ?: throw IOException("Unlock the recovery key to read encrypted gap metadata.")
        } else {
            file.readBytes()
        }
        return RecordingMetadataCodec.decodeGaps(bytes)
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

    private fun safeRecordingFile(relativePath: String): File {
        val file = File(sessionsDirectory, relativePath).canonicalFile
        if (!file.toPath().startsWith(sessionsDirectory.canonicalFile.toPath())) {
            throw IOException("Recording file path escapes private storage.")
        }
        return file
    }

    private fun migrateLegacyMetadata() {
        if (crypto == null || !sessionsDirectory.isDirectory) return
        val snapshot = CatalogRebuilder(sessionsDirectory, crypto).rebuild()
        snapshot.sessions.forEach { sidecar ->
            val directory = File(sessionsDirectory, sidecar.sessionId)
            if (File(directory, SESSION_SIDECAR_NAME).isFile) {
                persistSession(sidecar)
            }
        }
        snapshot.segments.forEach { sidecar ->
            val directory = File(sessionsDirectory, sidecar.sessionId)
            if (File(directory, "segment-%06d.json".format(sidecar.segmentIndex)).isFile) {
                persistSegment(sidecar)
            }
        }
        snapshot.gaps.groupBy(RecordingGapEntity::sessionId).forEach { (id, gaps) ->
            gaps.forEach(::persistGap)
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
        const val SESSIONS_DIRECTORY = "sessions"
        const val SESSION_SIDECAR_NAME = "session.json"
        const val GAPS_SIDECAR_NAME = "gaps.json"
        const val BOOKMARKS_SIDECAR_NAME = "bookmarks.json"
        const val GAP_SIDECAR_SCHEMA_VERSION = 1
        const val ENCRYPTED_METADATA_SUFFIX = ".json.ev"
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
    }
}

internal data class SegmentKey(val sessionId: String, val segmentIndex: Int)
