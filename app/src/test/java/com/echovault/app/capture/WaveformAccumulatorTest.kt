package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class WaveformAccumulatorTest {
    @Test
    fun liveBufferKeepsOnlyTheNewestSamples() {
        val buffer = LiveWaveformBuffer(capacity = 3)

        listOf(10, 20, 30, 40).forEach(buffer::add)

        assertEquals(listOf(20, 30, 40), buffer.snapshot())
    }

    @Test
    fun pcmPeakConvertsSignedLittleEndianSamplesToEightBitAmplitude() {
        val pcm = byteArrayOf(
            0x00, 0x40,
            0xff.toByte(), 0x7f,
            0x00, 0x80.toByte(),
            0x00, 0x00,
        )

        assertEquals(255, PcmAmplitude.peak(pcm))
        assertEquals(254, PcmAmplitude.peak(pcm, length = 4))
    }

    @Test
    fun segmentEnvelopeBucketsPeaksAndRetainsOnlyFutureSamples() {
        val accumulator = SegmentWaveformAccumulator(sampleRateHz = 1_000, intervalMillis = 100)
        accumulator.add(frame = 99, peak = 255)
        accumulator.add(frame = 100, peak = 40)
        accumulator.add(frame = 180, peak = 120)
        accumulator.add(frame = 200, peak = 200)
        accumulator.add(frame = 349, peak = 30)
        accumulator.add(frame = 350, peak = 80)

        val firstSegment = accumulator.take(startFrame = 100, frameCount = 250)
        val nextSegment = accumulator.take(startFrame = 350, frameCount = 50)

        assertEquals(listOf(120, 200, 30), firstSegment?.map { it.toInt() and 0xff })
        assertEquals(listOf(80), nextSegment?.map { it.toInt() and 0xff })
    }
}
