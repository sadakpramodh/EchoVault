package com.echovault.app.settings

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

internal class ScheduledCapturePromptScheduler(context: Context) {
    private val appContext = context.applicationContext

    fun schedule() {
        val preferences = EchoVaultPreferences(appContext)
        if (!preferences.scheduledDailyPromptEnabled()) {
            cancel()
            return
        }
        val minuteOfDay = preferences.scheduledDailyPromptMinuteOfDay()
        val scheduledTime = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(scheduledTime)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val delayMillis = Duration.between(now, next).toMillis().coerceAtLeast(1)
        val request = PeriodicWorkRequestBuilder<ScheduledCapturePromptWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun cancel() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    private companion object {
        const val UNIQUE_WORK_NAME = "scheduled-daily-capture-prompt"
    }
}
