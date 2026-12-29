package com.echovault.app.capture

import java.util.TreeMap
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

internal class LiveWaveformBuffer(private val capacity: Int = DEFAULT_LIVE_WAVEFORM_CAPACITY) {
    private val values: AtomicIntegerArray
    private val sequence = AtomicLong(0)

    init {
        require(capacity > 0)
        values = AtomicIntegerArray(capacity)
    }

    fun add(peak: Int) {
        val next = sequence.get()
        values.set((next % capacity).toInt(), peak.coerceIn(0, MAX_WAVEFORM_AMPLITUDE))
        sequence.lazySet(next + 1)
    }

    fun snapshot(): List<Int> {
        val end = sequence.get()
        val count = minOf(end, capacity.toLong()).toInt()
        val start = end - count
        return List(count) { index ->
            values.get(((start + index) % capacity).toInt())
        }
    }

    private companion object {
        const val DEFAULT_LIVE_WAVEFORM_CAPACITY = 96
    }
}

internal object PcmAmplitude {
    fun peak(bytes: ByteArray, length: Int = bytes.size): Int {
        require(length in 0..bytes.size && length % CaptureConfig.BYTES_PER_SAMPLE == 0)
        var peak = 0
        var index = 0
        while (index < length) {
            val sample = (
                (bytes[index + 1].toInt() shl 8) or
                    (bytes[index].toInt() and 0xff)
                ).toShort().toInt()
            peak = maxOf(peak, abs(sample.toLong()).toInt())
            index += CaptureConfig.BYTES_PER_SAMPLE
        }
        return (peak * MAX_WAVEFORM_AMPLITUDE / MAX_PCM_AMPLITUDE)
            .coerceIn(0, MAX_WAVEFORM_AMPLITUDE)
    }

    private const val MAX_PCM_AMPLITUDE = 32_768
}

internal class SegmentWaveformAccumulator(
    private val sampleRateHz: Int = CaptureConfig.SAMPLE_RATE_HZ,
    private val intervalMillis: Int = WAVEFORM_SAMPLE_INTERVAL_MILLIS,
) {
    private val peaksByFrame = TreeMap<Long, Int>()

    init {
        require(sampleRateHz > 0)
        require(intervalMillis > 0)
    }

    fun add(frame: Long, peak: Int) {
        require(frame >= 0)
        peaksByFrame[frame] = peak.coerceIn(0, MAX_WAVEFORM_AMPLITUDE)
    }

    fun take(startFrame: Long, frameCount: Long): ByteArray? {
        require(startFrame >= 0 && frameCount >= 0)
        if (frameCount == 0L) return null
        val endFrame = Math.addExact(startFrame, frameCount)
        val intervalFrames = (sampleRateHz.toLong() * intervalMillis / 1_000L).coerceAtLeast(1)
        val bucketCount = ((frameCount + intervalFrames - 1) / intervalFrames).toInt()
        val peaks = ByteArray(bucketCount)

        peaksByFrame.headMap(startFrame, false).clear()
        val samples = peaksByFrame.subMap(startFrame, true, endFrame, false)
        samples.forEach { (frame, peak) ->
            val bucket = ((frame - startFrame) / intervalFrames).toInt()
            peaks[bucket] = maxOf(peaks[bucket].toInt() and 0xff, peak).toByte()
        }
        peaksByFrame.headMap(endFrame, false).clear()
        return peaks
    }
}

internal const val WAVEFORM_SAMPLE_INTERVAL_MILLIS = 250
internal const val MAX_WAVEFORM_AMPLITUDE = 255
