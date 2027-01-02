package com.echovault.app.insights

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalInsightsTest {
    @Test
    fun periodTotalsAndHeatmapUseLocalRecordingDatesAndTranscriptMetrics() {
        val today = LocalDate.of(2026, 1, 7)
        val yesterdayStart = today.minusDays(1).atStartOfDay(java.time.ZoneId.of("UTC"))
            .toInstant().toEpochMilli()
        val recordings = listOf(
            InsightRecording("s1", 1, yesterdayStart, "UTC", 120_000),
            InsightRecording("s1", 2, today.atTime(13, 0).atZone(java.time.ZoneId.of("UTC"))
                .toInstant().toEpochMilli(), "UTC", 60_000),
        )
        val transcripts = listOf(
            InsightTranscript("s1", 1, yesterdayStart, "నమస్కారం hello", 30_000),
        )

        val activity = aggregateLocalActivity(recordings, transcripts)
        val summary = summarizePeriod(activity, InsightPeriod.WEEK, today)

        assertEquals(180_000, summary.recordedMillis)
        assertEquals(30_000, summary.speechMillis)
        assertEquals(2, summary.wordCount)
        assertEquals(2, summary.activeDays)
        assertEquals(60_000L, summary.heatmap[3 to 13])
    }

    @Test
    fun extractiveDiaryOnlyUsesTranscriptsFromTheRequestedLocalDay() {
        val today = LocalDate.of(2026, 1, 7)
        val todayStart = today.atStartOfDay(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli()
        val yesterdayStart = today.minusDays(1).atStartOfDay(java.time.ZoneId.of("UTC"))
            .toInstant().toEpochMilli()
        val recordings = listOf(
            InsightRecording("today", 1, todayStart, "UTC", 10_000),
            InsightRecording("yesterday", 1, yesterdayStart, "UTC", 10_000),
        )
        val transcripts = listOf(
            InsightTranscript("today", 1, todayStart, "A sufficiently long sentence for today's diary.", 1_000),
            InsightTranscript("yesterday", 1, yesterdayStart, "A different sentence from yesterday's notes.", 1_000),
        )

        assertEquals(
            listOf("A sufficiently long sentence for today's diary."),
            extractiveDiarySummary(today, recordings, transcripts),
        )
    }
}
