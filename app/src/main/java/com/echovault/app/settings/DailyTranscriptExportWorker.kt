package com.echovault.app.settings

import android.content.Context
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.DiagnosticSeverity
import com.echovault.app.recordAppDiagnostic
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.TranscriptEntity
import com.echovault.app.transcription.TeluguRomanizer
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class DailyTranscriptExportWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val preferences = EchoVaultPreferences(applicationContext)
            if (!preferences.dailyTranscriptExportEnabled()) return@withContext Result.success()
            val folderUri = preferences.dailyTranscriptExportFolder()
                ?: run {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.EXPORT,
                        DiagnosticEvent.DAILY_EXPORT_WORK_RETRY_DESTINATION_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
            val root = DocumentFile.fromTreeUri(applicationContext, folderUri)
                ?: run {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.EXPORT,
                        DiagnosticEvent.DAILY_EXPORT_WORK_RETRY_DESTINATION_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
            if (!root.isDirectory) {
                recordAppDiagnostic(
                    applicationContext,
                    DiagnosticComponent.EXPORT,
                    DiagnosticEvent.DAILY_EXPORT_WORK_RETRY_DESTINATION_UNAVAILABLE,
                    DiagnosticSeverity.WARNING,
                )
                return@withContext Result.retry()
            }
            val crypto = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
                .unlockWithDeviceKey() ?: run {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.EXPORT,
                        DiagnosticEvent.DAILY_EXPORT_WORK_RETRY_KEY_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
            val repository = RecordingCatalogRepository(applicationContext, crypto).also {
                it.initialize()
            }
            val today = LocalDate.now()
            val endDate = today.minusDays(1)
            val enabledSinceMillis = preferences.dailyTranscriptExportEnabledSinceMillis()
                ?: System.currentTimeMillis().coerceAtLeast(0)
            val zone = ZoneId.systemDefault()
            val enabledSinceDate = Instant.ofEpochMilli(enabledSinceMillis).atZone(zone).toLocalDate()
            var exportDate = preferences.lastDailyTranscriptExportDate()
                ?.let(LocalDate::parse)
                ?.plusDays(1)
                ?.coerceAtLeast(enabledSinceDate)
                ?: enabledSinceDate
            while (!exportDate.isAfter(endDate)) {
                if (isStopped) return@withContext Result.retry()
                val start = exportDate.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = exportDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val eligibleStart = if (exportDate == enabledSinceDate) {
                    maxOf(start, enabledSinceMillis)
                } else {
                    start
                }
                val transcripts = repository.transcripts()
                    .filter { it.createdWallTimeMillis in eligibleStart until end }
                    .sortedBy(TranscriptEntity::createdWallTimeMillis)
                if (transcripts.isNotEmpty()) {
                    writeDailyExport(root, exportDate, transcripts)
                }
                preferences.setLastDailyTranscriptExportDate(exportDate.toString())
                exportDate = exportDate.plusDays(1)
            }
            Result.success()
        } catch (exception: Exception) {
            recordAppDiagnostic(
                applicationContext,
                DiagnosticComponent.EXPORT,
                DiagnosticEvent.DAILY_EXPORT_WORK_FAILED,
                failure = exception,
            )
            Log.e(TAG, "Daily transcript export failed: ${exception.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun writeDailyExport(
        root: DocumentFile,
        date: LocalDate,
        transcripts: List<TranscriptEntity>,
    ) {
        val name = "EchoVault-transcripts-$date.txt"
        val existing = root.findFile(name)?.takeIf(DocumentFile::isFile)
        val document = existing ?: root.createFile(TEXT_MIME_TYPE, name)
            ?: throw IOException("Unable to create the daily transcript export.")
        try {
            val output = applicationContext.contentResolver.openOutputStream(document.uri, "wt")
                ?: throw IOException("Unable to open the daily transcript export.")
            output.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.appendLine("EchoVault transcripts · $date")
                writer.appendLine("Plaintext export created by your opt-in daily export setting.")
                writer.appendLine()
                transcripts.forEachIndexed { index, transcript ->
                    val romanized = TeluguRomanizer.transliterate(transcript.text)
                    writer.appendLine("Transcript ${index + 1}")
                    writer.appendLine("Model: ${transcript.modelId} (${transcript.modelRevision})")
                    writer.appendLine(transcript.text)
                    if (romanized != transcript.text) {
                        writer.appendLine()
                        writer.appendLine("Romanized:")
                        writer.appendLine(romanized)
                    }
                    writer.appendLine()
                }
            }
        } catch (exception: Exception) {
            if (existing == null) document.delete()
            throw exception
        }
    }

    private companion object {
        const val TAG = "EchoVaultTranscriptExport"
        const val KEYSET_PATH = "keys/recording-keyset.json"
        const val TEXT_MIME_TYPE = "text/plain"
    }
}

private fun LocalDate.coerceAtLeast(minimum: LocalDate): LocalDate =
    if (isBefore(minimum)) minimum else this
