package com.echovault.app.capture

import com.echovault.app.storage.CatalogRebuilder
import com.echovault.app.storage.DurableFileOperations
import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.RecordingMetadataCodec
import com.echovault.app.storage.SessionSidecar
import com.echovault.app.storage.WaveformEnvelope
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdtsSegmentWriterTest {
    @Test
    fun encryptedSegmentDecryptsToTheOriginalAdtsFrames() {
        val root = Files.createTempDirectory("echovault-encrypted-adts-test").toFile()
        val sessionId = "encrypted-session"
        val directory = File(root, sessionId).apply { mkdirs() }
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = 1_735_000_000_000L,
            startedElapsedRealtimeNanos = 10_000_000_000L,
            timeZoneId = "UTC",
            state = PersistedSessionState.RECORDING,
        )
        try {
            val crypto = SessionCrypto.generate()
            val payloads = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
            val writer = AdtsSegmentWriter(
                sessionDirectory = directory,
                session = session,
                presentationOffsetFrames = 0,
                crypto = crypto,
                targetFrames = 2_048,
                framesPerAccessUnit = 1_024,
            )
            writer.recordAmplitudeSample(frame = 0, peak = 40)
            writer.recordAmplitudeSample(frame = 1_024, peak = 220)
            payloads.forEach(writer::writeAccessUnit)
            writer.finish()

            val encryptedFile = File(directory, "segment-000001.aac.ev")
            val decrypted = crypto.decrypt(
                encryptedFile.readBytes(),
                RecordingAssociatedData.segment(sessionId, encryptedFile.name),
            )
            val expected = payloads.flatMap { payload ->
                (AdtsHeader.forAacLcFrame(payload.size) + payload).toList()
            }.toByteArray()

            assertArrayEquals(expected, decrypted)
            assertTrue(encryptedFile.readBytes().contentEquals(decrypted).not())
            val encryptedSidecar = File(directory, "segment-000001.json.ev")
            val sidecarBytes = crypto.decrypt(
                encryptedSidecar.readBytes(),
                RecordingAssociatedData.metadata(sessionId, encryptedSidecar.name),
            )
            val sidecar = RecordingMetadataCodec.decodeSegment(sidecarBytes)
            assertEquals(
                listOf(220),
                WaveformEnvelope.decode(requireNotNull(sidecar.waveformPeakDataBase64))
                    .map { it.toInt() and 0xff },
            )
            val rebuilt = CatalogRebuilder(root, crypto).rebuild()
            assertEquals("segment-000001.aac.ev", rebuilt.segments.single().fileName)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fsyncsFinalizesAndIndexesCompleteAdtsSegments() {
        val root = Files.createTempDirectory("echovault-adts-test").toFile()
        val sessionId = "test-session"
        val directory = File(root, sessionId).apply { mkdirs() }
        val startWallTimeMillis = 1_735_000_000_000L
        val startElapsedRealtimeNanos = 10_000_000_000L
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = startWallTimeMillis,
            startedElapsedRealtimeNanos = startElapsedRealtimeNanos,
            timeZoneId = "UTC",
            state = PersistedSessionState.RECORDING,
        )
        try {
            val writer = AdtsSegmentWriter(
                sessionDirectory = directory,
                session = session,
                presentationOffsetFrames = 0,
                targetFrames = 2_048,
                framesPerAccessUnit = 1_024,
            )
            repeat(5) { frame ->
                writer.writeAccessUnit(byteArrayOf(frame.toByte(), 0, 0))
            }

            val accounting = writer.finish()
            val segments = directory.listFiles()
                ?.filter { it.name.endsWith(".aac") }
                ?.sortedBy { it.name }
                .orEmpty()
            val sidecars = directory.listFiles()
                ?.filter { it.name.matches(Regex("segment-[0-9]{6}\\.json")) }
                ?.sortedBy { it.name }
                .orEmpty()

            assertEquals(5_120L, accounting.totalEncodedFrames)
            assertEquals(3, accounting.completedSegments)
            assertEquals(4, accounting.nextSegmentIndex)
            assertEquals(listOf(20L, 20L, 10L), segments.map { it.length() })
            assertEquals(3, sidecars.size)
            assertArrayEquals(
                AdtsHeader.forAacLcFrame(payloadBytes = 3),
                segments.first().readBytes().copyOfRange(0, 7),
            )
            assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".part") })

            val firstManifest = RecordingMetadataCodec.readSegment(sidecars.first())
            val secondManifest = RecordingMetadataCodec.readSegment(sidecars[1])
            val thirdManifest = RecordingMetadataCodec.readSegment(sidecars[2])
            assertEquals(2_048L, firstManifest.sampleCount)
            assertEquals(1_024L, thirdManifest.sampleCount)
            assertEquals(128L, firstManifest.durationMillis)
            assertEquals(startWallTimeMillis, firstManifest.startWallTimeMillis)
            assertEquals(startWallTimeMillis + 128L, secondManifest.startWallTimeMillis)
            assertEquals(startElapsedRealtimeNanos + 128_000_000L, secondManifest.startElapsedRealtimeNanos)
            assertEquals(segments.first().length(), firstManifest.byteCount)
            assertEquals(DurableFileOperations.sha256(segments.first()), firstManifest.sha256)

            val stoppedSession = session.copy(state = PersistedSessionState.STOPPED)
            DurableFileOperations.writeAtomically(
                File(directory, "session.json"),
                RecordingMetadataCodec.encode(stoppedSession),
            )
            val rebuilt = CatalogRebuilder(root).rebuild()
            assertEquals(listOf(stoppedSession), rebuilt.sessions)
            assertEquals(listOf(1, 2, 3), rebuilt.segments.map { it.segmentIndex })
            assertEquals(listOf(2_048L, 2_048L, 1_024L), rebuilt.segments.map { it.sampleCount })
        } finally {
            root.deleteRecursively()
        }
    }
}
