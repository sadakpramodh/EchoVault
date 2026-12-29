package com.echovault.app.transcription

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.AudioSegmentEntity
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.floor
import kotlinx.coroutines.CancellationException

internal class AacPcmDecoder(
    private val sessionsDirectory: File,
    private val crypto: SessionCrypto,
) {
    fun decode(
        segment: AudioSegmentEntity,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        checkCancellation(isCancelled)
        val file = safeAudioFile(segment)
        if (!file.isFile || file.length() > MAX_COMPRESSED_BYTES) {
            throw IOException("Recording audio is unavailable or exceeds the decode limit.")
        }
        val storedBytes = file.readBytes()
        if (storedBytes.size > MAX_COMPRESSED_BYTES ||
            storedBytes.size.toLong() != segment.byteCount ||
            !sha256(storedBytes).equals(segment.sha256, ignoreCase = true)
        ) {
            storedBytes.fill(0)
            throw IOException("Recording audio failed integrity verification.")
        }
        val audioBytes = try {
            if (file.name.endsWith(ENCRYPTED_AUDIO_SUFFIX)) {
                crypto.decrypt(
                    storedBytes,
                    RecordingAssociatedData.segment(segment.sessionId, file.name),
                )
            } else {
                storedBytes
            }
        } catch (exception: Exception) {
            storedBytes.fill(0)
            throw IOException("Recording audio could not be decrypted.", exception)
        }
        try {
            return decodeAdts(audioBytes, segment.durationMillis, isCancelled)
        } finally {
            audioBytes.fill(0)
            if (audioBytes !== storedBytes) storedBytes.fill(0)
        }
    }

    private fun decodeAdts(
        bytes: ByteArray,
        expectedDurationMillis: Long,
        isCancelled: () -> Boolean,
    ): FloatArray {
        if (bytes.isEmpty()) throw IOException("Recording audio is empty.")
        val source = ByteArrayMediaDataSource(bytes)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var decodedSamples: ShortArrayBuilder? = null
        try {
            extractor.setDataSource(source)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No AAC audio track was found.")
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("AAC audio format is unavailable.")
            if (mime != AAC_MIME) throw IOException("Unsupported audio encoding.")
            val sourceSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val sourceChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (sourceSampleRate <= 0 || sourceChannels !in 1..MAX_CHANNELS) {
                throw IOException("AAC audio format has invalid sample details.")
            }
            val maximumSampleCount = sampleLimit(
                expectedDurationMillis = expectedDurationMillis,
                sampleRateHz = sourceSampleRate,
                channelCount = sourceChannels,
            )
            val sampleBuilder = ShortArrayBuilder(
                initialCapacity = minOf(INITIAL_PCM_CAPACITY, maximumSampleCount),
                maximumSize = maximumSampleCount,
            )
            decodedSamples = sampleBuilder
            var outputSampleRate = sourceSampleRate
            var outputChannels = sourceChannels
            var outputEncoding = AudioFormat.ENCODING_PCM_16BIT
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var inputEnded = false
            var outputEnded = false
            var idleLoops = 0
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputEnded) {
                checkCancellation(isCancelled)
                var progressed = false
                if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_MICROS)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: throw IOException("AAC decoder input buffer is unavailable.")
                        inputBuffer.clear()
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                sampleSize,
                                extractor.sampleTime.coerceAtLeast(0),
                                0,
                            )
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_MICROS)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outputFormat = codec.outputFormat
                        outputSampleRate = outputFormat.getIntegerOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE,
                            sourceSampleRate,
                        )
                        outputChannels = outputFormat.getIntegerOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT,
                            sourceChannels,
                        )
                        outputEncoding = outputFormat.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        progressed = true
                    }
                    else -> if (outputIndex >= 0) {
                        if (bufferInfo.size > 0 &&
                            bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            val outputBuffer = codec.getOutputBuffer(outputIndex)
                                ?: throw IOException("AAC decoder output buffer is unavailable.")
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            appendDecodedSamples(
                                buffer = outputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN),
                                encoding = outputEncoding,
                                destination = sampleBuilder,
                            )
                        }
                        outputEnded = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                        progressed = true
                    }
                }
                idleLoops = if (progressed) 0 else idleLoops + 1
                if (idleLoops > MAX_IDLE_CODEC_LOOPS) {
                    throw IOException("AAC decoder stopped producing audio.")
                }
            }
            if (outputSampleRate <= 0 || outputChannels !in 1..MAX_CHANNELS) {
                throw IOException("AAC decoder returned invalid PCM format.")
            }
            val samples = sampleBuilder.toShortArray()
            return try {
                convertInterleavedPcm16ToMono16k(
                    samples = samples,
                    channelCount = outputChannels,
                    sourceSampleRateHz = outputSampleRate,
                )
            } finally {
                sampleBuilder.clear()
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: IOException) {
            throw exception
        } catch (exception: Exception) {
            throw IOException("AAC audio could not be decoded.", exception)
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
                Unit
            }
            try {
                codec?.release()
            } finally {
                try {
                    extractor.release()
                } finally {
                    source.close()
                    decodedSamples?.clear()
                }
            }
        }
    }

    private fun checkCancellation(isCancelled: () -> Boolean) {
        if (isCancelled()) throw CancellationException("Transcription was cancelled.")
    }

    private fun safeAudioFile(segment: AudioSegmentEntity): File {
        if (!SAFE_SESSION_ID.matches(segment.sessionId)) {
            throw IOException("Recording session identifier is invalid.")
        }
        if (segment.segmentIndex <= 0) throw IOException("Recording segment index is invalid.")
        val sessionsRoot = sessionsDirectory.canonicalFile
        val expectedEncryptedName = "segment-%06d.aac.ev".format(segment.segmentIndex)
        val expectedPlainName = "segment-%06d.aac".format(segment.segmentIndex)
        val file = File(sessionsRoot, segment.audioFileRelativePath).canonicalFile
        val sessionDirectory = File(sessionsRoot, segment.sessionId).canonicalFile
        if (sessionDirectory.parentFile != sessionsRoot ||
            file.parentFile != sessionDirectory ||
            file.name !in setOf(expectedEncryptedName, expectedPlainName)
        ) {
            throw IOException("Recording audio path does not match the selected catalog item.")
        }
        return file
    }

    private fun appendDecodedSamples(
        buffer: ByteBuffer,
        encoding: Int,
        destination: ShortArrayBuilder,
    ) {
        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                if (buffer.remaining() % 2 != 0) throw IOException("AAC decoder returned incomplete PCM.")
                while (buffer.remaining() >= 2) destination.add(buffer.short)
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                if (buffer.remaining() % 4 != 0) throw IOException("AAC decoder returned incomplete PCM.")
                while (buffer.remaining() >= 4) {
                    val value = buffer.float.coerceIn(-1f, 1f)
                    destination.add((value * Short.MAX_VALUE).toInt().toShort())
                }
            }
            else -> throw IOException("AAC decoder returned an unsupported PCM format.")
        }
    }

    private fun sampleLimit(
        expectedDurationMillis: Long,
        sampleRateHz: Int,
        channelCount: Int,
    ): Int {
        if (expectedDurationMillis <= 0) throw IOException("Recording duration is invalid.")
        val allowedDurationMillis = expectedDurationMillis + MAX_DURATION_OVERRUN_MILLIS
        val maximum = allowedDurationMillis * sampleRateHz * channelCount / 1_000
        if (maximum <= 0 || maximum > Int.MAX_VALUE) {
            throw IOException("Recording duration exceeds the safe decode limit.")
        }
        return maximum.toInt()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private class ByteArrayMediaDataSource(
        private val data: ByteArray,
    ) : MediaDataSource() {
        private var closed = false

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (closed) throw IOException("AAC source is closed.")
            if (position >= data.size) return -1
            if (position < 0 || offset < 0 || size < 0 || offset > buffer.size - size) {
                throw IOException("AAC source read range is invalid.")
            }
            val count = minOf(size.toLong(), data.size - position).toInt()
            data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }

        override fun getSize(): Long = if (closed) -1L else data.size.toLong()

        override fun close() {
            data.fill(0)
            closed = true
        }
    }

    private class ShortArrayBuilder(
        initialCapacity: Int,
        private val maximumSize: Int,
    ) {
        private var values = ShortArray(initialCapacity)
        private var size = 0

        fun add(value: Short) {
            if (size >= maximumSize) throw IOException("Decoded audio exceeds the safe decode limit.")
            if (size == values.size) {
                val expanded = values.copyOf(minOf(maximumSize, maxOf(1, values.size * 2)))
                values.fill(0)
                values = expanded
            }
            values[size++] = value
        }

        fun toShortArray(): ShortArray = values.copyOf(size)

        fun clear() {
            values.fill(0)
            size = 0
        }
    }

    companion object {
        private const val AAC_MIME = "audio/mp4a-latm"
        private const val ENCRYPTED_AUDIO_SUFFIX = ".aac.ev"
        private const val MAX_COMPRESSED_BYTES = 16L * 1_024 * 1_024
        private const val MAX_DURATION_OVERRUN_MILLIS = 3_000L
        private const val MAX_IDLE_CODEC_LOOPS = 1_000
        private const val MAX_CHANNELS = 8
        private const val TARGET_SAMPLE_RATE_HZ = 16_000
        private const val MIN_SAMPLE_RATE_HZ = 8_000
        private const val MAX_SAMPLE_RATE_HZ = 192_000
        private const val MAX_OUTPUT_SAMPLES = TARGET_SAMPLE_RATE_HZ * 60 * 30
        private const val INITIAL_PCM_CAPACITY = 32_768
        private const val CODEC_TIMEOUT_MICROS = 10_000L
        private val SAFE_SESSION_ID = Regex("[A-Za-z0-9-]{1,64}")
    }
}

private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
    if (containsKey(key)) getInteger(key) else defaultValue

internal fun convertInterleavedPcm16ToMono16k(
    samples: ShortArray,
    channelCount: Int,
    sourceSampleRateHz: Int,
): FloatArray {
    try {
        if (channelCount !in 1..8 ||
            sourceSampleRateHz !in 8_000..192_000 ||
            samples.size % channelCount != 0
        ) {
            throw IOException("Decoded PCM format is invalid.")
        }
        val sourceFrames = samples.size / channelCount
        if (sourceFrames == 0) throw IOException("AAC decoder returned no PCM samples.")
        val targetFrames = (
            sourceFrames.toLong() * 16_000 + sourceSampleRateHz - 1
            ) / sourceSampleRateHz
        if (targetFrames <= 0 || targetFrames > 16_000 * 60 * 30) {
            throw IOException("Decoded audio exceeds the safe output limit.")
        }
        val mono = FloatArray(sourceFrames)
        for (frame in 0 until sourceFrames) {
            var mixed = 0f
            for (channel in 0 until channelCount) {
                mixed += samples[frame * channelCount + channel] / 32768f
            }
            mono[frame] = mixed / channelCount
        }
        return try {
            FloatArray(targetFrames.toInt()) { targetIndex ->
                val sourcePosition = targetIndex.toDouble() * sourceSampleRateHz / 16_000
                val lower = floor(sourcePosition).toInt().coerceAtMost(sourceFrames - 1)
                val upper = minOf(lower + 1, sourceFrames - 1)
                val fraction = (sourcePosition - lower).toFloat()
                mono[lower] + (mono[upper] - mono[lower]) * fraction
            }
        } finally {
            mono.fill(0f)
        }
    } finally {
        samples.fill(0)
    }
}
