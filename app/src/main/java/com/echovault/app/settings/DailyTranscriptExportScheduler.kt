package com.echovault.app.settings

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

internal class DailyTranscriptExportScheduler(context: Context) {
    private val appContext = context.applicationContext

    fun schedule() {
        val request = PeriodicWorkRequestBuilder<DailyTranscriptExportWorker>(24, TimeUnit.HOURS).build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancel() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "daily-transcript-export"
    }
}
