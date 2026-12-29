package com.echovault.app.storage

import com.echovault.app.capture.AdtsSegmentWriter
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryManagerTest {
    @Test
    fun interruptedSessionWithoutWriteMarkerStillRecordsKilledGap() {
        val root = Files.createTempDirectory("echovault-unmarked-recovery-test").toFile()
        val sessionId = "unmarked-recovery"
        val directory = File(root, sessionId).apply { mkdirs() }
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = 1_735_000_000_000L,
            startedElapsedRealtimeNanos = 10_000_000_000L,
            timeZoneId = "UTC",
            state = PersistedSessionState.RECORDING,
        )
        val crypto = SessionCrypto.generate()
        try {
            val sessionFile = File(directory, "session.json")
            DurableFileOperations.writeAtomically(sessionFile, RecordingMetadataCodec.encode(session))

            val outcome = RecoveryManager(root, crypto)
                .recover(nowElapsedRealtimeNanos = 30_000_000_000L)
                .single()
            val recoveredSessionBytes = DurableFileOperations.readEncrypted(
                File(directory, "session.json.ev"),
                crypto,
                RecordingAssociatedData.metadata(sessionId, "session.json.ev"),
            )

            assertEquals(PersistedSessionState.RECOVERY_NEEDED, outcome.session.state)
            assertEquals(RecordingGapReason.KILLED, outcome.gaps.single().reason)
            assertEquals(session.startedElapsedRealtimeNanos, outcome.gaps.single().startElapsedRealtimeNanos)
            assertEquals(30_000_000_000L, outcome.gaps.single().endElapsedRealtimeNanos)
            assertEquals(
                PersistedSessionState.RECOVERY_NEEDED,
                RecordingMetadataCodec.decodeSession(recoveredSessionBytes).state,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun staleMarkerForFinalizedSegmentRecordsKilledGapAndRecoveryState() {
        val root = Files.createTempDirectory("echovault-finalized-recovery-test").toFile()
        val sessionId = "finalized-recovery"
        val directory = File(root, sessionId).apply { mkdirs() }
        val crypto = SessionCrypto.generate()
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = 1_735_000_000_000L,
            startedElapsedRealtimeNanos = 10_000_000_000L,
            timeZoneId = "UTC",
            state = PersistedSessionState.RECORDING,
        )
        try {
            val sessionFile = File(directory, "session.json.ev")
            DurableFileOperations.writeEncryptedAtomically(
                sessionFile,
                RecordingMetadataCodec.encode(session),
                crypto,
                RecordingAssociatedData.metadata(sessionId, sessionFile.name),
            )
            val writer = AdtsSegmentWriter(
                sessionDirectory = directory,
                session = session,
                presentationOffsetFrames = 0,
                crypto = crypto,
                targetFrames = 1_000_000,
            )
            writer.writeAccessUnit(ByteArray(128) { it.toByte() })
            writer.finish()

            val markerName = "segment-000001.write.json.ev"
            val markerFile = File(directory, markerName)
            val marker = SegmentWriteMarker(
                sessionId = sessionId,
                segmentIndex = 1,
                fileName = "segment-000001.aac.ev",
                startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
                startWallTimeMillis = session.startedWallTimeMillis,
                timeZoneId = session.timeZoneId,
                startFrame = 0,
            )
            DurableFileOperations.writeEncryptedAtomically(
                markerFile,
                RecordingMetadataCodec.encode(marker),
                crypto,
                RecordingAssociatedData.metadata(sessionId, markerName),
            )

            val recovery = RecoveryManager(root, crypto)
            val outcome = recovery.recover(nowElapsedRealtimeNanos = 30_000_000_000L).single()
            val encryptedSession = DurableFileOperations.readEncrypted(
                sessionFile,
                crypto,
                RecordingAssociatedData.metadata(sessionId, sessionFile.name),
            )

            assertTrue(outcome.recoveredSegments.isEmpty())
            assertEquals(RecordingGapReason.KILLED, outcome.gaps.single().reason)
            assertTrue(outcome.gaps.single().startElapsedRealtimeNanos > marker.startElapsedRealtimeNanos)
            assertEquals(PersistedSessionState.RECOVERY_NEEDED, outcome.session.state)
            assertEquals(
                PersistedSessionState.RECOVERY_NEEDED,
                RecordingMetadataCodec.decodeSession(encryptedSession).state,
            )
            assertTrue(markerFile.isFile)
            recovery.complete(outcome)
            assertFalse(markerFile.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun recoversAuthenticatedChunksAndTruncatesToCompleteAdtsFrames() {
        val root = Files.createTempDirectory("echovault-recovery-test").toFile()
        val sessionId = "recovery-session"
        val directory = File(root, sessionId).apply { mkdirs() }
        val crypto = SessionCrypto.generate()
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = 1_735_000_000_000L,
            startedElapsedRealtimeNanos = 10_000_000_000L,
            timeZoneId = "UTC",
            state = PersistedSessionState.RECORDING,
        )
        try {
            val sessionFile = File(directory, "session.json.ev")
            DurableFileOperations.writeEncryptedAtomically(
                sessionFile,
                RecordingMetadataCodec.encode(session),
                crypto,
                RecordingAssociatedData.metadata(sessionId, sessionFile.name),
            )
            val writer = AdtsSegmentWriter(
                sessionDirectory = directory,
                session = session,
                presentationOffsetFrames = 0,
                crypto = crypto,
                targetFrames = 1_000_000,
            )
            val originalFrameCount = 80
            repeat(originalFrameCount) { writer.writeAccessUnit(ByteArray(950) { it.toByte() }) }
            writer.close()

            val partFile = File(directory, "segment-000001.aac.ev.part")
            assertTrue(File(directory, "segment-000001.write.json.ev").isFile)
            RandomAccessFile(partFile, "rw").use { file ->
                file.setLength(file.length() - 20)
            }

            val recovery = RecoveryManager(root, crypto)
            val outcomes = recovery.recover(nowElapsedRealtimeNanos = 30_000_000_000L)
            val outcome = outcomes.single()
            val recoveredSegment = outcome.recoveredSegments.single()
            val encryptedAudio = File(directory, recoveredSegment.fileName)
            val decryptedAudio = DurableFileOperations.readEncrypted(
                encryptedAudio,
                crypto,
                RecordingAssociatedData.segment(sessionId, encryptedAudio.name),
            )

            val recoveredFrameCount = recoveredSegment.sampleCount / 1_024
            assertTrue(recoveredFrameCount in 1 until originalFrameCount.toLong())
            assertEquals(SegmentFileState.RECOVERED, recoveredSegment.state)
            assertEquals(
                recoveredFrameCount.toInt(),
                AdtsFrameTruncator.truncate(decryptedAudio).frameCount,
            )
            assertEquals(RecordingGapReason.KILLED, outcome.gaps.single().reason)
            assertTrue(outcome.gaps.single().endElapsedRealtimeNanos!! >=
                outcome.gaps.single().startElapsedRealtimeNanos)
            assertTrue(File(directory, "segment-000001.json.ev").isFile)
            assertFalse(partFile.exists())

            val rebuilt = CatalogRebuilder(root, crypto).rebuild()
            assertEquals(PersistedSessionState.RECOVERY_NEEDED, rebuilt.sessions.single().state)
            assertEquals(SegmentFileState.RECOVERED, rebuilt.segments.single().state)
            recovery.complete(outcome)
            assertFalse(File(directory, "segment-000001.write.json.ev").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
