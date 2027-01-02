package com.echovault.app.capture

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo as AndroidMediaCodecInfo
import android.media.MediaFormat
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.SegmentSidecar
import com.echovault.app.storage.SessionSidecar
import com.echovault.app.storage.RecordingGapReason
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class CaptureProgress(
    val capturedFrames: Long = 0,
    val encodedFrames: Long = 0,
    val segmentCount: Int = 0,
    val framesBehindMonotonicClock: Long = 0,
    val availableStorageBytes: Long? = null,
    val storageWarning: String? = null,
    val liveWaveform: List<Int> = emptyList(),
    val lastAudioFrameElapsedRealtimeMillis: Long = 0,
)

internal data class CapturePipelineResult(
    val capturedFrames: Long,
    val encodedFrames: Long,
    val segmentCount: Int,
    val nextSegmentIndex: Int,
    val framesBehindMonotonicClock: Long,
)

internal class AudioCapturePipeline(
    context: Context,
    session: SessionSidecar,
    private val sessionDirectory: File,
    firstSegmentIndex: Int,
    private val presentationOffsetFrames: Long,
    crypto: SessionCrypto,
    onSilencedChanged: (Boolean) -> Unit,
    private val onFrameGap: (Long, Long) -> Unit,
    onSegmentFinalized: (SegmentSidecar) -> Unit,
    private val onProgress: (CaptureProgress) -> Unit,
    private val onFailure: (Exception) -> Unit,
) {
    private val audioSource = MicrophoneAudioSource(context, onSilencedChanged)
    private val pcmQueue = ArrayBlockingQueue<PipelineInput>(CaptureConfig.QUEUED_PCM_BUFFERS)
    private val failure = AtomicReference<Exception?>()
    private val stopRequested = AtomicBoolean(false)
    private val capturedFrames = AtomicLong(0)
    private val encodedFrames = AtomicLong(0)
    private val segmentCount = AtomicInteger(firstSegmentIndex - 1)
    private val framesBehindClock = AtomicLong(0)
    private val availableStorageBytes = AtomicLong(-1)
    private val lastAudioFrameElapsedRealtimeMillis = AtomicLong(0)
    private val storageWarning = AtomicReference<String?>()
    private val lastProgressPublishElapsedMillis = AtomicLong(0)
    private val liveWaveform = LiveWaveformBuffer()
    private val writer = AdtsSegmentWriter(
        sessionDirectory = sessionDirectory,
        session = session,
        presentationOffsetFrames = presentationOffsetFrames,
        crypto = crypto,
        onSegmentFinalized = onSegmentFinalized,
        firstSegmentIndex = firstSegmentIndex,
    )

    @Volatile
    private var codec: MediaCodec? = null

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var encoderThread: Thread? = null

    @Volatile
    private var runStartElapsedRealtimeNanos = 0L

    private var started = false
    private var stopped = false

    fun start() {
        check(!started) { "Capture pipeline has already started." }
        var codecStarted = false
        try {
            updateStorageStatus()
            val createdCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec = createdCodec
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                CaptureConfig.SAMPLE_RATE_HZ,
                CaptureConfig.CHANNEL_COUNT,
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    AndroidMediaCodecInfo.CodecProfileLevel.AACObjectLC,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, CaptureConfig.AAC_BIT_RATE_BPS)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CaptureConfig.READ_BUFFER_BYTES)
            }
            createdCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            createdCodec.start()
            codecStarted = true
            runStartElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            lastAudioFrameElapsedRealtimeMillis.set(SystemClock.elapsedRealtime())
            audioSource.start()

            encoderThread = Thread(::encodeLoop, "echovault-aac-encoder").apply {
                priority = Thread.NORM_PRIORITY
                start()
            }
            captureThread = Thread(::captureLoop, "echovault-microphone").apply {
                start()
            }
            started = true
            publishProgress(force = true)
        } catch (exception: Exception) {
            stopRequested.set(true)
            try {
                audioSource.stop()
            } catch (stopException: Exception) {
                exception.addSuppressed(stopException)
            }
            audioSource.close()
            if (codecStarted) codec?.stop()
            codec?.release()
            codec = null
            writer.close()
            throw exception
        }
    }

    fun progress(): CaptureProgress = CaptureProgress(
        capturedFrames = capturedFrames.get(),
        encodedFrames = encodedFrames.get(),
        segmentCount = segmentCount.get(),
        framesBehindMonotonicClock = framesBehindClock.get(),
        availableStorageBytes = availableStorageBytes.get().takeIf { it >= 0 },
        storageWarning = storageWarning.get(),
        liveWaveform = liveWaveform.snapshot(),
        lastAudioFrameElapsedRealtimeMillis = lastAudioFrameElapsedRealtimeMillis.get(),
    )

    fun stop(): CapturePipelineResult {
        check(started) { "Capture pipeline has not started." }
        if (stopped) return result()
        stopped = true
        stopRequested.set(true)
        try {
            audioSource.stop()
        } catch (exception: Exception) {
            fail(exception)
        }

        val capture = captureThread
        if (capture != null) {
            capture.join(THREAD_JOIN_TIMEOUT_MILLIS)
            if (capture.isAlive) fail(IOException("Microphone capture did not stop in time."))
        }
        val encoder = encoderThread
        if (encoder != null) {
            encoder.join(ENCODER_JOIN_TIMEOUT_MILLIS)
            if (encoder.isAlive) fail(IOException("Audio encoder did not finish in time."))
        }
        audioSource.close()
        releaseCodec()

        val problem = failure.get()
        if (problem != null) {
            throw CapturePipelineException(
                message = problem.message ?: "Audio capture was interrupted.",
                cause = problem,
                progress = progress(),
            )
        }
        return result()
    }

    fun abort(): Boolean {
        stopRequested.set(true)
        try {
            audioSource.stop()
        } catch (_: Exception) {
            // Closing the source below is the second attempt to unblock a pending read.
        }

        var captureStopped = joinThread(captureThread, ABORT_JOIN_TIMEOUT_MILLIS)
        if (!captureStopped) {
            audioSource.close()
            captureThread?.interrupt()
            captureStopped = joinThread(captureThread, ABORT_JOIN_TIMEOUT_MILLIS)
        }

        var encoderStopped = joinThread(encoderThread, ABORT_ENCODER_JOIN_TIMEOUT_MILLIS)
        if (!encoderStopped) {
            releaseCodecForAbort()
            encoderThread?.interrupt()
            encoderStopped = joinThread(encoderThread, ABORT_JOIN_TIMEOUT_MILLIS)
        }

        if (!captureStopped || !encoderStopped) return false
        audioSource.close()
        releaseCodecForAbort()
        writer.close()
        stopped = true
        return true
    }

    private fun captureLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val accounting = FrameAccounting(
                sampleRateHz = CaptureConfig.SAMPLE_RATE_HZ,
                startElapsedRealtimeNanos = runStartElapsedRealtimeNanos,
            )
            val buffer = ByteArray(CaptureConfig.READ_BUFFER_BYTES)
            var frameDriftGapReported = false
            var lastStorageCheckElapsedMillis = SystemClock.elapsedRealtime()
            while (!stopRequested.get()) {
                val bytesRead = audioSource.read(buffer)
                val readElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                if (bytesRead < 0) {
                    if (stopRequested.get()) break
                    throw IOException("Microphone read failed with Android error $bytesRead.")
                }
                if (bytesRead == 0) continue
                lastAudioFrameElapsedRealtimeMillis.set(SystemClock.elapsedRealtime())
                if (bytesRead % CaptureConfig.BYTES_PER_SAMPLE != 0) {
                    throw IOException("Microphone returned an incomplete PCM sample.")
                }

                val sampleFrames = bytesRead / CaptureConfig.BYTES_PER_SAMPLE
                val accountingSnapshot = accounting.recordRead(
                    frames = sampleFrames,
                    elapsedRealtimeNanos = readElapsedRealtimeNanos,
                )
                capturedFrames.set(accountingSnapshot.capturedFrames)
                framesBehindClock.set(accountingSnapshot.framesBehindMonotonicClock)
                if (!frameDriftGapReported &&
                    accountingSnapshot.framesBehindMonotonicClock >= CaptureConfig.FRAME_DRIFT_WARNING_FRAMES
                ) {
                    val estimatedStart = (
                        readElapsedRealtimeNanos -
                            framesToNanos(accountingSnapshot.framesBehindMonotonicClock)
                        ).coerceAtLeast(runStartElapsedRealtimeNanos)
                    onFrameGap(estimatedStart, readElapsedRealtimeNanos)
                    frameDriftGapReported = true
                }
                val chunkStartFrame = presentationOffsetFrames +
                    accountingSnapshot.capturedFrames - sampleFrames
                val amplitude = PcmAmplitude.peak(buffer, bytesRead)
                liveWaveform.add(amplitude)
                val packet = PcmInput(
                    bytes = buffer.copyOf(bytesRead),
                    presentationTimeUs = framesToMicroseconds(chunkStartFrame),
                    startFrame = chunkStartFrame,
                    peakAmplitude = amplitude,
                )
                if (!pcmQueue.offer(packet, QUEUE_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    throw IOException("Audio encoder fell behind; capture stopped to avoid silently dropping microphone data.")
                }
                val elapsedMillis = readElapsedRealtimeNanos / NANOS_PER_MILLISECOND
                if (elapsedMillis - lastStorageCheckElapsedMillis >= STORAGE_CHECK_INTERVAL_MILLIS) {
                    updateStorageStatus()
                    lastStorageCheckElapsedMillis = elapsedMillis
                }
                publishProgress()
            }
        } catch (exception: Exception) {
            if (!stopRequested.get()) fail(exception)
        } finally {
            if (failure.get() != null) {
                try {
                    audioSource.stop()
                } catch (_: Exception) {
                    // The original capture failure is the actionable error.
                }
                pcmQueue.clear()
            }
            offerEndOfInput()
        }
    }

    private fun encodeLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var endOfStreamQueued = false
            var endOfStreamSeen = false
            var endOfStreamDeadline = Long.MAX_VALUE
            while (!endOfStreamSeen) {
                val input = pcmQueue.poll(QUEUE_POLL_MILLIS, TimeUnit.MILLISECONDS)
                if (input == EndOfInput) {
                    queueEndOfStream()
                    endOfStreamQueued = true
                    endOfStreamDeadline = SystemClock.elapsedRealtime() + ENCODER_JOIN_TIMEOUT_MILLIS
                } else if (input is PcmInput) {
                    queuePcm(input)
                }

                endOfStreamSeen = drainEncoder(endOfStreamQueued)
                if (endOfStreamQueued &&
                    !endOfStreamSeen &&
                    SystemClock.elapsedRealtime() >= endOfStreamDeadline
                ) {
                    throw IOException("AAC encoder did not flush before timeout.")
                }
            }

            if (failure.get() == null) {
                val accounting = writer.finish()
                encodedFrames.set(accounting.totalEncodedFrames)
                segmentCount.set(accounting.completedSegments)
            } else {
                writer.close()
            }
            publishProgress(force = true)
        } catch (exception: Exception) {
            fail(exception)
            try {
                writer.close()
            } catch (closeException: Exception) {
                exception.addSuppressed(closeException)
            }
        }
    }

    private fun queuePcm(input: PcmInput) {
        val activeCodec = codec ?: throw IllegalStateException("AAC encoder is unavailable.")
        writer.recordAmplitudeSample(input.startFrame, input.peakAmplitude)
        while (true) {
            val inputIndex = activeCodec.dequeueInputBuffer(CODEC_TIMEOUT_MICROS)
            if (inputIndex >= 0) {
                val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                    ?: throw IOException("AAC encoder provided no input buffer.")
                inputBuffer.clear()
                inputBuffer.put(input.bytes)
                activeCodec.queueInputBuffer(
                    inputIndex,
                    0,
                    input.bytes.size,
                    input.presentationTimeUs,
                    0,
                )
                drainEncoder(endOfStreamQueued = false)
                return
            }
            drainEncoder(endOfStreamQueued = false)
        }
    }

    private fun queueEndOfStream() {
        val activeCodec = codec ?: throw IllegalStateException("AAC encoder is unavailable.")
        val deadline = SystemClock.elapsedRealtime() + ENCODER_JOIN_TIMEOUT_MILLIS
        while (SystemClock.elapsedRealtime() < deadline) {
            val inputIndex = activeCodec.dequeueInputBuffer(CODEC_TIMEOUT_MICROS)
            if (inputIndex >= 0) {
                activeCodec.queueInputBuffer(
                    inputIndex,
                    0,
                    0,
                    framesToMicroseconds(presentationOffsetFrames + capturedFrames.get()),
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
                return
            }
            drainEncoder(endOfStreamQueued = false)
        }
        throw IOException("AAC encoder did not accept the end-of-stream marker.")
    }

    private fun drainEncoder(endOfStreamQueued: Boolean): Boolean {
        val activeCodec = codec ?: throw IllegalStateException("AAC encoder is unavailable.")
        val info = MediaCodec.BufferInfo()
        var endOfStreamSeen = false
        val timeoutUs = if (endOfStreamQueued) CODEC_DRAIN_TIMEOUT_MICROS else 0L
        while (!endOfStreamSeen) {
            when (val outputIndex = activeCodec.dequeueOutputBuffer(info, timeoutUs)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED,
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED,
                -> Unit
                else -> if (outputIndex >= 0) {
                    val isCodecConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !isCodecConfig) {
                        val outputBuffer = activeCodec.getOutputBuffer(outputIndex)
                            ?: throw IOException("AAC encoder provided no output buffer.")
                        val payload = readPayload(outputBuffer, info)
                        writer.writeAccessUnit(payload)
                        val accounting = writer.snapshot()
                        encodedFrames.set(accounting.totalEncodedFrames)
                        segmentCount.set(accounting.completedSegments)
                        publishProgress()
                    }
                    endOfStreamSeen = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    activeCodec.releaseOutputBuffer(outputIndex, false)
                }
            }
        }
        return endOfStreamSeen
    }

    private fun readPayload(buffer: ByteBuffer, info: MediaCodec.BufferInfo): ByteArray {
        val payload = ByteArray(info.size)
        val readable = buffer.duplicate()
        readable.position(info.offset)
        readable.limit(info.offset + info.size)
        readable.get(payload)
        return payload
    }

    private fun offerEndOfInput() {
        while (encoderThread?.isAlive == true) {
            try {
                if (pcmQueue.offer(EndOfInput, QUEUE_WAIT_MILLIS, TimeUnit.MILLISECONDS)) return
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    private fun publishProgress(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        while (true) {
            val previous = lastProgressPublishElapsedMillis.get()
            if (!force && now - previous < PROGRESS_INTERVAL_MILLIS) return
            if (lastProgressPublishElapsedMillis.compareAndSet(previous, now)) break
        }
        onProgress(progress())
    }

    private fun updateStorageStatus() {
        val availableBytes = StatFs(sessionDirectory.absolutePath).availableBytes
        availableStorageBytes.set(availableBytes)
        storageWarning.set(CaptureStoragePolicy.warning(availableBytes))
        if (CaptureStoragePolicy.shouldStop(availableBytes)) {
            val now = SystemClock.elapsedRealtimeNanos()
            throw CaptureInterruptionException(
                reason = RecordingGapReason.STORAGE,
                detectedBy = "storage_threshold",
                startElapsedRealtimeNanos = now,
                endElapsedRealtimeNanos = now,
                message = "Recording stopped because storage is critically low. No recordings were deleted.",
            )
        }
    }

    private fun framesToNanos(frames: Long): Long =
        (frames / CaptureConfig.SAMPLE_RATE_HZ) * NANOS_PER_SECOND +
            (frames % CaptureConfig.SAMPLE_RATE_HZ) * NANOS_PER_SECOND /
            CaptureConfig.SAMPLE_RATE_HZ

    private fun fail(exception: Exception) {
        if (failure.compareAndSet(null, exception)) {
            stopRequested.set(true)
            try {
                audioSource.stop()
            } catch (stopException: Exception) {
                exception.addSuppressed(stopException)
            }
            onFailure(exception)
        }
    }

    private fun releaseCodec() {
        val activeCodec = codec ?: return
        codec = null
        try {
            activeCodec.stop()
        } catch (exception: IllegalStateException) {
            if (failure.get() == null) fail(exception)
        } finally {
            activeCodec.release()
        }
    }

    private fun releaseCodecForAbort() {
        val activeCodec = codec ?: return
        codec = null
        try {
            activeCodec.stop()
        } catch (_: Exception) {
            // Release is still required if the codec has already failed.
        } finally {
            activeCodec.release()
        }
    }

    private fun joinThread(thread: Thread?, timeoutMillis: Long): Boolean {
        if (thread == null) return true
        return try {
            thread.join(timeoutMillis)
            !thread.isAlive
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun result(): CapturePipelineResult {
        val accounting = writer.snapshot()
        return CapturePipelineResult(
            capturedFrames = capturedFrames.get(),
            encodedFrames = encodedFrames.get(),
            segmentCount = accounting.completedSegments,
            nextSegmentIndex = accounting.nextSegmentIndex,
            framesBehindMonotonicClock = framesBehindClock.get(),
        )
    }

    private fun framesToMicroseconds(frames: Long): Long =
        frames * MICROSECONDS_PER_SECOND / CaptureConfig.SAMPLE_RATE_HZ

    private data class PcmInput(
        val bytes: ByteArray,
        val presentationTimeUs: Long,
        val startFrame: Long,
        val peakAmplitude: Int,
    ) : PipelineInput

    private interface PipelineInput

    private object EndOfInput : PipelineInput

    private companion object {
        const val QUEUE_WAIT_MILLIS = 500L
        const val QUEUE_POLL_MILLIS = 20L
        const val CODEC_TIMEOUT_MICROS = 10_000L
        const val CODEC_DRAIN_TIMEOUT_MICROS = 100_000L
        const val THREAD_JOIN_TIMEOUT_MILLIS = 10_000L
        const val ENCODER_JOIN_TIMEOUT_MILLIS = 15_000L
        const val ABORT_JOIN_TIMEOUT_MILLIS = 1_000L
        const val ABORT_ENCODER_JOIN_TIMEOUT_MILLIS = 5_000L
        const val MICROSECONDS_PER_SECOND = 1_000_000L
        const val PROGRESS_INTERVAL_MILLIS = 500L
        const val STORAGE_CHECK_INTERVAL_MILLIS = 5_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
    }
}

internal class CapturePipelineException(
    message: String,
    cause: Exception,
    val progress: CaptureProgress,
) : IOException(message, cause)
