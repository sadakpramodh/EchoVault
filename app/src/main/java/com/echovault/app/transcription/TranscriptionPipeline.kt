package com.echovault.app.transcription

import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

internal const val DEFAULT_PIPELINE_PARAMETERS = "aac=media-codec-v1;vad=energy-v1"
internal val RETRYABLE_JOB_STATES = setOf(
    TranscriptionJobState.FAILED,
    TranscriptionJobState.CANCELLED,
)

internal enum class TranscriptionJobState {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

internal data class TranscriptionJobSpec(
    val sessionId: String,
    val segmentIndex: Int,
    val segmentSha256: String,
    val modelId: String,
    val modelRevision: String,
    val pipelineParameters: String,
) {
    val jobId: String
        get() = sha256(
            listOf(
                sessionId,
                segmentIndex.toString(),
                segmentSha256.lowercase(),
                modelId,
                modelRevision,
                pipelineParameters,
            ).joinToString("") { value -> "${value.length}:$value" },
        )

    init {
        require(sessionId.isNotBlank())
        require(segmentIndex > 0)
        require(segmentSha256.matches(Regex("[0-9a-fA-F]{64}")))
        require(modelId.isNotBlank())
        require(modelRevision.isNotBlank())
        require(pipelineParameters.isNotBlank())
    }
}

internal data class TranscriptionJob(
    val spec: TranscriptionJobSpec,
    val state: TranscriptionJobState,
    val attemptCount: Int,
    val errorCode: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

@Serializable
internal data class TranscriptSpan(
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val text: String,
    val languageTag: String? = null,
    val confidence: Float? = null,
)

@Serializable
internal data class RecognizedSpan(
    val startOffsetMillis: Long,
    val endOffsetMillis: Long,
    val text: String,
    val languageTag: String? = null,
    val confidence: Float? = null,
)

/**
 * A range of samples from already-decoded PCM. The caller supplies speech chunks, so this core
 * remains independent of audio decoding and VAD implementations.
 */
internal data class SpeechChunk(
    val startSample: Int,
    val endSample: Int,
) {
    init {
        require(startSample >= 0)
        require(endSample > startSample)
    }
}

internal interface SpeechRecognizer {
    suspend fun transcribe(pcm: FloatArray, sampleRateHz: Int): List<RecognizedSpan>
}

/**
 * Persistence boundary implemented by the encrypted catalog repository. Checkpoint values are
 * already mapped to the original recording timeline and live only in the encrypted database.
 */
internal interface TranscriptionJobStore {
    fun enqueue(spec: TranscriptionJobSpec, nowMillis: Long): TranscriptionJob
    fun get(jobId: String): TranscriptionJob?
    fun all(): List<TranscriptionJob>
    fun tryStart(jobId: String, nowMillis: Long): Boolean
    fun checkpoints(jobId: String): Map<Int, List<TranscriptSpan>>
    fun checkpoint(
        jobId: String,
        chunkIndex: Int,
        spans: List<TranscriptSpan>,
        nowMillis: Long,
    ): Boolean
    fun complete(jobId: String, spans: List<TranscriptSpan>, nowMillis: Long): Boolean
    fun fail(jobId: String, errorCode: String, nowMillis: Long): Boolean
    fun cancel(jobId: String, nowMillis: Long): Boolean
    fun retry(jobId: String, nowMillis: Long): Boolean
    fun requeueInterrupted(jobId: String, nowMillis: Long): Boolean
}

internal enum class PipelineOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    ALREADY_RUNNING,
}

internal data class PipelineResult(
    val outcome: PipelineOutcome,
    val errorCode: String? = null,
)

internal class TranscriptionQueue(
    private val store: TranscriptionJobStore,
) {
    fun enqueue(spec: TranscriptionJobSpec, nowMillis: Long): TranscriptionJob =
        store.enqueue(spec, nowMillis)

    fun get(jobId: String): TranscriptionJob? = store.get(jobId)

    fun all(): List<TranscriptionJob> = store.all()

    fun cancel(jobId: String, nowMillis: Long): Boolean = store.cancel(jobId, nowMillis)

    fun retry(jobId: String, nowMillis: Long): Boolean = store.retry(jobId, nowMillis)

    /**
     * Call only during exclusive worker recovery after the previous process has terminated.
     * Checkpoints are retained, allowing the next pipeline run to skip finished chunks.
     */
    fun requeueInterrupted(jobId: String, nowMillis: Long): Boolean =
        store.requeueInterrupted(jobId, nowMillis)
}

internal class TranscriptionPipeline(
    private val store: TranscriptionJobStore,
    private val recognizer: SpeechRecognizer,
) {
    suspend fun process(
        jobId: String,
        timelineStartMillis: Long,
        sampleRateHz: Int,
        pcm: FloatArray,
        chunks: List<SpeechChunk>,
        nowMillis: () -> Long,
    ): PipelineResult = processInternal(
        jobId = jobId,
        timelineStartMillis = timelineStartMillis,
        sampleRateHz = sampleRateHz,
        pcm = pcm,
        chunks = chunks,
        nowMillis = nowMillis,
        startQueuedJob = true,
    )

    suspend fun processStarted(
        jobId: String,
        timelineStartMillis: Long,
        sampleRateHz: Int,
        pcm: FloatArray,
        chunks: List<SpeechChunk>,
        nowMillis: () -> Long,
    ): PipelineResult = processInternal(
        jobId = jobId,
        timelineStartMillis = timelineStartMillis,
        sampleRateHz = sampleRateHz,
        pcm = pcm,
        chunks = chunks,
        nowMillis = nowMillis,
        startQueuedJob = false,
    )

    /**
     * [timelineStartMillis] is the original recording timeline position for `pcm[0]`.
     * Recognizer offsets are relative to each supplied chunk and are mapped before checkpointing.
     */
    private suspend fun processInternal(
        jobId: String,
        timelineStartMillis: Long,
        sampleRateHz: Int,
        pcm: FloatArray,
        chunks: List<SpeechChunk>,
        nowMillis: () -> Long,
        startQueuedJob: Boolean,
    ): PipelineResult {
        require(timelineStartMillis >= 0)
        require(sampleRateHz > 0)
        validateChunks(chunks, pcm.size)

        val existing = store.get(jobId) ?: throw IllegalArgumentException("Unknown transcription job.")
        when (existing.state) {
            TranscriptionJobState.COMPLETED -> return PipelineResult(PipelineOutcome.COMPLETED)
            TranscriptionJobState.CANCELLED -> return PipelineResult(PipelineOutcome.CANCELLED)
            TranscriptionJobState.FAILED -> return PipelineResult(PipelineOutcome.FAILED, existing.errorCode)
            TranscriptionJobState.RUNNING -> if (startQueuedJob) {
                return PipelineResult(PipelineOutcome.ALREADY_RUNNING)
            }
            TranscriptionJobState.QUEUED -> if (!startQueuedJob) {
                throw IllegalStateException("The transcription job must be running before processing.")
            }
        }
        if (startQueuedJob && !store.tryStart(jobId, nowMillis())) {
            val current = store.get(jobId)
            return when (current?.state) {
                TranscriptionJobState.COMPLETED -> PipelineResult(PipelineOutcome.COMPLETED)
                TranscriptionJobState.CANCELLED -> PipelineResult(PipelineOutcome.CANCELLED)
                TranscriptionJobState.FAILED -> PipelineResult(
                    PipelineOutcome.FAILED,
                    current.errorCode,
                )
                else -> PipelineResult(PipelineOutcome.ALREADY_RUNNING)
            }
        }

        try {
            val completedChunks = store.checkpoints(jobId)
            chunks.forEachIndexed { chunkIndex, chunk ->
                currentCoroutineContext().ensureActive()
                if (store.get(jobId)?.state != TranscriptionJobState.RUNNING) {
                    return PipelineResult(PipelineOutcome.CANCELLED)
                }
                if (completedChunks.containsKey(chunkIndex)) return@forEachIndexed

                val recognized = recognizer.transcribe(
                    pcm.copyOfRange(chunk.startSample, chunk.endSample),
                    sampleRateHz,
                )
                currentCoroutineContext().ensureActive()

                val chunkStartMillis =
                    timelineStartMillis + samplesToMillis(chunk.startSample, sampleRateHz)
                val chunkDurationMillis =
                    samplesToMillis(chunk.endSample - chunk.startSample, sampleRateHz)
                val mapped = recognized.mapNotNull { span ->
                    val normalizedText = span.text.trim()
                    if (normalizedText.isEmpty()) {
                        null
                    } else {
                        require(span.startOffsetMillis >= 0)
                        require(span.endOffsetMillis > span.startOffsetMillis)
                        require(span.endOffsetMillis <= chunkDurationMillis)
                        require(span.confidence == null || span.confidence in 0f..1f)
                        TranscriptSpan(
                            startTimeMillis = chunkStartMillis + span.startOffsetMillis,
                            endTimeMillis = chunkStartMillis + span.endOffsetMillis,
                            text = normalizedText,
                            languageTag = span.languageTag?.takeIf(String::isNotBlank),
                            confidence = span.confidence,
                        )
                    }
                }
                if (!store.checkpoint(jobId, chunkIndex, mapped, nowMillis())) {
                    return PipelineResult(PipelineOutcome.CANCELLED)
                }
            }

            currentCoroutineContext().ensureActive()
            val allSpans = store.checkpoints(jobId).toSortedMap().values.flatten()
                .sortedWith(compareBy<TranscriptSpan> { it.startTimeMillis }.thenBy { it.endTimeMillis })
            return if (store.complete(jobId, allSpans, nowMillis())) {
                PipelineResult(PipelineOutcome.COMPLETED)
            } else {
                when (store.get(jobId)?.state) {
                    TranscriptionJobState.CANCELLED -> PipelineResult(PipelineOutcome.CANCELLED)
                    TranscriptionJobState.COMPLETED -> PipelineResult(PipelineOutcome.COMPLETED)
                    else -> PipelineResult(PipelineOutcome.ALREADY_RUNNING)
                }
            }
        } catch (cancelled: CancellationException) {
            store.cancel(jobId, nowMillis())
            throw cancelled
        } catch (_: Exception) {
            store.fail(jobId, RECOGNITION_FAILED, nowMillis())
            return PipelineResult(PipelineOutcome.FAILED, RECOGNITION_FAILED)
        }
    }

    private fun validateChunks(chunks: List<SpeechChunk>, sampleCount: Int) {
        var previousEnd = 0
        chunks.forEach { chunk ->
            require(chunk.endSample <= sampleCount) { "Speech chunk is outside the PCM buffer." }
            require(chunk.startSample >= previousEnd) { "Speech chunks must be ordered and non-overlapping." }
            previousEnd = chunk.endSample
        }
    }

    private fun samplesToMillis(samples: Int, sampleRateHz: Int): Long =
        samples.toLong() * 1_000L / sampleRateHz

    private companion object {
        const val RECOGNITION_FAILED = "recognition_failed"
    }
}

private fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
