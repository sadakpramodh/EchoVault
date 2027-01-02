package com.echovault.app.settings

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.echovault.app.MainActivity
import com.echovault.app.R
import com.echovault.app.capture.CaptureService

internal class ScheduledCapturePromptWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        val preferences = EchoVaultPreferences(applicationContext)
        if (!preferences.scheduledDailyPromptEnabled()) return Result.success()
        if (!notificationsAvailable()) return Result.retry()
        ensureNotificationChannel()
        return if (postPrompt()) Result.success() else Result.retry()
    }

    private fun notificationsAvailable(): Boolean {
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Scheduled recording prompts",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Daily reminders that let you choose when to start recording"
                    setShowBadge(false)
                },
            )
    }

    @SuppressLint("MissingPermission")
    private fun postPrompt(): Boolean {
        if (!notificationsAvailable()) return false
        val openApp = PendingIntent.getActivity(
            applicationContext,
            REQUEST_OPEN,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val startRecording = PendingIntent.getService(
            applicationContext,
            REQUEST_START,
            Intent(applicationContext, CaptureService::class.java)
                .setAction(CaptureService.ACTION_START),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Your recording reminder")
            .setContentText("Tap Start only when you're ready. EchoVault never starts on a schedule.")
            .setContentIntent(openApp)
            .addAction(R.drawable.ic_launcher_foreground, "Start recording now", startRecording)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        return true
    }

    private companion object {
        const val CHANNEL_ID = "scheduled-capture-prompts"
        const val NOTIFICATION_ID = 8042
        const val REQUEST_OPEN = 8043
        const val REQUEST_START = 8044
    }
}
