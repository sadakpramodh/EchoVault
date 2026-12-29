package com.echovault.app.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaveformEnvelopeTest {
    @Test
    fun legacySegmentSidecarWithoutEnvelopeStillDecodes() {
        val legacy = """
            {
              "schemaVersion":1,
              "sessionId":"legacy",
              "segmentIndex":1,
              "fileName":"segment-000001.aac",
              "sessionStartedWallTimeMillis":1735000000000,
              "sessionStartedElapsedRealtimeNanos":10000000000,
              "sessionTimeZoneId":"UTC",
              "startWallTimeMillis":1735000000000,
              "startElapsedRealtimeNanos":10000000000,
              "timeZoneId":"UTC",
              "sampleCount":1024,
              "sampleRateHz":16000,
              "durationMillis":64,
              "byteCount":20,
              "sha256":"abc",
              "state":"FINALIZED"
            }
        """.trimIndent()

        val decoded = RecordingMetadataCodec.decodeSegment(legacy.encodeToByteArray())

        assertNull(decoded.waveformPeakDataBase64)
        assertEquals(250, decoded.waveformSampleIntervalMillis)
    }

    @Test
    fun compactEnvelopeRoundTripsUnsignedAmplitudeBytes() {
        val expected = byteArrayOf(0, 1, 127, 0xff.toByte())

        assertArrayEquals(expected, WaveformEnvelope.decode(WaveformEnvelope.encode(expected)))
    }
}
