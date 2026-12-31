package com.echovault.app.insights

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal enum class InsightPeriod(val label: String) {
    DAY("Day"),
    WEEK("Week"),
    MONTH("Month"),
    THREE_MONTHS("3M"),
    SIX_MONTHS("6M"),
    YEAR("Year"),
}

internal data class InsightRecording(
    val sessionId: String,
    val segmentIndex: Int,
    val startWallTimeMillis: Long,
    val timeZoneId: String,
    val durationMillis: Long,
)

internal data class InsightTranscript(
    val sessionId: String,
    val segmentIndex: Int,
    val createdWallTimeMillis: Long,
    val text: String,
    val speechDurationMillis: Long,
)

internal data class DailyActivity(
    val date: LocalDate,
    val hourOfDay: Int,
    val recordedMillis: Long,
    val speechMillis: Long,
    val wordCount: Int,
)

internal data class PeriodSummary(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val recordedMillis: Long,
    val speechMillis: Long,
    val wordCount: Int,
    val activeDays: Int,
    val previousRecordedMillis: Long,
    val heatmap: Map<Pair<Int, Int>, Long>,
    val weekdayRecordedMillis: Map<DayOfWeek, Long>,
)

internal fun aggregateLocalActivity(
    recordings: List<InsightRecording>,
    transcripts: List<InsightTranscript>,
): List<DailyActivity> {
    val transcriptByRecording = transcripts.associateBy { it.sessionId to it.segmentIndex }
    return recordings.map { recording ->
        val localStart = Instant.ofEpochMilli(recording.startWallTimeMillis)
            .atZone(ZoneId.of(recording.timeZoneId))
        val transcript = transcriptByRecording[recording.sessionId to recording.segmentIndex]
        DailyActivity(
            date = localStart.toLocalDate(),
            hourOfDay = localStart.hour,
            recordedMillis = recording.durationMillis.coerceAtLeast(0),
            speechMillis = transcript?.speechDurationMillis?.coerceAtLeast(0) ?: 0,
            wordCount = transcript?.text?.countWords() ?: 0,
        )
    }
}

internal fun summarizePeriod(
    activity: List<DailyActivity>,
    period: InsightPeriod,
    today: LocalDate,
): PeriodSummary {
    val endDate = today
    val startDate = when (period) {
        InsightPeriod.DAY -> today
        InsightPeriod.WEEK -> today.minusDays(6)
        InsightPeriod.MONTH -> today.withDayOfMonth(1)
        InsightPeriod.THREE_MONTHS -> today.withDayOfMonth(1).minusMonths(2)
        InsightPeriod.SIX_MONTHS -> today.withDayOfMonth(1).minusMonths(5)
        InsightPeriod.YEAR -> today.withDayOfYear(1)
    }
    val previousStart = when (period) {
        InsightPeriod.DAY -> startDate.minusDays(1)
        InsightPeriod.WEEK -> startDate.minusDays(7)
        InsightPeriod.MONTH -> startDate.minusMonths(1)
        InsightPeriod.THREE_MONTHS -> startDate.minusMonths(3)
        InsightPeriod.SIX_MONTHS -> startDate.minusMonths(6)
        InsightPeriod.YEAR -> startDate.minusYears(1)
    }
    val previousEnd = previousStart.plusDays(ChronoUnit.DAYS.between(startDate, endDate))
    val current = activity.filter { it.date in startDate..endDate }
    val previous = activity.filter { it.date in previousStart..previousEnd }
    val heatmap = current.groupBy { it.date.dayOfWeek.value % 7 to it.hourOfDay }
        .mapValues { (_, entries) -> entries.sumOf(DailyActivity::recordedMillis) }
    val weekdayTotals = current.groupBy { it.date.dayOfWeek }
        .mapValues { (_, entries) -> entries.sumOf(DailyActivity::recordedMillis) }
    return PeriodSummary(
        startDate = startDate,
        endDate = endDate,
        recordedMillis = current.sumOf(DailyActivity::recordedMillis),
        speechMillis = current.sumOf(DailyActivity::speechMillis),
        wordCount = current.sumOf(DailyActivity::wordCount),
        activeDays = current.map(DailyActivity::date).toSet().size,
        previousRecordedMillis = previous.sumOf(DailyActivity::recordedMillis),
        heatmap = heatmap,
        weekdayRecordedMillis = weekdayTotals,
    )
}

internal fun extractiveDiarySummary(
    date: LocalDate,
    recordings: List<InsightRecording>,
    transcripts: List<InsightTranscript>,
): List<String> {
    val keys = recordings.filter { recording ->
        Instant.ofEpochMilli(recording.startWallTimeMillis)
            .atZone(ZoneId.of(recording.timeZoneId))
            .toLocalDate() == date
    }.map { it.sessionId to it.segmentIndex }.toSet()
    return transcripts.asSequence()
        .filter { (it.sessionId to it.segmentIndex) in keys }
        .flatMap { it.text.split(Regex("(?<=[.!?।])\\s+")).asSequence() }
        .map(String::trim)
        .filter { it.length >= 24 }
        .sortedByDescending(String::length)
        .take(MAX_SUMMARY_LINES)
        .toList()
}

internal fun String.countWords(): Int =
    WORD_PATTERN.findAll(this).count()

private val WORD_PATTERN = Regex("[\\p{L}\\p{M}\\p{N}]+")
private const val MAX_SUMMARY_LINES = 3
