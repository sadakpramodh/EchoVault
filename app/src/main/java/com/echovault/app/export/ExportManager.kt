package com.echovault.app.export

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.DurableFileOperations
import com.echovault.app.transcription.TeluguRomanizer
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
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
        sourceTranscripts: List<ExportSourceTranscript> = emptyList(),
    ): ExportResult {
        require(sourceSegments.isNotEmpty()) { "Select at least one audio segment to export." }
        require(nowWallTimeMillis >= 0)
        require(!encryptedBundle || !includeM4aCopy) {
            "M4A copies are decrypted audio; disable them for an encrypted bundle."
        }
        require(!encryptedBundle || sourceTranscripts.isEmpty()) {
            "Transcript exports are plaintext; disable them for an encrypted bundle."
        }
        val sortedSegments = sourceSegments.sortedWith(
            compareBy(ExportSourceSegment::sessionId, ExportSourceSegment::segmentIndex),
        )
        if (sortedSegments.map { it.sessionId to it.segmentIndex }.toSet().size != sortedSegments.size) {
            throw IOException("Export contains duplicate audio segments.")
        }
        val segmentKeys = sortedSegments.map { it.sessionId to it.segmentIndex }.toSet()
        if (sourceTranscripts.map { it.sessionId to it.segmentIndex }.toSet().size != sourceTranscripts.size) {
            throw IOException("Export contains duplicate transcript records.")
        }
        sourceTranscripts.forEach { transcript ->
            validateTranscript(transcript)
            if ((transcript.sessionId to transcript.segmentIndex) !in segmentKeys) {
                throw IOException("Transcript export refers to an audio segment not included in this export.")
            }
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

        val exportedTranscripts = sourceTranscripts
            .sortedWith(compareBy(ExportSourceTranscript::sessionId, ExportSourceTranscript::segmentIndex))
            .map { transcript ->
                val basePath = "transcripts/${transcript.sessionId}/segment-%06d".format(
                    transcript.segmentIndex,
                )
                val txtPath = "$basePath.txt"
                val srtPath = "$basePath.srt"
                val jsonPath = "$basePath.json"
                val romanizedText = TeluguRomanizer.transliterate(transcript.text)
                val romanizedSpans = transcript.spans.map { span ->
                    span.copy(romanizedText = TeluguRomanizer.transliterate(span.text))
                }
                exportedFiles += writeVerified(txtPath, TEXT_MIME_TYPE) { output ->
                    output.write(
                        renderTranscriptText(transcript.text, romanizedText).toByteArray(Charsets.UTF_8),
                    )
                }
                exportedFiles += writeVerified(srtPath, TEXT_MIME_TYPE) { output ->
                    output.write(renderSrt(romanizedSpans).toByteArray(Charsets.UTF_8))
                }
                val document = ExportTranscriptDocument(
                    sessionId = transcript.sessionId,
                    segmentIndex = transcript.segmentIndex,
                    languageTags = transcript.languageTags,
                    modelId = transcript.modelId,
                    modelRevision = transcript.modelRevision,
                    revisionCount = transcript.revisionCount,
                    qualityFlags = transcript.qualityFlags,
                    text = transcript.text,
                    romanizedText = romanizedText,
                    spans = romanizedSpans,
                )
                exportedFiles += writeVerified(jsonPath, JSON_MIME_TYPE) { output ->
                    output.write(JSON.encodeToString(document).toByteArray(Charsets.UTF_8))
                }
                ExportTranscriptRecord(
                    sessionId = transcript.sessionId,
                    segmentIndex = transcript.segmentIndex,
                    languageTags = transcript.languageTags,
                    modelId = transcript.modelId,
                    modelRevision = transcript.modelRevision,
                    revisionCount = transcript.revisionCount,
                    qualityFlags = transcript.qualityFlags,
                    txtPath = txtPath,
                    srtPath = srtPath,
                    jsonPath = jsonPath,
                )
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
            transcripts = exportedTranscripts,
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
            transcriptCount = exportedTranscripts.size,
        )
    }

    private fun validateTranscript(transcript: ExportSourceTranscript) {
        if (!SAFE_SESSION_ID.matches(transcript.sessionId) ||
            transcript.segmentIndex <= 0 ||
            transcript.languageTags.isEmpty() ||
            transcript.languageTags.any { !LANGUAGE_TAG_PATTERN.matches(it) } ||
            !MODEL_ID_PATTERN.matches(transcript.modelId) ||
            !SHA256_PATTERN.matches(transcript.modelRevision) ||
            transcript.revisionCount < 0 ||
            transcript.qualityFlags.any { !QUALITY_FLAG_PATTERN.matches(it) } ||
            transcript.spans.any {
                it.startTimeMillis < 0 ||
                    it.endTimeMillis <= it.startTimeMillis ||
                    it.text.isBlank() ||
                    (it.languageTag != null && !LANGUAGE_TAG_PATTERN.matches(it.languageTag)) ||
                    (it.confidence != null && (!it.confidence.isFinite() || it.confidence !in 0f..1f))
            }
        ) {
            throw IOException("Transcript export metadata is invalid.")
        }
    }

    private fun renderSrt(spans: List<ExportTranscriptSpan>): String =
        spans.sortedWith(compareBy(ExportTranscriptSpan::startTimeMillis, ExportTranscriptSpan::endTimeMillis))
            .mapIndexed { index, span ->
                val safeText = span.text.replace("\r\n", "\n").replace('\r', '\n').replace('\n', ' ')
                val safeRomanizedText = span.romanizedText
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .replace('\n', ' ')
                val cueText = if (safeRomanizedText == safeText) {
                    safeText
                } else {
                    "$safeText\n$safeRomanizedText"
                }
                "${index + 1}\n${formatSrtTimestamp(span.startTimeMillis)} --> " +
                    "${formatSrtTimestamp(span.endTimeMillis)}\n$cueText"
            }
            .joinToString("\n\n", postfix = if (spans.isEmpty()) "" else "\n")

    private fun renderTranscriptText(text: String, romanizedText: String): String =
        if (romanizedText == text) text else "$text\n\nRomanized:\n$romanizedText"

    private fun formatSrtTimestamp(milliseconds: Long): String {
        val hours = milliseconds / MILLIS_PER_HOUR
        val minutes = milliseconds / MILLIS_PER_MINUTE % 60
        val seconds = milliseconds / MILLIS_PER_SECOND % 60
        val millis = milliseconds % MILLIS_PER_SECOND
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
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
        const val MILLIS_PER_SECOND = 1_000L
        const val MILLIS_PER_MINUTE = 60_000L
        const val MILLIS_PER_HOUR = 3_600_000L
        val SAFE_SESSION_ID = Regex("[A-Za-z0-9_-]+")
        val MODEL_ID_PATTERN = Regex("[a-z0-9][a-z0-9-]{1,63}")
        val LANGUAGE_TAG_PATTERN = Regex("[A-Za-z0-9-]{1,35}")
        val QUALITY_FLAG_PATTERN = Regex("[a-z][a-z0-9_-]{0,63}")
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
        val JSON = Json { encodeDefaults = true; prettyPrint = true }
    }
}
