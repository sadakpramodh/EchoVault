package com.echovault.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranscriptTimelineTest {
    @Test
    fun mapsOriginalTimelineSpanToSegmentSeekPosition() {
        val span = TranscriptSpan(12_345, 12_900, "hello")

        assertEquals(345L, span.seekPositionMillis(12_000, 5_000))
        assertNull(span.seekPositionMillis(13_000, 5_000))
        assertNull(span.seekPositionMillis(12_000, 345))
    }

    @Test
    fun findsTheSpanActiveAtPlaybackPositionAndRespectsEndBoundary() {
        val spans = listOf(
            TranscriptSpan(12_345, 12_900, "hello"),
            TranscriptSpan(13_100, 13_500, "world"),
        )

        assertEquals("hello", activeTranscriptSpan(spans, 12_000, 500)?.text)
        assertNull(activeTranscriptSpan(spans, 12_000, 900))
        assertEquals("world", activeTranscriptSpan(spans, 12_000, 1_200)?.text)
    }
}
