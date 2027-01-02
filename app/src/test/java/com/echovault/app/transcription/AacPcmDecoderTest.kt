package com.echovault.app.transcription

import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.SegmentFileState
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AacPcmDecoderTest {
    @Test
    fun downmixesStereoAndClearsInputSamples() {
        val samples = shortArrayOf(32_767, 0, 0, 32_767)

        val result = convertInterleavedPcm16ToMono16k(samples, channelCount = 2, sourceSampleRateHz = 16_000)

        assertEquals(2, result.size)
        assertTrue(result.all { it in 0.49f..0.51f })
        assertTrue(samples.all { it == 0.toShort() })
    }

    @Test
    fun resamples48KhzPcmTo16Khz() {
        val samples = ShortArray(48_000) { index -> if (index % 2 == 0) 16_000 else -16_000 }

        val result = convertInterleavedPcm16ToMono16k(
            samples,
            channelCount = 1,
            sourceSampleRateHz = 48_000,
        )

        assertEquals(16_000, result.size)
    }

    @Test
    fun rejectsMalformedPcmAndClearsIt() {
        val samples = shortArrayOf(10, 20, 30)

        assertThrows(IOException::class.java) {
            convertInterleavedPcm16ToMono16k(samples, channelCount = 2, sourceSampleRateHz = 16_000)
        }

        assertTrue(samples.all { it == 0.toShort() })
    }

    @Test
    fun decoderHonorsCancellationBeforeReadingAudio() {
        val sessionId = UUID.randomUUID().toString()
        val segment = AudioSegmentEntity(
            sessionId = sessionId,
            segmentIndex = 1,
            audioFileRelativePath = "$sessionId/segment-000001.aac",
            sidecarRelativePath = "$sessionId/segment-000001.json",
            startWallTimeMillis = 1,
            startElapsedRealtimeNanos = 1,
            timeZoneId = "UTC",
            sampleCount = 1,
            sampleRateHz = 16_000,
            durationMillis = 1,
            byteCount = 1,
            sha256 = "0".repeat(64),
            state = SegmentFileState.FINALIZED,
        )

        assertThrows(CancellationException::class.java) {
            AacPcmDecoder(File("unused"), SessionCrypto.generate())
                .decode(segment, isCancelled = { true })
        }
    }
}
