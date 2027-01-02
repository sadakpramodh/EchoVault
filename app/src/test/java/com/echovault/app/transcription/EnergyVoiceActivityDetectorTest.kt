package com.echovault.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyVoiceActivityDetectorTest {
    @Test
    fun silenceProducesNoSpeechChunks() {
        assertTrue(EnergyVoiceActivityDetector.detect(FloatArray(16_000), 16_000).isEmpty())
    }

    @Test
    fun detectsSpeechWithContextPadding() {
        val pcm = FloatArray(16_000)
        pcm.fill(0.2f, 4_800, 9_600)

        val chunks = EnergyVoiceActivityDetector.detect(pcm, 16_000)

        assertEquals(1, chunks.size)
        assertTrue(chunks.single().startSample < 4_800)
        assertTrue(chunks.single().endSample > 9_600)
    }

    @Test
    fun splitsLongSpeechIntoBoundedChunks() {
        val pcm = FloatArray(16_000 * 65) { 0.2f }

        val chunks = EnergyVoiceActivityDetector.detect(pcm, 16_000)

        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.endSample - it.startSample <= 16_000 * 30 })
        assertEquals(0, chunks.first().startSample)
        assertEquals(pcm.size, chunks.last().endSample)
    }
}
