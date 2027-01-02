package com.echovault.app.transcription

import kotlin.math.max
import kotlin.math.sqrt

internal object EnergyVoiceActivityDetector {
    fun detect(
        pcm: FloatArray,
        sampleRateHz: Int,
        thresholdRms: Float = DEFAULT_THRESHOLD_RMS,
    ): List<SpeechChunk> {
        require(sampleRateHz > 0)
        require(thresholdRms > 0f && thresholdRms.isFinite())
        if (pcm.isEmpty()) return emptyList()

        val frameSamples = max(1, sampleRateHz * FRAME_MILLIS / 1_000)
        val frameCount = (pcm.size + frameSamples - 1) / frameSamples
        val runs = mutableListOf<IntRange>()
        var runStart = -1
        var lastVoiceFrame = -1

        for (frame in 0 until frameCount) {
            val start = frame * frameSamples
            val end = minOf(pcm.size, start + frameSamples)
            var sumSquares = 0.0
            for (sampleIndex in start until end) {
                val value = pcm[sampleIndex].takeIf(Float::isFinite) ?: 0f
                sumSquares += value * value
            }
            val rms = sqrt(sumSquares / (end - start))
            if (rms >= thresholdRms) {
                if (runStart < 0) runStart = frame
                lastVoiceFrame = frame
            } else if (runStart >= 0 && frame - lastVoiceFrame > HANGOVER_FRAMES) {
                addPaddedRun(runs, runStart, lastVoiceFrame + 1, frameCount)
                runStart = -1
                lastVoiceFrame = -1
            }
        }
        if (runStart >= 0) addPaddedRun(runs, runStart, lastVoiceFrame + 1, frameCount)

        val maxChunkSamples = sampleRateHz * MAX_CHUNK_MILLIS / 1_000
        return runs.flatMap { frameRange ->
            val chunks = mutableListOf<SpeechChunk>()
            var startSample = frameRange.first * frameSamples
            val endSample = minOf(pcm.size, (frameRange.last + 1) * frameSamples)
            while (endSample - startSample > maxChunkSamples) {
                val nextEnd = startSample + maxChunkSamples
                chunks += SpeechChunk(startSample, nextEnd)
                startSample = nextEnd
            }
            if (endSample > startSample) chunks += SpeechChunk(startSample, endSample)
            chunks
        }
    }

    private fun addPaddedRun(
        runs: MutableList<IntRange>,
        startFrame: Int,
        endFrameExclusive: Int,
        frameCount: Int,
    ) {
        val start = (startFrame - PADDING_FRAMES).coerceAtLeast(0)
        val end = (endFrameExclusive + PADDING_FRAMES).coerceAtMost(frameCount)
        if (end - start < MIN_SPEECH_FRAMES) return
        val previous = runs.lastOrNull()
        if (previous != null && previous.last + 1 >= start) {
            runs[runs.lastIndex] = previous.first..max(previous.last, end - 1)
        } else {
            runs += start until end
        }
    }

    private const val FRAME_MILLIS = 30
    private const val HANGOVER_FRAMES = 8
    private const val PADDING_FRAMES = 2
    private const val MIN_SPEECH_FRAMES = 5
    private const val MAX_CHUNK_MILLIS = 30_000
    private const val DEFAULT_THRESHOLD_RMS = 0.01f
}
