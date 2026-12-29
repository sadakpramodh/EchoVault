package com.echovault.app.storage

import androidx.room.Room
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RecordingCatalogRepositoryTest {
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

            val originalRepository = RecordingCatalogRepository(context, database)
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

            val rebuiltRepository = RecordingCatalogRepository(context, database)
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
