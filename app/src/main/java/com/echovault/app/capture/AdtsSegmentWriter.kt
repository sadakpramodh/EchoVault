package com.echovault.app.capture

import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.DurableFileOperations
import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.RecordingMetadataCodec
import com.echovault.app.storage.SegmentWriteMarker
import com.echovault.app.storage.SegmentFileState
import com.echovault.app.storage.SegmentSidecar
import com.echovault.app.storage.SessionSidecar
import com.echovault.app.storage.WaveformEnvelope
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

internal class AdtsSegmentWriter(
    private val sessionDirectory: File,
    private val session: SessionSidecar,
    private val presentationOffsetFrames: Long,
    private val crypto: SessionCrypto? = null,
    private val onSegmentFinalized: (SegmentSidecar) -> Unit = {},
    targetFrames: Long = CaptureConfig.segmentTargetFrames,
    private val framesPerAccessUnit: Int = CaptureConfig.AAC_SAMPLES_PER_ACCESS_UNIT,
    firstSegmentIndex: Int = 1,
) : AutoCloseable {
    private val planner = SegmentRotationPlanner(
        targetFrames = targetFrames,
        framesPerAccessUnit = framesPerAccessUnit,
        firstSegmentIndex = firstSegmentIndex,
    )
    private val waveform = SegmentWaveformAccumulator()
    private var output: BufferedOutputStream? = null
    private var currentMarkerFile: File? = null

    init {
        if (!sessionDirectory.exists() && !sessionDirectory.mkdirs()) {
            throw IOException("Unable to create the local recording directory.")
        }
        if (!sessionDirectory.isDirectory) {
            throw IOException("The local recording path is not a directory.")
        }
        require(session.state == PersistedSessionState.RECORDING)
        require(presentationOffsetFrames >= 0)
    }

    fun writeAccessUnit(payload: ByteArray) {
        require(payload.isNotEmpty()) { "AAC access units must not be empty." }
        val plan = planner.planNextFrame()
        if (plan.rotateBeforeWrite) {
            finishCurrentSegment()
        }

        if (output == null) openSegment(plan.segmentIndex)

        val stream = output ?: throw IOException("No recording segment is open.")
        try {
            val header = AdtsHeader.forAacLcFrame(payload.size)
            stream.write(header)
            stream.write(payload)
            bytesSinceSync += header.size + payload.size
            if (bytesSinceSync >= SYNC_INTERVAL_BYTES) flushAndSync(stream)
            planner.recordWritten(plan)
            currentSegmentFrames += framesPerAccessUnit
        } catch (exception: IOException) {
            throw IOException("Unable to write the local audio segment.", exception)
        }
    }

    fun recordAmplitudeSample(frame: Long, peak: Int) {
        waveform.add(frame, peak)
    }

    fun finish(): SegmentAccounting {
        finishCurrentSegment()
        return planner.snapshot()
    }

    fun snapshot(): SegmentAccounting = planner.snapshot()

    override fun close() {
        output?.let(::closeCurrentPart)
    }

    private fun openSegment(segmentIndex: Int) {
        val segmentName = "segment-%06d".format(segmentIndex)
        val baseName = if (crypto == null) "$segmentName.aac" else "$segmentName.aac.ev"
        val finalFile = File(sessionDirectory, baseName)
        val partFile = File(sessionDirectory, "$baseName.part")
        if (finalFile.exists() || partFile.exists()) {
            throw IOException("Refusing to overwrite an existing audio segment.")
        }
        currentSegmentStartFrame = presentationOffsetFrames + planner.snapshot().totalEncodedFrames
        val markerName = "$segmentName.write.json" + if (crypto == null) "" else ".ev"
        val markerFile = File(sessionDirectory, markerName)
        val marker = SegmentWriteMarker(
            sessionId = session.sessionId,
            segmentIndex = segmentIndex,
            fileName = baseName,
            startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos +
                framesToNanos(currentSegmentStartFrame),
            startWallTimeMillis = session.startedWallTimeMillis + framesToMillis(currentSegmentStartFrame),
            timeZoneId = session.timeZoneId,
            startFrame = currentSegmentStartFrame,
        )
        val markerBytes = RecordingMetadataCodec.encode(marker)
        if (crypto == null) {
            DurableFileOperations.writeAtomically(markerFile, markerBytes)
        } else {
            DurableFileOperations.writeEncryptedAtomically(
                markerFile,
                markerBytes,
                crypto,
                RecordingAssociatedData.metadata(session.sessionId, markerName),
            )
        }
        currentMarkerFile = markerFile
        val fileStream = try {
            FileOutputStream(partFile, false)
        } catch (exception: IOException) {
            markerFile.delete()
            currentMarkerFile = null
            throw IOException("Unable to open a local audio segment.", exception)
        }
        fileOutput = fileStream
        val nonClosingFileStream = NonClosingOutputStream(fileStream)
        val contentStream = crypto?.newEncryptingStream(
            nonClosingFileStream,
            RecordingAssociatedData.segment(session.sessionId, baseName),
        ) ?: nonClosingFileStream
        output = BufferedOutputStream(contentStream, OUTPUT_BUFFER_BYTES)
        currentPartFile = partFile
        currentFinalFile = finalFile
        currentSegmentIndex = segmentIndex
        currentSegmentFrames = 0
        bytesSinceSync = 0
    }

    private fun finishCurrentSegment() {
        val stream = output ?: return
        val partFile = currentPartFile ?: throw IOException("Recording segment path is unavailable.")
        val finalFile = currentFinalFile ?: throw IOException("Recording segment path is unavailable.")
        closeCurrentPart(stream)
        if (!partFile.isFile || partFile.length() == 0L) {
            throw IOException("The local audio segment is empty.")
        }
        val sampleCount = currentSegmentFrames
        val startWallTimeMillis = session.startedWallTimeMillis +
            framesToMillis(currentSegmentStartFrame)
        val sidecar = SegmentSidecar(
            sessionId = session.sessionId,
            segmentIndex = currentSegmentIndex,
            fileName = finalFile.name,
            sessionStartedWallTimeMillis = session.startedWallTimeMillis,
            sessionStartedElapsedRealtimeNanos = session.startedElapsedRealtimeNanos,
            sessionTimeZoneId = session.timeZoneId,
            startWallTimeMillis = startWallTimeMillis,
            startElapsedRealtimeNanos = session.startedElapsedRealtimeNanos +
                framesToNanos(currentSegmentStartFrame),
            timeZoneId = session.timeZoneId,
            sampleCount = sampleCount,
            sampleRateHz = CaptureConfig.SAMPLE_RATE_HZ,
            durationMillis = framesToMillis(sampleCount),
            byteCount = partFile.length(),
            sha256 = DurableFileOperations.sha256(partFile),
            state = SegmentFileState.FINALIZED,
            waveformPeakDataBase64 = waveform
                .take(currentSegmentStartFrame, sampleCount)
                ?.let(WaveformEnvelope::encode),
            waveformSampleIntervalMillis = WAVEFORM_SAMPLE_INTERVAL_MILLIS,
        )
        DurableFileOperations.finalizePartFile(partFile, finalFile)
        val sidecarName = "segment-%06d.json".format(currentSegmentIndex)
        val sidecarFile = File(
            sessionDirectory,
            if (crypto == null) sidecarName else "$sidecarName.ev",
        )
        val sidecarBytes = RecordingMetadataCodec.encode(sidecar)
        if (crypto == null) {
            DurableFileOperations.writeAtomically(sidecarFile, sidecarBytes)
        } else {
            DurableFileOperations.writeEncryptedAtomically(
                sidecarFile,
                sidecarBytes,
                crypto,
                RecordingAssociatedData.metadata(session.sessionId, sidecarFile.name),
            )
        }
        currentPartFile = null
        currentFinalFile = null
        onSegmentFinalized(sidecar)
        currentMarkerFile?.let { markerFile ->
            if (markerFile.exists() && !markerFile.delete()) {
                throw IOException("Unable to remove finalized segment write marker.")
            }
        }
        currentMarkerFile = null
    }

    private fun closeCurrentPart(stream: BufferedOutputStream) {
        val fileStream = fileOutput
        var closeFailure: IOException? = null
        try {
            flushAndSync(stream)
        } catch (exception: IOException) {
            closeFailure = exception
        }
        try {
            stream.close()
        } catch (exception: IOException) {
            if (closeFailure == null) {
                closeFailure = exception
            } else {
                closeFailure.addSuppressed(exception)
            }
        }
        try {
            fileStream?.fd?.sync()
        } catch (exception: IOException) {
            if (closeFailure == null) {
                closeFailure = exception
            } else {
                closeFailure.addSuppressed(exception)
            }
        }
        try {
            fileStream?.close()
        } catch (exception: IOException) {
            if (closeFailure == null) {
                closeFailure = exception
            } else {
                closeFailure.addSuppressed(exception)
            }
        }
        output = null
        fileOutput = null
        if (fileStream == null && closeFailure == null) {
            closeFailure = IOException("Recording segment file handle is unavailable.")
        }
        if (closeFailure != null) {
            throw IOException("Unable to flush the local audio segment.", closeFailure)
        }
        bytesSinceSync = 0
    }

    private fun flushAndSync(stream: BufferedOutputStream) {
        stream.flush()
        (fileOutput ?: throw IOException("Recording segment file handle is unavailable."))
            .fd
            .sync()
        bytesSinceSync = 0
    }

    private fun framesToMillis(frames: Long): Long =
        frames * MILLIS_PER_SECOND / CaptureConfig.SAMPLE_RATE_HZ

    private fun framesToNanos(frames: Long): Long =
        (frames / CaptureConfig.SAMPLE_RATE_HZ) * NANOS_PER_SECOND +
            (frames % CaptureConfig.SAMPLE_RATE_HZ) * NANOS_PER_SECOND /
            CaptureConfig.SAMPLE_RATE_HZ

    private class NonClosingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        override fun close() {
            flush()
        }
    }

    private companion object {
        const val OUTPUT_BUFFER_BYTES = 32 * 1_024
        const val SYNC_INTERVAL_BYTES = 32 * 1_024
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
    }

    private var fileOutput: FileOutputStream? = null
    private var currentPartFile: File? = null
    private var currentFinalFile: File? = null
    private var currentSegmentStartFrame = 0L
    private var currentSegmentFrames = 0L
    private var currentSegmentIndex = 0
    private var bytesSinceSync = 0
}
