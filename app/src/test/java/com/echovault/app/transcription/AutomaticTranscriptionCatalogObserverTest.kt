package com.echovault.app.transcription

import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.SegmentFileState
import org.junit.Assert.assertEquals
import org.junit.Test

class AutomaticTranscriptionCatalogObserverTest {
    @Test
    fun throwingQueueDispatchCannotChangeDurableFinalizedSegment() {
        val segment = finalizedSegment()
        val failures = mutableListOf<Exception>()
        val observer = AutomaticTranscriptionCatalogObserver(
            currentMode = { AutoTranscribeMode.ANYTIME },
            enabledSinceMillis = { 100L },
            preferredModel = { model(importedAtMillis = 100L) },
            finalizedSegmentsAfter = { listOf(segment) },
            enqueue = { _, _, _ -> throw IllegalStateException("synthetic queue failure") },
            onFailure = failures::add,
        )

        observer.scanOnce()

        assertEquals(SegmentFileState.FINALIZED, segment.state)
        assertEquals(1, failures.size)
    }

    @Test
    fun onlySegmentsFinalizedAfterAutoModeAndModelImportAreDispatched() {
        val segment = finalizedSegment(startWallTimeMillis = 50L, durationMillis = 20L)
        var dispatchCount = 0
        val observer = AutomaticTranscriptionCatalogObserver(
            currentMode = { AutoTranscribeMode.WHILE_CHARGING },
            enabledSinceMillis = { 60L },
            preferredModel = { model(importedAtMillis = 80L) },
            finalizedSegmentsAfter = { listOf(segment) },
            enqueue = { _, _, _ -> dispatchCount++ },
            onFailure = { throw AssertionError("No failure expected.") },
        )

        observer.scanOnce()

        assertEquals(0, dispatchCount)
    }

    @Test
    fun observerContainsFailureReporterExceptions() {
        val observer = AutomaticTranscriptionCatalogObserver(
            currentMode = { throw IllegalStateException("preference read failed") },
            enabledSinceMillis = { null },
            preferredModel = { null },
            finalizedSegmentsAfter = { emptyList() },
            enqueue = { _, _, _ -> throw AssertionError("Dispatch must not run.") },
            onFailure = { throw IllegalStateException("logger failed") },
        )

        observer.scanOnce()
    }

    private fun finalizedSegment(
        startWallTimeMillis: Long = 100L,
        durationMillis: Long = 1L,
    ) = AudioSegmentEntity(
        sessionId = "session-1",
        segmentIndex = 1,
        audioFileRelativePath = "session-1/segment-000001.aac.ev",
        sidecarRelativePath = "session-1/segment-000001.json.ev",
        startWallTimeMillis = startWallTimeMillis,
        startElapsedRealtimeNanos = 1L,
        timeZoneId = "UTC",
        sampleCount = 16_000L,
        sampleRateHz = 16_000,
        durationMillis = durationMillis,
        byteCount = 100L,
        sha256 = "a".repeat(64),
        state = SegmentFileState.FINALIZED,
    )

    private fun model(importedAtMillis: Long) = InstalledModelRecord(
        modelId = "test-model",
        displayName = "Test model",
        adapter = ModelAdapterType.SHERPA_WHISPER,
        languageTags = listOf("en"),
        licenseId = "MIT",
        licenseUrl = "https://example.com/license",
        sourcePageUrl = "https://example.com/model",
        modelRevision = "b".repeat(64),
        importedAtMillis = importedAtMillis,
        files = emptyList(),
    )
}
