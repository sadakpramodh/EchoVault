package com.echovault.app.transcription

internal fun TranscriptSpan.seekPositionMillis(
    segmentTimelineStartMillis: Long,
    segmentDurationMillis: Long,
): Long? {
    if (segmentTimelineStartMillis < 0 || segmentDurationMillis <= 0) return null
    val position = startTimeMillis - segmentTimelineStartMillis
    return position.takeIf { it in 0 until segmentDurationMillis }
}

internal fun activeTranscriptSpan(
    spans: List<TranscriptSpan>,
    segmentTimelineStartMillis: Long,
    playbackPositionMillis: Long,
): TranscriptSpan? {
    if (segmentTimelineStartMillis < 0 || playbackPositionMillis < 0) return null
    val timelinePosition = segmentTimelineStartMillis + playbackPositionMillis
    return spans.firstOrNull {
        timelinePosition >= it.startTimeMillis && timelinePosition < it.endTimeMillis
    }
}
