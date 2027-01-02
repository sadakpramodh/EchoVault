package com.echovault.app.transcription

import androidx.room.Room
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.RecordingCatalogDatabase
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.RecordingSessionEntity
import com.echovault.app.storage.SegmentFileState
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TranscriptionPipelineTest {
    private lateinit var database: RecordingCatalogDatabase
    private lateinit var repository: RecordingCatalogRepository
    private lateinit var queue: TranscriptionQueue
    private lateinit var spec: TranscriptionJobSpec

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RecordingCatalogRepository(context, databaseOverride = database)
        queue = TranscriptionQueue(repository)

        val sessionId = UUID.randomUUID().toString()
        database.catalogDao().upsertSession(
            RecordingSessionEntity(
                sessionId = sessionId,
                startedWallTimeMillis = 1_735_000_000_000L,
                startedElapsedRealtimeNanos = 10_000_000_000L,
                timeZoneId = "UTC",
                state = PersistedSessionState.STOPPED,
                endedWallTimeMillis = 1_735_000_001_000L,
            ),
        )
        database.catalogDao().upsertSegment(
            AudioSegmentEntity(
                sessionId = sessionId,
                segmentIndex = 1,
                audioFileRelativePath = "$sessionId/segment-000001.aac",
                sidecarRelativePath = "$sessionId/segment-000001.json",
                startWallTimeMillis = 1_735_000_000_000L,
                startElapsedRealtimeNanos = 10_000_000_000L,
                timeZoneId = "UTC",
                sampleCount = 500,
                sampleRateHz = 1_000,
                durationMillis = 500,
                byteCount = 64,
                sha256 = SEGMENT_SHA256,
                state = SegmentFileState.FINALIZED,
            ),
        )
        spec = TranscriptionJobSpec(
            sessionId = sessionId,
            segmentIndex = 1,
            segmentSha256 = SEGMENT_SHA256,
            modelId = "test-model",
            modelRevision = "test-revision",
            pipelineParameters = "test-pipeline-v1;sampleRate=1000",
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun enqueueIsIdempotentButChangingModelCreatesASeparateJob() {
        val first = queue.enqueue(spec, 100)
        val duplicate = queue.enqueue(spec, 200)
        val otherModel = queue.enqueue(spec.copy(modelId = "another-test-model"), 300)

        assertEquals(first, duplicate)
        assertNotEquals(first.spec.jobId, otherModel.spec.jobId)
        assertEquals(2, queue.all().size)
        assertEquals(100, duplicate.createdAtMillis)
    }

    @Test
    fun multipleRecordingsRemainIndependentlyQueued() {
        database.catalogDao().upsertSegment(
            AudioSegmentEntity(
                sessionId = spec.sessionId,
                segmentIndex = 2,
                audioFileRelativePath = "${spec.sessionId}/segment-000002.aac",
                sidecarRelativePath = "${spec.sessionId}/segment-000002.json",
                startWallTimeMillis = 1_735_000_000_500L,
                startElapsedRealtimeNanos = 10_500_000_000L,
                timeZoneId = "UTC",
                sampleCount = 500,
                sampleRateHz = 1_000,
                durationMillis = 500,
                byteCount = 64,
                sha256 = "b".repeat(64),
                state = SegmentFileState.FINALIZED,
            ),
        )

        val first = queue.enqueue(spec, 100)
        val second = queue.enqueue(
            spec.copy(segmentIndex = 2, segmentSha256 = "b".repeat(64)),
            100,
        )

        assertNotEquals(first.spec.jobId, second.spec.jobId)
        assertEquals(
            setOf(first.spec.jobId, second.spec.jobId),
            queue.all().map { it.spec.jobId }.toSet(),
        )
        assertTrue(queue.all().all { it.state == TranscriptionJobState.QUEUED })
    }

    @Test
    fun failedJobResumesAtFirstUncheckpointedChunkAndPreservesTimelineGaps() = runBlocking {
        val queued = queue.enqueue(spec, 1_000)
        val recognizer = FakeRecognizer(failOnCallOnce = 3)
        val pipeline = TranscriptionPipeline(repository, recognizer)
        val chunks = listOf(
            SpeechChunk(0, 100),
            SpeechChunk(200, 300),
            SpeechChunk(400, 500),
        )

        val failed = pipeline.process(
            jobId = queued.spec.jobId,
            timelineStartMillis = 50_000,
            sampleRateHz = 1_000,
            pcm = FloatArray(500),
            chunks = chunks,
            nowMillis = { 2_000 },
        )
        assertEquals(PipelineOutcome.FAILED, failed.outcome)
        assertEquals(setOf(0, 1), repository.checkpoints(queued.spec.jobId).keys)
        assertEquals(TranscriptionJobState.FAILED, queue.get(queued.spec.jobId)?.state)

        assertTrue(queue.retry(queued.spec.jobId, 3_000))
        val resumed = pipeline.process(
            jobId = queued.spec.jobId,
            timelineStartMillis = 50_000,
            sampleRateHz = 1_000,
            pcm = FloatArray(500),
            chunks = chunks,
            nowMillis = { 4_000 },
        )

        assertEquals(PipelineOutcome.COMPLETED, resumed.outcome)
        assertEquals(4, recognizer.calls)
        assertEquals(TranscriptionJobState.COMPLETED, queue.get(queued.spec.jobId)?.state)
        val transcript = repository.transcript(spec.sessionId, 1)
        assertEquals("chunk-1 chunk-2 chunk-3", transcript?.text)
        val transcriptSegments = repository.transcriptSegments(requireNotNull(transcript).transcriptId)
        assertEquals(listOf(50_010L, 50_210L, 50_410L), transcriptSegments.map { it.startTimeMillis })
        assertEquals(listOf(50_020L, 50_220L, 50_420L), transcriptSegments.map { it.endTimeMillis })
    }

    @Test
    fun cancellationKeepsCompletedChunksAndCanBeRetried() = runBlocking {
        val job = queue.enqueue(spec, 1_000)
        val recognizer = FakeRecognizer(cancelOnCallOnce = 2)
        val pipeline = TranscriptionPipeline(repository, recognizer)
        val chunks = listOf(SpeechChunk(0, 100), SpeechChunk(200, 300))

        try {
            pipeline.process(
                jobId = job.spec.jobId,
                timelineStartMillis = 10_000,
                sampleRateHz = 1_000,
                pcm = FloatArray(300),
                chunks = chunks,
                nowMillis = { 2_000 },
            )
            throw AssertionError("Expected the cancelled recognizer to stop the pipeline.")
        } catch (_: CancellationException) {
            // A worker stop is observable to the caller and leaves job recovery to WorkManager.
        }

        assertEquals(TranscriptionJobState.RUNNING, queue.get(job.spec.jobId)?.state)
        assertEquals(setOf(0), repository.checkpoints(job.spec.jobId).keys)
        assertTrue(queue.requeueInterrupted(job.spec.jobId, 3_000))

        val retried = pipeline.process(
            jobId = job.spec.jobId,
            timelineStartMillis = 10_000,
            sampleRateHz = 1_000,
            pcm = FloatArray(300),
            chunks = chunks,
            nowMillis = { 4_000 },
        )
        assertEquals(PipelineOutcome.COMPLETED, retried.outcome)
        assertEquals(3, recognizer.calls)
        assertFalse(repository.checkpoints(job.spec.jobId).isEmpty())
    }

    @Test
    fun queueCancelStopsAtChunkBoundaryAndRetryResumes() = runBlocking {
        val job = queue.enqueue(spec, 1_000)
        val recognizer = QueueCancellingRecognizer(queue, job.spec.jobId)
        val pipeline = TranscriptionPipeline(repository, recognizer)
        val chunks = listOf(SpeechChunk(0, 100), SpeechChunk(200, 300))

        val cancelled = pipeline.process(
            jobId = job.spec.jobId,
            timelineStartMillis = 10_000,
            sampleRateHz = 1_000,
            pcm = FloatArray(300),
            chunks = chunks,
            nowMillis = { 2_000 },
        )
        assertEquals(PipelineOutcome.CANCELLED, cancelled.outcome)
        assertEquals(setOf(0), repository.checkpoints(job.spec.jobId).keys)
        assertEquals(TranscriptionJobState.CANCELLED, queue.get(job.spec.jobId)?.state)

        assertTrue(queue.retry(job.spec.jobId, 3_000))
        val resumed = pipeline.process(
            jobId = job.spec.jobId,
            timelineStartMillis = 10_000,
            sampleRateHz = 1_000,
            pcm = FloatArray(300),
            chunks = chunks,
            nowMillis = { 4_000 },
        )
        assertEquals(PipelineOutcome.COMPLETED, resumed.outcome)
        assertEquals(3, recognizer.calls)
    }

    @Test
    fun interruptedRunningJobCanBeRequeuedWithoutDiscardingCheckpoints() {
        val job = queue.enqueue(spec, 1_000)
        assertTrue(repository.tryStart(job.spec.jobId, 1_100))
        assertTrue(
            repository.checkpoint(
                job.spec.jobId,
                chunkIndex = 0,
                spans = listOf(TranscriptSpan(100, 120, "saved chunk")),
                nowMillis = 1_200,
            ),
        )

        assertTrue(queue.requeueInterrupted(job.spec.jobId, 2_000))
        assertEquals(TranscriptionJobState.QUEUED, queue.get(job.spec.jobId)?.state)
        assertEquals("saved chunk", repository.checkpoints(job.spec.jobId).getValue(0).single().text)
        assertEquals(1, queue.get(job.spec.jobId)?.attemptCount)
    }

    private class FakeRecognizer(
        private val failOnCallOnce: Int? = null,
        private val cancelOnCallOnce: Int? = null,
    ) : SpeechRecognizer {
        var calls = 0
            private set
        private var completedRecognitions = 0
        private var failureUsed = false
        private var cancellationUsed = false

        override suspend fun transcribe(pcm: FloatArray, sampleRateHz: Int): List<RecognizedSpan> {
            calls += 1
            if (calls == failOnCallOnce && !failureUsed) {
                failureUsed = true
                throw IllegalStateException("synthetic recognizer failure")
            }
            if (calls == cancelOnCallOnce && !cancellationUsed) {
                cancellationUsed = true
                throw CancellationException("synthetic cancellation")
            }
            completedRecognitions += 1
            return listOf(
                RecognizedSpan(
                    startOffsetMillis = 10,
                    endOffsetMillis = 20,
                    text = " chunk-$completedRecognitions ",
                    languageTag = "en",
                    confidence = 0.9f,
                ),
            )
        }
    }

    private class QueueCancellingRecognizer(
        private val queue: TranscriptionQueue,
        private val jobId: String,
    ) : SpeechRecognizer {
        var calls = 0
            private set
        private var cancellationRequested = false

        override suspend fun transcribe(pcm: FloatArray, sampleRateHz: Int): List<RecognizedSpan> {
            calls += 1
            if (calls == 2 && !cancellationRequested) {
                cancellationRequested = true
                check(queue.cancel(jobId, 2_500))
            }
            return listOf(RecognizedSpan(10, 20, "phrase-$calls"))
        }
    }

    private companion object {
        val SEGMENT_SHA256 = "a".repeat(64)
    }
}
