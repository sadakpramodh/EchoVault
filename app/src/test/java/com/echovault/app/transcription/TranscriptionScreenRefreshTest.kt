package com.echovault.app.transcription

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionScreenRefreshTest {
    private val spec = TranscriptionJobSpec(
        sessionId = "session",
        segmentIndex = 4,
        segmentSha256 = "a".repeat(64),
        modelId = "indicconformer-te",
        modelRevision = "imported",
        pipelineParameters = DEFAULT_PIPELINE_PARAMETERS,
    )

    @Test
    fun transcriptListRefreshesForNewCompletionAndACompletedRetry() {
        val running = job(TranscriptionJobState.RUNNING, updatedAtMillis = 2_000)
        assertFalse(hasNewlyCompletedTranscription(emptyMap(), listOf(running)))

        val completed = job(TranscriptionJobState.COMPLETED, updatedAtMillis = 3_000)
        assertTrue(hasNewlyCompletedTranscription(emptyMap(), listOf(completed)))
        val firstCompletion = completedTranscriptJobVersions(listOf(completed))
        assertFalse(hasNewlyCompletedTranscription(firstCompletion, listOf(completed)))

        val retried = job(TranscriptionJobState.RUNNING, updatedAtMillis = 4_000)
        val completedAgain = job(TranscriptionJobState.COMPLETED, updatedAtMillis = 5_000)
        assertTrue(
            hasNewlyCompletedTranscription(
                completedTranscriptJobVersions(listOf(retried)),
                listOf(completedAgain),
            ),
        )
    }

    private fun job(
        state: TranscriptionJobState,
        updatedAtMillis: Long,
    ) = TranscriptionJob(
        spec = spec,
        state = state,
        attemptCount = 1,
        errorCode = null,
        createdAtMillis = 1_000,
        updatedAtMillis = updatedAtMillis,
    )
}
