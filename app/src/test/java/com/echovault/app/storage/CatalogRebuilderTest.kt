package com.echovault.app.storage

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CatalogRebuilderTest {
    @Test
    fun rebuildsFromSegmentSidecarsAndFlagsUnfinishedSessions() {
        val root = Files.createTempDirectory("echovault-catalog-test").toFile()
        val sessionId = "test-session"
        val directory = File(root, sessionId).apply { mkdirs() }
        try {
            val session = SessionSidecar(
                sessionId = sessionId,
                startedWallTimeMillis = 1_735_000_000_000L,
                startedElapsedRealtimeNanos = 10_000_000_000L,
                timeZoneId = "UTC",
                state = PersistedSessionState.RECORDING,
            )
            val audioFile = File(directory, "segment-000001.aac")
            val audio = byteArrayOf(1, 2, 3, 4)
            DurableFileOperations.writeAtomically(audioFile, audio)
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
                byteCount = audio.size.toLong(),
                sha256 = DurableFileOperations.sha256(audioFile),
            )
            DurableFileOperations.writeAtomically(
                File(directory, "segment-000001.json"),
                RecordingMetadataCodec.encode(segment),
            )

            val rebuilt = CatalogRebuilder(root).rebuild()

            assertEquals(PersistedSessionState.RECOVERY_NEEDED, rebuilt.sessions.single().state)
            assertEquals(segment, rebuilt.segments.single())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun refusesCatalogEntryWhenSegmentFileIsMissing() {
        val root = Files.createTempDirectory("echovault-catalog-missing-test").toFile()
        val directory = File(root, "test-session").apply { mkdirs() }
        try {
            val session = SessionSidecar(
                sessionId = directory.name,
                startedWallTimeMillis = 1,
                startedElapsedRealtimeNanos = 1,
                timeZoneId = "UTC",
                state = PersistedSessionState.STOPPED,
            )
            DurableFileOperations.writeAtomically(
                File(directory, "session.json"),
                RecordingMetadataCodec.encode(session),
            )
            val sidecar = SegmentSidecar(
                sessionId = directory.name,
                segmentIndex = 1,
                fileName = "segment-000001.aac",
                sessionStartedWallTimeMillis = 1,
                sessionStartedElapsedRealtimeNanos = 1,
                sessionTimeZoneId = "UTC",
                startWallTimeMillis = 1,
                startElapsedRealtimeNanos = 1,
                timeZoneId = "UTC",
                sampleCount = 1_024,
                sampleRateHz = 16_000,
                durationMillis = 64,
                byteCount = 12,
                sha256 = "a".repeat(64),
            )
            DurableFileOperations.writeAtomically(
                File(directory, "segment-000001.json"),
                RecordingMetadataCodec.encode(sidecar),
            )

            val error = assertThrows(IOException::class.java) {
                CatalogRebuilder(root).rebuild()
            }
            assertEquals(
                "Segment file is missing or has an unexpected size: segment-000001.aac.",
                error.message,
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
