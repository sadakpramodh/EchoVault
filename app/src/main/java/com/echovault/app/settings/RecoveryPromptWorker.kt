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
import com.echovault.app.storage.PersistedSessionState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RecoveryPromptWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (!EchoVaultPreferences(applicationContext).resumeAfterRestartEnabled()) {
                return@withContext Result.success()
            }
            val crypto = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
                .unlockWithDeviceKey() ?: run {
                    recordAppDiagnostic(
                        applicationContext,
                        DiagnosticComponent.SCHEDULER,
                        DiagnosticEvent.RECOVERY_PROMPT_WORK_RETRY_KEY_UNAVAILABLE,
                        DiagnosticSeverity.WARNING,
                    )
                    return@withContext Result.retry()
                }
            val repository = RecordingCatalogRepository(applicationContext, crypto).also {
                it.initialize()
            }
            val needsRecovery = repository.sessions().any {
                it.state == PersistedSessionState.RECOVERY_NEEDED
            }
            if (!needsRecovery) return@withContext Result.success()
            if (!notificationsAvailable()) {
                recordAppDiagnostic(
                    applicationContext,
                    DiagnosticComponent.SCHEDULER,
                    DiagnosticEvent.RECOVERY_PROMPT_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
                    DiagnosticSeverity.WARNING,
                )
                return@withContext Result.retry()
            }
            ensureNotificationChannel()
            if (!postRecoveryPrompt()) {
                recordAppDiagnostic(
                    applicationContext,
                    DiagnosticComponent.SCHEDULER,
                    DiagnosticEvent.RECOVERY_PROMPT_WORK_RETRY_NOTIFICATIONS_UNAVAILABLE,
                    DiagnosticSeverity.WARNING,
                )
                return@withContext Result.retry()
            }
            Result.success()
        } catch (exception: Exception) {
            recordAppDiagnostic(
                applicationContext,
                DiagnosticComponent.SCHEDULER,
                DiagnosticEvent.RECOVERY_PROMPT_WORK_FAILED,
                failure = exception,
            )
            Log.e(TAG, "Recovery reminder failed: ${exception.javaClass.simpleName}")
            Result.retry()
        }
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
                    "Recording recovery",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Prompts to review a recording after restart or update"
                    setShowBadge(false)
                },
            )
    }

    @SuppressLint("MissingPermission")
    private fun postRecoveryPrompt(): Boolean {
        if (!notificationsAvailable()) return false
        val openApp = PendingIntent.getActivity(
            applicationContext,
            REQUEST_OPEN,
            Intent(applicationContext, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Review recording recovery")
            .setContentText("Open EchoVault to review the interrupted recording and decide what to do.")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
        return true
    }

    private companion object {
        const val TAG = "EchoVaultRecovery"
        const val CHANNEL_ID = "recording-recovery"
        const val NOTIFICATION_ID = 8045
        const val REQUEST_OPEN = 8046
        const val KEYSET_PATH = "keys/recording-keyset.json"
    }
}
