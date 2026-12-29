package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntheticAudioSourceTest {
    @Test
    fun sampleReadsKeepSilenceAndPreserveFrameAccounting() {
        val source = SyntheticAudioSource(
            listOf(
                ShortArray(1_600) { if (it % 2 == 0) 0 else 1_200 },
                ShortArray(1_600),
            ),
        )
        val startNanos = 5_000_000_000L
        val accounting = FrameAccounting(
            sampleRateHz = CaptureConfig.SAMPLE_RATE_HZ,
            startElapsedRealtimeNanos = startNanos,
        )
        val buffer = ByteArray(CaptureConfig.READ_BUFFER_BYTES)
        source.start()
        try {
            val firstBytes = source.read(buffer)
            val firstSnapshot = accounting.recordRead(
                frames = firstBytes / CaptureConfig.BYTES_PER_SAMPLE,
                elapsedRealtimeNanos = startNanos + 100_000_000L,
            )
            val secondBytes = source.read(buffer)
            val secondSnapshot = accounting.recordRead(
                frames = secondBytes / CaptureConfig.BYTES_PER_SAMPLE,
                elapsedRealtimeNanos = startNanos + 200_000_000L,
            )

            assertEquals(3_200L, secondSnapshot.capturedFrames)
            assertEquals(3_200L, secondSnapshot.expectedFrames)
            assertTrue(firstSnapshot.framesBehindMonotonicClock == 0L)
            assertEquals(0, buffer.take(secondBytes).count { it.toInt() != 0 })
        } finally {
            source.close()
        }
    }

    private class SyntheticAudioSource(
        private val samples: List<ShortArray>,
    ) : AudioSource {
        private var started = false
        private var nextChunk = 0

        override fun start() {
            started = true
        }

        override fun read(buffer: ByteArray): Int {
            check(started)
            val chunk = samples.getOrNull(nextChunk++) ?: return 0
            val bytes = chunk.size * CaptureConfig.BYTES_PER_SAMPLE
            require(buffer.size >= bytes)
            chunk.forEachIndexed { index, sample ->
                buffer[index * 2] = sample.toInt().toByte()
                buffer[index * 2 + 1] = (sample.toInt() shr 8).toByte()
            }
            return bytes
        }

        override fun stop() {
            started = false
        }

        override fun close() {
            stop()
        }
    }
}
