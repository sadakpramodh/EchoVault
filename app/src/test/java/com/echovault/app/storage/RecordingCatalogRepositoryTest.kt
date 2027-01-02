package com.echovault.app.storage

import androidx.room.Room
import com.echovault.app.transcription.TranscriptionJobSpec
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RecordingCatalogRepositoryTest {
    @Test
    fun retentionRemovesStoppedSessionFilesButNeverRecoveryNeededSessions() {
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        val sessionsDirectory = File(context.filesDir, "sessions")
        val stoppedId = UUID.randomUUID().toString()
        val recoveryId = UUID.randomUUID().toString()
        val stoppedDirectory = File(sessionsDirectory, stoppedId).apply { mkdirs() }
        val recoveryDirectory = File(sessionsDirectory, recoveryId).apply { mkdirs() }
        File(stoppedDirectory, "segment.aac.ev").writeBytes(byteArrayOf(1, 2, 3))
        File(recoveryDirectory, "segment.aac.ev").writeBytes(byteArrayOf(4, 5, 6))
        try {
            val dao = database.catalogDao()
            dao.upsertSession(
                RecordingSessionEntity(
                    sessionId = stoppedId,
                    startedWallTimeMillis = 1_735_000_000_000L,
                    startedElapsedRealtimeNanos = 1,
                    timeZoneId = "UTC",
                    state = PersistedSessionState.STOPPED,
                    endedWallTimeMillis = 1_735_000_001_000L,
                ),
            )
            dao.upsertSession(
                RecordingSessionEntity(
                    sessionId = recoveryId,
                    startedWallTimeMillis = 1_735_000_000_000L,
                    startedElapsedRealtimeNanos = 1,
                    timeZoneId = "UTC",
                    state = PersistedSessionState.RECOVERY_NEEDED,
                    endedWallTimeMillis = null,
                ),
            )
            val repository = RecordingCatalogRepository(context, databaseOverride = database)

            assertThrows(IOException::class.java) {
                repository.deleteRecordingSession(recoveryId)
            }
            assertTrue(recoveryDirectory.isDirectory)
            assertTrue(repository.deleteRecordingSession(stoppedId))
            assertFalse(stoppedDirectory.exists())
            assertEquals(listOf(recoveryId), dao.sessions().map { it.sessionId })
        } finally {
            database.close()
            stoppedDirectory.deleteRecursively()
            recoveryDirectory.deleteRecursively()
        }
    }

    @Test
    fun transcriptWritesCreateRevisionHistoryAndSearchIndexEntries() {
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val sessionId = UUID.randomUUID().toString()
            val started = 1_735_000_000_000L
            database.catalogDao().upsertSession(
                RecordingSessionEntity(
                    sessionId = sessionId,
                    startedWallTimeMillis = started,
                    startedElapsedRealtimeNanos = 10_000_000_000L,
                    timeZoneId = "UTC",
                    state = PersistedSessionState.STOPPED,
                    endedWallTimeMillis = started + 10_000,
                ),
            )
            database.catalogDao().upsertSegment(
                AudioSegmentEntity(
                    sessionId = sessionId,
                    segmentIndex = 1,
                    audioFileRelativePath = "$sessionId/segment-000001.aac",
                    sidecarRelativePath = "$sessionId/segment-000001.json",
                    startWallTimeMillis = started,
                    startElapsedRealtimeNanos = 10_000_000_000L,
                    timeZoneId = "UTC",
                    sampleCount = 160_000,
                    sampleRateHz = 16_000,
                    durationMillis = 10_000,
                    byteCount = 32_000,
                    sha256 = "a".repeat(64),
                    state = SegmentFileState.FINALIZED,
                ),
            )
            val repository = RecordingCatalogRepository(context, databaseOverride = database)

            val initial = repository.saveTranscript(
                sessionId = sessionId,
                segmentIndex = 1,
                languageTag = "te",
                modelId = "indic-conformer",
                modelRevision = "test-revision",
                text = "నమస్కారం EchoVault",
                createdWallTimeMillis = started + 10_001,
            )
            val corrected = repository.saveTranscript(
                sessionId = sessionId,
                segmentIndex = 1,
                languageTag = "te",
                modelId = "user-edit",
                modelRevision = "manual",
                text = "నమస్కారం EchoVault!",
                createdWallTimeMillis = started + 10_002,
            )

            assertEquals(initial.transcriptId, corrected.transcriptId)
            assertEquals(2, repository.transcriptRevisions(corrected.transcriptId).size)
            assertEquals(
                corrected,
                repository.searchTranscripts("\"నమస్కారం\"").single(),
            )
            val restored = repository.saveTranscript(
                sessionId = sessionId,
                segmentIndex = 1,
                languageTag = initial.languageTag,
                modelId = "user-edit",
                modelRevision = "manual",
                text = initial.text,
                createdWallTimeMillis = started + 10_003,
            )
            assertEquals(initial.text, restored.text)
            assertEquals(3, repository.transcriptRevisions(restored.transcriptId).size)
            assertEquals(restored, repository.searchTranscripts("\"నమస్కారం\"").single())
        } finally {
            database.close()
        }
    }

    @Test
    fun sidecarRebuildPreservesDerivedTranscriptAndQueueForUnchangedAudio() {
        val context = RuntimeEnvironment.getApplication()
        val database = Room.inMemoryDatabaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        val sessionId = UUID.randomUUID().toString()
        val started = 1_735_000_000_000L
        val sessionDirectory = File(context.filesDir, "sessions/$sessionId").apply { mkdirs() }
        val audioFile = File(sessionDirectory, "segment-000001.aac").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = started,
            startedElapsedRealtimeNanos = 10_000_000_000L,
            timeZoneId = "UTC",
            state = PersistedSessionState.STOPPED,
            endedWallTimeMillis = started + 1_000,
        )
        val segment = SegmentSidecar(
            sessionId = sessionId,
            segmentIndex = 1,
            fileName = audioFile.name,
            sessionStartedWallTimeMillis = started,
            sessionStartedElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
            sessionTimeZoneId = session.timeZoneId,
            startWallTimeMillis = started,
            startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
            timeZoneId = session.timeZoneId,
            sampleCount = 16_000,
            sampleRateHz = 16_000,
            durationMillis = 1_000,
            byteCount = audioFile.length(),
            sha256 = DurableFileOperations.sha256(audioFile),
        )
        DurableFileOperations.writeAtomically(
            File(sessionDirectory, "session.json"),
            RecordingMetadataCodec.encode(session),
        )
        DurableFileOperations.writeAtomically(
            File(sessionDirectory, "segment-000001.json"),
            RecordingMetadataCodec.encode(segment),
        )
        val repository = RecordingCatalogRepository(context, databaseOverride = database)

        try {
            repository.rebuildFromSidecars()
            val transcript = repository.saveTranscript(
                sessionId = sessionId,
                segmentIndex = 1,
                languageTag = "en",
                modelId = "test-model",
                modelRevision = "test-revision",
                text = "derived words survive index rebuild",
                createdWallTimeMillis = started + 1_001,
            )
            val queued = repository.enqueue(
                TranscriptionJobSpec(
                    sessionId = sessionId,
                    segmentIndex = 1,
                    segmentSha256 = segment.sha256,
                    modelId = "test-model",
                    modelRevision = "test-revision",
                    pipelineParameters = "test-pipeline-v1",
                ),
                nowMillis = started + 1_002,
            )

            repository.initialize()

            assertEquals(transcript, repository.transcript(sessionId, 1))
            assertEquals(1, repository.transcriptRevisions(transcript.transcriptId).size)
            assertEquals(transcript, repository.searchTranscripts("\"derived\"").single())
            assertEquals(queued, repository.get(queued.spec.jobId))
        } finally {
            database.close()
            File(context.filesDir, "sessions/$sessionId").deleteRecursively()
        }
    }

    @Test
    fun recreatesRoomCatalogAfterDatabaseDeletion() {
        val context = RuntimeEnvironment.getApplication()
        val sessionId = UUID.randomUUID().toString()
        val databaseName = "echovault-rebuild-${UUID.randomUUID()}.db"
        val sessionsDirectory = File(context.filesDir, "sessions")
        val sessionDirectory = File(sessionsDirectory, sessionId).apply { mkdirs() }
        var database = Room.databaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
            databaseName,
        ).allowMainThreadQueries().build()

        try {
            val session = SessionSidecar(
                sessionId = sessionId,
                startedWallTimeMillis = 1_735_000_000_000L,
                startedElapsedRealtimeNanos = 10_000_000_000L,
                timeZoneId = "UTC",
                state = PersistedSessionState.STOPPED,
                endedWallTimeMillis = 1_735_000_001_000L,
            )
            val audioFile = File(sessionDirectory, "segment-000001.aac")
            audioFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            val segment = SegmentSidecar(
                sessionId = sessionId,
                segmentIndex = 1,
                fileName = audioFile.name,
                sessionStartedWallTimeMillis = session.startedWallTimeMillis,
                sessionStartedElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
                sessionTimeZoneId = session.timeZoneId,
                startWallTimeMillis = session.startedWallTimeMillis,
                startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
                timeZoneId = session.timeZoneId,
                sampleCount = 1_024,
                sampleRateHz = 16_000,
                durationMillis = 64,
                byteCount = audioFile.length(),
                sha256 = DurableFileOperations.sha256(audioFile),
            )
            DurableFileOperations.writeAtomically(
                File(sessionDirectory, "session.json"),
                RecordingMetadataCodec.encode(session),
            )
            DurableFileOperations.writeAtomically(
                File(sessionDirectory, "segment-000001.json"),
                RecordingMetadataCodec.encode(segment),
            )

            val originalRepository = RecordingCatalogRepository(context, databaseOverride = database)
            originalRepository.rebuildFromSidecars()
            val originalBookmark = originalRepository.addBookmark(
                sessionId = sessionId,
                segmentIndex = 1,
                positionMillis = 32,
                createdWallTimeMillis = 1_735_000_000_032L,
            )
            val originalGap = RecordingGapEntity(
                gapId = UUID.randomUUID().toString(),
                sessionId = sessionId,
                startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos + 1_000_000L,
                endElapsedRealtimeNanos = session.startedElapsedRealtimeNanos + 2_000_000L,
                reason = RecordingGapReason.SILENCED,
                detectedBy = "test",
                recovered = true,
            )
            originalRepository.persistGap(originalGap)
            val originalSessions = database.catalogDao().sessions()
            val originalSegments = database.catalogDao().segments(sessionId)
            val originalGaps = database.catalogDao().gaps(sessionId)
            val originalBookmarks = database.catalogDao().bookmarks(sessionId)
            assertEquals(1, originalSessions.size)
            assertEquals(1, originalSegments.size)
            assertEquals(listOf(originalGap), originalGaps)
            assertEquals(listOf(originalBookmark), originalBookmarks)

            database.close()
            context.deleteDatabase(databaseName)
            database = Room.databaseBuilder(
                context,
                RecordingCatalogDatabase::class.java,
                databaseName,
            ).allowMainThreadQueries().build()

            val rebuiltRepository = RecordingCatalogRepository(context, databaseOverride = database)
            val rebuiltFromFiles = rebuiltRepository.rebuildFromSidecars()

            assertEquals(1, rebuiltFromFiles.sessions.size)
            assertEquals(1, rebuiltFromFiles.segments.size)
            assertEquals(listOf(originalGap), rebuiltFromFiles.gaps)
            assertEquals(originalSessions, database.catalogDao().sessions())
            assertEquals(originalSegments, database.catalogDao().segments(sessionId))
            assertEquals(originalGaps, database.catalogDao().gaps(sessionId))
            assertEquals(originalBookmarks, database.catalogDao().bookmarks(sessionId))

            rebuiltRepository.deleteSegments(setOf(SegmentKey(sessionId, 1)))
            assertEquals(0, database.catalogDao().segments(sessionId).size)
            assertEquals(0, database.catalogDao().bookmarks(sessionId).size)
            assertEquals(false, audioFile.exists())
            assertEquals(false, File(sessionDirectory, "segment-000001.json").exists())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
            File(sessionsDirectory, sessionId).deleteRecursively()
        }
    }
}
