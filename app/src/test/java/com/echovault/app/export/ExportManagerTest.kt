package com.echovault.app.export

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.DurableFileOperations
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportManagerTest {
    @Test
    fun transcriptExportsIncludeVerifiedTxtSrtJsonAndManifestMetadata() {
        val root = Files.createTempDirectory("echovault-transcript-export-test").toFile()
        val sessionId = "transcript-session"
        val segmentDirectory = File(File(root, "source"), sessionId).apply { mkdirs() }
        val sourceFile = File(segmentDirectory, "segment-000001.aac").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val transcriptText = "నేను ఇంటికి వెళ్తున్నాను"
        val romanizedTranscriptText = "nenu intiki veltunnanu"
        val segment = ExportSourceSegment(
            sessionId = sessionId,
            segmentIndex = 1,
            sourceFile = sourceFile,
            sessionStartedWallTimeMillis = 1_000,
            sessionStartedElapsedRealtimeNanos = 1_000_000_000,
            startWallTimeMillis = 1_000,
            startElapsedRealtimeNanos = 1_000_000_000,
            timeZoneId = "UTC",
            sampleCount = 16_000,
            sampleRateHz = 16_000,
            durationMillis = 1_000,
            expectedSourceSha256 = DurableFileOperations.sha256(sourceFile),
        )
        val transcript = ExportSourceTranscript(
            sessionId = sessionId,
            segmentIndex = 1,
            languageTags = listOf("te"),
            modelId = "indicconformer-te",
            modelRevision = "a".repeat(64),
            revisionCount = 2,
            qualityFlags = listOf("revision_history_present"),
            text = transcriptText,
            spans = listOf(
                ExportTranscriptSpan(
                    startTimeMillis = 100,
                    endTimeMillis = 850,
                    text = transcriptText,
                    languageTag = "te",
                    confidence = null,
                ),
            ),
        )
        val exportRoot = File(root, "export")
        try {
            val result = ExportManager(
                FileExportTarget(exportRoot),
                SessionCrypto.generate(),
                byteArrayOf(),
                2_000,
            ).export(
                sourceSegments = listOf(segment),
                sourceGaps = emptyList(),
                encryptedBundle = false,
                sourceTranscripts = listOf(transcript),
            )

            val transcriptRoot = File(exportRoot, "transcripts/$sessionId")
            assertEquals(
                "$transcriptText\n\nRomanized:\n$romanizedTranscriptText",
                File(transcriptRoot, "segment-000001.txt").readText(),
            )
            assertEquals(
                "1\n00:00:00,100 --> 00:00:00,850\n" +
                    "$transcriptText\n$romanizedTranscriptText\n",
                File(transcriptRoot, "segment-000001.srt").readText(),
            )
            val manifest = Json.decodeFromString(
                ExportManifest.serializer(),
                File(exportRoot, "manifest.json").readText(),
            )
            val transcriptRecord = manifest.transcripts.single()
            assertEquals(listOf("te"), transcriptRecord.languageTags)
            assertEquals(listOf("revision_history_present"), transcriptRecord.qualityFlags)
            assertEquals(2, transcriptRecord.revisionCount)
            assertEquals(1, result.transcriptCount)
            val document = Json.decodeFromString(
                ExportTranscriptDocument.serializer(),
                File(transcriptRoot, "segment-000001.json").readText(),
            )
            assertEquals(transcript.text, document.text)
            assertEquals(2, document.schemaVersion)
            assertEquals(romanizedTranscriptText, document.romanizedText)
            assertEquals(
                transcript.spans.map { it.copy(romanizedText = romanizedTranscriptText) },
                document.spans,
            )
            manifest.files.forEach { record ->
                val file = File(exportRoot, record.path)
                assertEquals(record.byteCount, file.length())
                assertEquals(record.sha256, file.readBytes().sha256())
            }

            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ExportManager(
                    FileExportTarget(File(root, "encrypted")),
                    SessionCrypto.generate(),
                    byteArrayOf(1),
                    2_000,
                ).export(
                    sourceSegments = listOf(segment),
                    sourceGaps = emptyList(),
                    encryptedBundle = true,
                    sourceTranscripts = listOf(transcript),
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun decryptedAndEncryptedExportsAreReadBackVerifiedAndManifested() {
        val root = Files.createTempDirectory("echovault-export-test").toFile()
        val sessionId = "export-session"
        val sessionDirectory = File(File(root, "sessions"), sessionId).apply { mkdirs() }
        val sourceFile = File(sessionDirectory, "segment-000001.aac.ev")
        val crypto = SessionCrypto.generate()
        val plaintext = ByteArray(512) { (it % 251).toByte() }
        val aad = RecordingAssociatedData.segment(sessionId, sourceFile.name)
        try {
            DurableFileOperations.writeEncryptedAtomically(sourceFile, plaintext, crypto, aad)
            val segment = ExportSourceSegment(
                sessionId = sessionId,
                segmentIndex = 1,
                sourceFile = sourceFile,
                sessionStartedWallTimeMillis = 1_735_000_000_000L,
                sessionStartedElapsedRealtimeNanos = 10_000_000_000L,
                startWallTimeMillis = 1_735_000_000_000L,
                startElapsedRealtimeNanos = 10_000_000_000L,
                timeZoneId = "UTC",
                sampleCount = 16_000,
                sampleRateHz = 16_000,
                durationMillis = 1_000,
                expectedSourceSha256 = DurableFileOperations.sha256(sourceFile),
            )
            val gap = ExportSourceGap(
                sessionId = sessionId,
                startElapsedRealtimeNanos = 11_000_000_000L,
                startWallTimeMillis = 1_735_000_001_000L,
                endElapsedRealtimeNanos = 12_000_000_000L,
                endWallTimeMillis = 1_735_000_002_000L,
                reason = "SILENCED",
                detectedBy = "test",
                recovered = false,
            )
            val keyEnvelope = """{"schemaVersion":1,"wrapped":"not-a-secret-test-key"}"""
                .toByteArray(Charsets.UTF_8)

            val decryptedRoot = File(root, "decrypted")
            val m4aBytes = "synthetic M4A payload".toByteArray()
            val m4aMuxer = object : AacM4aMuxer {
                override fun mux(adtsAudio: ByteArray, destination: ExportMuxerOutput) {
                    assertArrayEquals(plaintext, adtsAudio)
                    FileOutputStream(destination.fileDescriptor).apply {
                        write(m4aBytes)
                        flush()
                    }
                }
            }
            val decryptedResult = ExportManager(
                FileExportTarget(decryptedRoot),
                crypto,
                keyEnvelope,
                1_735_000_003_000L,
                m4aMuxer,
            ).export(listOf(segment), listOf(gap), encryptedBundle = false, includeM4aCopy = true)
            val decryptedAudio = File(decryptedRoot, "sessions/$sessionId/segment-000001.aac")
            val m4aCopy = File(decryptedRoot, "sessions/$sessionId/segment-000001.m4a")
            assertArrayEquals(plaintext, decryptedAudio.readBytes())
            assertArrayEquals(m4aBytes, m4aCopy.readBytes())
            assertTrue(File(decryptedRoot, "manifest.sha256").isFile)
            assertEquals(1, decryptedResult.segmentCount)
            assertEquals(1, decryptedResult.m4aCopyCount)
            assertManifestValid(
                decryptedRoot,
                expectedFileCount = 2,
                expectedGapCount = 1,
                expectedM4aCopies = true,
            )

            val encryptedRoot = File(root, "encrypted")
            val encryptedResult = ExportManager(
                FileExportTarget(encryptedRoot),
                crypto,
                keyEnvelope,
                1_735_000_003_000L,
            ).export(listOf(segment), listOf(gap), encryptedBundle = true)
            assertArrayEquals(
                sourceFile.readBytes(),
                File(encryptedRoot, "sessions/$sessionId/segment-000001.aac.ev").readBytes(),
            )
            assertArrayEquals(
                keyEnvelope,
                File(encryptedRoot, "keys/recording-keyset.json").readBytes(),
            )
            assertTrue(encryptedResult.encryptedBundle)
            assertManifestValid(encryptedRoot, expectedFileCount = 2, expectedGapCount = 1)
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                ExportManager(
                    FileExportTarget(File(root, "invalid-encrypted-m4a")),
                    crypto,
                    keyEnvelope,
                    1_735_000_003_000L,
                    m4aMuxer,
                ).export(
                    listOf(segment),
                    emptyList(),
                    encryptedBundle = true,
                    includeM4aCopy = true,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsSegmentWhenSourceChecksumDoesNotMatch() {
        val root = Files.createTempDirectory("echovault-export-tamper-test").toFile()
        val sessionId = "tampered-export"
        val sessionDirectory = File(File(root, "sessions"), sessionId).apply { mkdirs() }
        val sourceFile = File(sessionDirectory, "segment-000001.aac")
        try {
            sourceFile.writeBytes(byteArrayOf(1, 2, 3))
            val segment = ExportSourceSegment(
                sessionId = sessionId,
                segmentIndex = 1,
                sourceFile = sourceFile,
                sessionStartedWallTimeMillis = 1,
                sessionStartedElapsedRealtimeNanos = 1,
                startWallTimeMillis = 1,
                startElapsedRealtimeNanos = 1,
                timeZoneId = "UTC",
                sampleCount = 1_024,
                sampleRateHz = 16_000,
                durationMillis = 64,
                expectedSourceSha256 = "0".repeat(64),
            )

            org.junit.Assert.assertThrows(IOException::class.java) {
                ExportManager(
                    FileExportTarget(File(root, "export")),
                    SessionCrypto.generate(),
                    byteArrayOf(1),
                    1,
                ).export(listOf(segment), emptyList(), encryptedBundle = false)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun assertManifestValid(
        root: File,
        expectedFileCount: Int,
        expectedGapCount: Int,
        expectedM4aCopies: Boolean = false,
    ) {
        val manifestFile = File(root, "manifest.json")
        val expectedManifestHash = manifestFile.readBytes().sha256()
        assertEquals(
            "$expectedManifestHash  manifest.json\n",
            File(root, "manifest.sha256").readText(),
        )
        val manifest = Json.decodeFromString(
            ExportManifest.serializer(),
            manifestFile.readText(),
        )
        assertEquals(expectedFileCount, manifest.files.size)
        assertEquals(expectedGapCount, manifest.gaps.size)
        assertEquals(expectedM4aCopies, manifest.m4aCopiesIncluded)
        if (manifest.m4aCopiesIncluded) {
            assertEquals(
                "sessions/export-session/segment-000001.m4a",
                manifest.segments.single().m4aPath,
            )
        }
        manifest.files.forEach { record ->
            val file = File(root, record.path)
            assertEquals(record.byteCount, file.length())
            assertEquals(record.sha256, file.readBytes().sha256())
        }
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
