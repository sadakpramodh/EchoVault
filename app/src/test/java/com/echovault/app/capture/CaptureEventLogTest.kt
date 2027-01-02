package com.echovault.app.capture

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CaptureEventLogTest {
    @Test
    fun eventsPersistWithoutFreeformContentAndKeepOnlyRecentRecords() {
        val directory = Files.createTempDirectory("capture-events").toFile()
        val file = directory.resolve("capture-events.jsonl")
        val log = CaptureEventLog(file, wallClockMillis = { 123L }, elapsedRealtimeMillis = { 45L })

        log.append(CaptureEventType.STARTED, CaptureEventReason.USER_ACTION)
        log.append(CaptureEventType.GAP, CaptureEventReason.AUDIO_STALL)
        val initialRecords = CaptureEventLog(file).readRecent()
        assertEquals(listOf(CaptureEventType.STARTED, CaptureEventType.GAP), initialRecords.map { it.type })
        assertEquals(CaptureEventReason.AUDIO_STALL, initialRecords.last().reason)
        repeat(140) { log.append(CaptureEventType.FAILED, CaptureEventReason.UNKNOWN_FAILURE) }

        val records = CaptureEventLog(file).readRecent()
        assertEquals(128, records.size)
        assertEquals(CaptureEventType.FAILED, records.last().type)

        val serialized = file.readText()
        assertFalse(serialized.contains("transcript"))
        assertFalse(serialized.contains("\"audio\":"))
        assertFalse(serialized.contains("sessionId"))
        assertEquals(123L, JSONObject(serialized.lineSequence().first()).getLong("wallTimeMillis"))
    }
}
