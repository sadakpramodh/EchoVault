package com.echovault.app.export

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.DurableFileOperations
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class ExportManager(
    private val target: ExportTarget,
    private val crypto: SessionCrypto,
    private val keyEnvelope: ByteArray,
    private val nowWallTimeMillis: Long,
    private val m4aMuxer: AacM4aMuxer = AndroidAacM4aMuxer(),
) {
    fun export(
        sourceSegments: List<ExportSourceSegment>,
        sourceGaps: List<ExportSourceGap>,
        encryptedBundle: Boolean,
        includeM4aCopy: Boolean = false,
    ): ExportResult {
        require(sourceSegments.isNotEmpty()) { "Select at least one audio segment to export." }
        require(nowWallTimeMillis >= 0)
        require(!encryptedBundle || !includeM4aCopy) {
            "M4A copies are decrypted audio; disable them for an encrypted bundle."
        }
        val sortedSegments = sourceSegments.sortedWith(
            compareBy(ExportSourceSegment::sessionId, ExportSourceSegment::segmentIndex),
        )
        if (sortedSegments.map { it.sessionId to it.segmentIndex }.toSet().size != sortedSegments.size) {
            throw IOException("Export contains duplicate audio segments.")
        }
        val exportedFiles = mutableListOf<ExportFileRecord>()
        val exportedSegments = sortedSegments.map { segment ->
            validateSource(segment)
            val baseName = "segment-%06d.aac".format(segment.segmentIndex)
            val outputName = if (encryptedBundle) "$baseName.ev" else baseName
            val relativePath = "sessions/${segment.sessionId}/$outputName"
            val fileRecord = writeVerified(
                relativePath,
                if (encryptedBundle) OCTET_STREAM_MIME_TYPE else AAC_MIME_TYPE,
            ) { output ->
                exportAudio(segment, outputName, encryptedBundle, output)
            }
            exportedFiles += fileRecord
            val m4aPath = if (includeM4aCopy) {
                "sessions/${segment.sessionId}/segment-%06d.m4a".format(segment.segmentIndex)
                    .also { path ->
                        exportedFiles += writeM4aVerified(path, segment)
                    }
            } else {
                null
            }
            ExportSegmentRecord(
                sessionId = segment.sessionId,
                segmentIndex = segment.segmentIndex,
                path = relativePath,
                sessionStartedWallTimeMillis = segment.sessionStartedWallTimeMillis,
                sessionStartedElapsedRealtimeNanos = segment.sessionStartedElapsedRealtimeNanos,
                startWallTimeMillis = segment.startWallTimeMillis,
                startElapsedRealtimeNanos = segment.startElapsedRealtimeNanos,
                timeZoneId = segment.timeZoneId,
                sampleCount = segment.sampleCount,
                sampleRateHz = segment.sampleRateHz,
                durationMillis = segment.durationMillis,
                encrypted = encryptedBundle,
                m4aPath = m4aPath,
            )
        }
        if (encryptedBundle) {
            if (keyEnvelope.isEmpty()) throw IOException("Recovery key envelope is unavailable for encrypted export.")
            exportedFiles += writeVerified(KEY_ENVELOPE_PATH, JSON_MIME_TYPE) { output ->
                output.write(keyEnvelope)
            }
        }

        val includedSessionIds = exportedSegments.map(ExportSegmentRecord::sessionId).toSet()
        val manifest = ExportManifest(
            createdWallTimeMillis = nowWallTimeMillis,
            encryptedBundle = encryptedBundle,
            m4aCopiesIncluded = includeM4aCopy,
            files = exportedFiles,
            segments = exportedSegments,
            gaps = sourceGaps
                .filter { it.sessionId in includedSessionIds }
                .distinctBy { it.sessionId to it.startElapsedRealtimeNanos }
                .sortedWith(compareBy(ExportSourceGap::sessionId, ExportSourceGap::startElapsedRealtimeNanos))
                .map { gap ->
                    ExportGapRecord(
                        sessionId = gap.sessionId,
                        startElapsedRealtimeNanos = gap.startElapsedRealtimeNanos,
                        startWallTimeMillis = gap.startWallTimeMillis,
                        endElapsedRealtimeNanos = gap.endElapsedRealtimeNanos,
                        endWallTimeMillis = gap.endWallTimeMillis,
                        reason = gap.reason,
                        detectedBy = gap.detectedBy,
                        recovered = gap.recovered,
                    )
                },
        )
        val manifestBytes = JSON.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        val manifestRecord = writeVerified(MANIFEST_PATH, JSON_MIME_TYPE) { output ->
            output.write(manifestBytes)
        }
        val manifestHash = manifestRecord.sha256
        val checksumContents = "$manifestHash  $MANIFEST_PATH\n".toByteArray(Charsets.UTF_8)
        writeVerified(MANIFEST_CHECKSUM_PATH, TEXT_MIME_TYPE) { output ->
            output.write(checksumContents)
        }
        return ExportResult(
            folderName = target.folderName,
            segmentCount = exportedSegments.size,
            encryptedBundle = encryptedBundle,
            m4aCopyCount = if (includeM4aCopy) exportedSegments.size else 0,
            manifestSha256 = manifestHash,
        )
    }

    private fun validateSource(segment: ExportSourceSegment) {
        if (!SAFE_SESSION_ID.matches(segment.sessionId) ||
            segment.segmentIndex <= 0 ||
            segment.startWallTimeMillis < 0 ||
            segment.startElapsedRealtimeNanos < 0 ||
            segment.sessionStartedWallTimeMillis < 0 ||
            segment.sessionStartedElapsedRealtimeNanos < 0 ||
            segment.timeZoneId.isBlank() ||
            segment.sampleCount <= 0 ||
            segment.sampleRateHz <= 0 ||
            segment.durationMillis <= 0 ||
            !SHA256_PATTERN.matches(segment.expectedSourceSha256) ||
            !segment.sourceFile.isFile
        ) {
            throw IOException("Export source metadata is invalid.")
        }
        val expectedNames = setOf(
            "segment-%06d.aac".format(segment.segmentIndex),
            "segment-%06d.aac.ev".format(segment.segmentIndex),
        )
        if (segment.sourceFile.name !in expectedNames ||
            DurableFileOperations.sha256(segment.sourceFile) != segment.expectedSourceSha256
        ) {
            throw IOException("Recording segment failed its source checksum check.")
        }
    }

    private fun exportAudio(
        segment: ExportSourceSegment,
        outputName: String,
        encryptedBundle: Boolean,
        output: OutputStream,
    ) {
        val sourceIsEncrypted = segment.sourceFile.name.endsWith(ENCRYPTED_AUDIO_SUFFIX)
        if (encryptedBundle) {
            if (sourceIsEncrypted) {
                verifyEncryptedSource(segment)
                FileInputStream(segment.sourceFile).use { it.copyTo(output) }
            } else {
                val nonClosingOutput = object : FilterOutputStream(output) {
                    override fun close() {
                        flush()
                    }
                }
                crypto.newEncryptingStream(
                    nonClosingOutput,
                    RecordingAssociatedData.segment(segment.sessionId, outputName),
                ).use { encrypted ->
                    FileInputStream(segment.sourceFile).use { it.copyTo(encrypted) }
                }
            }
        } else if (sourceIsEncrypted) {
            FileInputStream(segment.sourceFile).use { source ->
                crypto.newDecryptingStream(
                    source,
                    RecordingAssociatedData.segment(segment.sessionId, segment.sourceFile.name),
                ).use { it.copyTo(output) }
            }
        } else {
            FileInputStream(segment.sourceFile).use { it.copyTo(output) }
        }
    }

    private fun verifyEncryptedSource(segment: ExportSourceSegment) {
        FileInputStream(segment.sourceFile).use { source ->
            crypto.newDecryptingStream(
                source,
                RecordingAssociatedData.segment(segment.sessionId, segment.sourceFile.name),
            ).use { decrypted ->
                val discard = object : OutputStream() {
                    override fun write(value: Int) = Unit
                    override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
                }
                decrypted.copyTo(discard)
            }
        }
    }

    private fun writeM4aVerified(
        relativePath: String,
        segment: ExportSourceSegment,
    ): ExportFileRecord {
        val sourceIsEncrypted = segment.sourceFile.name.endsWith(ENCRYPTED_AUDIO_SUFFIX)
        val source = FileInputStream(segment.sourceFile).let { input ->
            if (sourceIsEncrypted) {
                crypto.newDecryptingStream(
                    input,
                    RecordingAssociatedData.segment(segment.sessionId, segment.sourceFile.name),
                )
            } else {
                input
            }
        }
        val adtsAudio = source.use(::readBoundedAudio)
        target.openMuxerOutput(relativePath, M4A_MIME_TYPE).use { destination ->
            m4aMuxer.mux(adtsAudio, destination)
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var byteCount = 0L
        target.openInput(relativePath).use { input ->
            val digestInput = DigestInputStream(input, digest)
            val buffer = ByteArray(32 * 1_024)
            while (true) {
                val count = digestInput.read(buffer)
                if (count < 0) break
                byteCount += count
            }
        }
        if (byteCount == 0L) throw IOException("M4A export produced an empty file.")
        return ExportFileRecord(relativePath, byteCount, digest.digest().toHexString())
    }

    private fun readBoundedAudio(input: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1_024)
        var totalBytes = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (totalBytes > MAX_M4A_SOURCE_BYTES - count) {
                throw IOException("AAC segment exceeds the bounded M4A export size.")
            }
            output.write(buffer, 0, count)
            totalBytes += count
        }
        return output.toByteArray()
    }

    private fun writeVerified(
        relativePath: String,
        mimeType: String,
        write: (OutputStream) -> Unit,
    ): ExportFileRecord {
        val digest = MessageDigest.getInstance("SHA-256")
        val outputCounter = CountingDigestOutputStream(target.openOutput(relativePath, mimeType), digest)
        outputCounter.use(write)
        val expectedHash = digest.digest().toHexString()
        val inputDigest = MessageDigest.getInstance("SHA-256")
        var readBackBytes = 0L
        target.openInput(relativePath).use { input ->
            val digestInput = DigestInputStream(input, inputDigest)
            val buffer = ByteArray(32 * 1_024)
            while (true) {
                val count = digestInput.read(buffer)
                if (count < 0) break
                readBackBytes += count
            }
        }
        val readBackHash = inputDigest.digest().toHexString()
        if (readBackBytes != outputCounter.byteCount || readBackHash != expectedHash) {
            throw IOException("Export verification failed for $relativePath.")
        }
        return ExportFileRecord(relativePath, outputCounter.byteCount, expectedHash)
    }

    private class CountingDigestOutputStream(
        output: OutputStream,
        private val digest: MessageDigest,
    ) : FilterOutputStream(DigestOutputStream(output, digest)) {
        var byteCount = 0L
            private set

        override fun write(value: Int) {
            out.write(value)
            byteCount++
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
            byteCount += length
        }
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private companion object {
        const val MANIFEST_PATH = "manifest.json"
        const val MANIFEST_CHECKSUM_PATH = "manifest.sha256"
        const val KEY_ENVELOPE_PATH = "keys/recording-keyset.json"
        const val AAC_MIME_TYPE = "audio/aac"
        const val M4A_MIME_TYPE = "audio/mp4"
        const val JSON_MIME_TYPE = "application/json"
        const val TEXT_MIME_TYPE = "text/plain"
        const val OCTET_STREAM_MIME_TYPE = "application/octet-stream"
        const val ENCRYPTED_AUDIO_SUFFIX = ".aac.ev"
        const val MAX_M4A_SOURCE_BYTES = 64 * 1024 * 1024
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
        val JSON = Json { encodeDefaults = true; prettyPrint = true }
    }
}
