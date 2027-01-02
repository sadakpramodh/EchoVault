package com.echovault.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
class AppDiagnosticLogTest {
    @Test
    fun persistsStructuredFailureWithoutExceptionMessages() {
        val directory = Files.createTempDirectory("app-diagnostics").toFile()
        val file = directory.resolve(APP_DIAGNOSTIC_LOG_FILE_NAME)
        val logger = AppDiagnosticLog(file, wallClockMillis = { 123L }, elapsedRealtimeMillis = { 45L })

        logger.record(
            component = DiagnosticComponent.TRANSCRIPTION,
            event = DiagnosticEvent.TRANSCRIPTION_WORKER_FAILED,
            failure = IllegalStateException(
                "private transcript text",
                IllegalArgumentException("secret path"),
            ).apply {
                addSuppressed(UnsupportedOperationException("suppressed private detail"))
            },
        )

        val record = AppDiagnosticLog(file).readRecent().single()
        assertEquals(123L, record.wallTimeMillis)
        assertEquals(45L, record.elapsedRealtimeMillis)
        assertEquals(DiagnosticComponent.TRANSCRIPTION, record.component)
        assertEquals(DiagnosticEvent.TRANSCRIPTION_WORKER_FAILED, record.event)
        assertEquals(
            listOf("IllegalStateException", "IllegalArgumentException", "UnsupportedOperationException"),
            record.exceptions.map { it.type },
        )
        assertTrue(record.exceptions.first().stackFrames.isNotEmpty())
        val serialized = file.readText()
        assertFalse(serialized.contains("private transcript text"))
        assertFalse(serialized.contains("secret path"))
        assertFalse(serialized.contains("suppressed private detail"))
        assertFalse(serialized.contains("message"))
    }

    @Test
    fun retainsOnlyMostRecentRecordsAndSkipsCorruptLines() {
        val directory = Files.createTempDirectory("app-diagnostics").toFile()
        val file = directory.resolve(APP_DIAGNOSTIC_LOG_FILE_NAME)
        val logger = AppDiagnosticLog(file, wallClockMillis = { 123L }, elapsedRealtimeMillis = { 45L })

        repeat(270) {
            logger.record(
                component = DiagnosticComponent.APPLICATION,
                event = DiagnosticEvent.APPLICATION_STARTED,
                severity = DiagnosticSeverity.INFO,
            )
        }
        file.writeText("{corrupt}\n${file.readText()}")

        val records = logger.readRecent()
        assertTrue(records.size in 224..256)
        assertTrue(records.all { it.event == DiagnosticEvent.APPLICATION_STARTED })
        val persisted = file.readLines()
        assertEquals(records.size + 1, persisted.size)
        assertTrue(JSONObject(persisted[persisted.lastIndex - 1]).has("schemaVersion"))
    }

    @Test
    fun concurrentWritersDoNotLoseEvents() {
        val directory = Files.createTempDirectory("app-diagnostics").toFile()
        val file = directory.resolve(APP_DIAGNOSTIC_LOG_FILE_NAME)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val writes = (0 until 24).map {
                executor.submit {
                    AppDiagnosticLog(file).record(
                        component = DiagnosticComponent.CAPTURE,
                        event = DiagnosticEvent.CAPTURE_SERVICE_STARTED,
                        severity = DiagnosticSeverity.INFO,
                    )
                }
            }
            writes.forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(24, AppDiagnosticLog(file).readRecent().size)
    }

    @Test
    fun failedPersistenceDoesNotInterruptApplicationFlow() {
        val directory = Files.createTempDirectory("app-diagnostics").toFile()
        val blockingFile = directory.resolve("not-a-directory").apply { writeText("occupied") }
        val file = blockingFile.resolve(APP_DIAGNOSTIC_LOG_FILE_NAME)

        AppDiagnosticLog(file).record(
            component = DiagnosticComponent.APPLICATION,
            event = DiagnosticEvent.APPLICATION_STARTED,
            severity = DiagnosticSeverity.INFO,
        )
    }
}
