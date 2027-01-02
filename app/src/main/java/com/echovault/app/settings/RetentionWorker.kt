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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.DiagnosticSeverity
import com.echovault.app.recordAppDiagnostic
import com.echovault.app.MainActivity
import com.echovault.app.R
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.storage.RecordingCatalogRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RetentionWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val preferences = EchoVaultPreferences(applicationContext)
            val retentionDays = preferences.retentionDays() ?: return@withContext Result.success()
            val crypto = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
                .unlockWithDeviceKey() ?: run {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.SCHEDULER,
                        DiagnosticEvent.RETENTION_WORK_RETRY_KEY_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
            val repository = RecordingCatalogRepository(applicationContext, crypto).also {
                it.initialize()
            }
            val now = System.currentTimeMillis().coerceAtLeast(0)
            val sessions = repository.sessions()
            val reminderActions = sessions.filter { session ->
                retentionAction(
                    session = session,
                    retentionDays = retentionDays,
                    nowMillis = now,
                    reminderAtMillis = preferences.retentionReminderAtMillis(session.sessionId),
                    reminderEnabled = preferences.deletionReminderEnabled(),
                ) == RetentionAction.REMIND
            }
            if (reminderActions.isNotEmpty() && !notificationsAvailable()) {
                recordAppDiagnostic(
                    applicationContext,
                    DiagnosticComponent.SCHEDULER,
                    DiagnosticEvent.RETENTION_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
                    DiagnosticSeverity.WARNING,
                )
                return@withContext Result.retry()
            }
            if (reminderActions.isNotEmpty()) ensureNotificationChannel()
            reminderActions.forEach { session ->
                if (isStopped) return@withContext Result.retry()
                if (!postDeletionReminder(session.sessionId)) {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.SCHEDULER,
                        DiagnosticEvent.RETENTION_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
                preferences.markRetentionReminderSent(session.sessionId, now)
            }

            sessions.forEach { session ->
                if (isStopped) return@withContext Result.retry()
                when (
                    retentionAction(
                        session = session,
                        retentionDays = retentionDays,
                        nowMillis = now,
                        reminderAtMillis = preferences.retentionReminderAtMillis(session.sessionId),
                        reminderEnabled = preferences.deletionReminderEnabled(),
                    )
                ) {
                    RetentionAction.DELETE -> {
                        repository.deleteRecordingSession(session.sessionId)
                        preferences.clearRetentionReminder(session.sessionId)
                    }
                    RetentionAction.KEEP, RetentionAction.REMIND -> Unit
                }
            }
            Result.success()
        } catch (exception: Exception) {
            recordAppDiagnostic(
                applicationContext,
                DiagnosticComponent.SCHEDULER,
                DiagnosticEvent.RETENTION_WORK_FAILED,
                failure = exception,
            )
            Log.e(TAG, "Recording retention maintenance failed: ${exception.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun notificationsAvailable(): Boolean {
        if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = applicationContext.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(CHANNEL_ID)
            if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Recording retention",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Reminders before recordings reach their retention limit"
            setShowBadge(false)
        }
        applicationContext.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    private fun postDeletionReminder(sessionId: String): Boolean {
        if (!notificationsAvailable()) return false
        val openApp = PendingIntent.getActivity(
            applicationContext,
            sessionId.hashCode(),
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Recording reaches retention limit soon")
            .setContentText("Open EchoVault to review your storage settings.")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        NotificationManagerCompat.from(applicationContext)
            .notify("$NOTIFICATION_TAG$sessionId", sessionId.hashCode(), notification)
        return true
    }

    private companion object {
        const val TAG = "EchoVaultRetention"
        const val CHANNEL_ID = "recording-retention"
        const val NOTIFICATION_TAG = "retention:"
        const val KEYSET_PATH = "keys/recording-keyset.json"
    }
}
