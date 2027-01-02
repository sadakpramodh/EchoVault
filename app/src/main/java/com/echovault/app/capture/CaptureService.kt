package com.echovault.app.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.ActivityManager
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.DiagnosticSeverity
import com.echovault.app.MainActivity
import com.echovault.app.recordAppDiagnostic
import com.echovault.app.storage.RecordingGapReason
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CaptureService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateMachine = CaptureStateMachine()
    private val notificationManager by lazy { getSystemService(NotificationManager::class.java) }
    private val commands: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "echovault-capture-control")
    }

    @Volatile
    private var engine: AudioCaptureEngine? = null

    @Volatile
    private var foregroundActive = false

    @Volatile
    private var destroyed = false

    private var serviceDetail: String? = null
    private var lastNotificationUpdateElapsedMillis = 0L
    private val eventLog by lazy { CaptureEventLog(File(filesDir, CAPTURE_EVENT_LOG_FILE)) }

    @Volatile
    private var pendingFailure: Exception? = null

    @Volatile
    private var pendingFailureReason: CaptureEventReason = CaptureEventReason.UNKNOWN_FAILURE

    private var failureInterruptionPrepared = false

    private val captureWatchdog = object : Runnable {
        override fun run() {
            if (destroyed) return
            when (stateMachine.state) {
                CaptureState.RECORDING -> {
                    if (!isMicrophoneForegroundService()) {
                        commands.execute {
                            failCapture(
                                IllegalStateException("Microphone foreground service status was lost."),
                                CaptureEventReason.FOREGROUND_STATUS_LOST,
                            )
                        }
                        return
                    }
                    val lastFrame = engine?.snapshot(CaptureState.RECORDING)
                        ?.lastAudioFrameElapsedRealtimeMillis ?: 0
                    if (CaptureHealthPolicy.isAudioStalled(
                            state = CaptureState.RECORDING,
                            lastAudioFrameElapsedRealtimeMillis = lastFrame,
                            nowElapsedRealtimeMillis = SystemClock.elapsedRealtime(),
                        )
                    ) {
                        commands.execute {
                            failCapture(
                                IllegalStateException("Microphone input stalled."),
                                CaptureEventReason.AUDIO_STALL,
                            )
                        }
                        return
                    }
                }
                else -> Unit
            }
            if (stateMachine.state in ACTIVE_STATES) {
                mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MILLIS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        engine = AudioCaptureEngine(
            context = this,
            onProgress = {
                mainHandler.post { publishSnapshot() }
            },
            onFailure = { exception ->
                if (!destroyed) commands.execute { failCapture(exception, failureReason(exception)) }
            },
            onCaptureEvent = ::recordEvent,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (pendingFailure != null) {
            if (intent?.action == ACTION_STOP) commands.execute(::attemptFailureCleanup)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> startForegroundCapture(startId)
            ACTION_PAUSE -> commands.execute { pauseCapture() }
            ACTION_RESUME -> commands.execute { resumeCapture() }
            ACTION_STOP -> {
                Log.i(TAG, "Stop action received; serviceState=${stateMachine.state}")
                commands.execute { stopCapture() }
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        recordEvent(CaptureEventType.TASK_REMOVED)
        recordAppDiagnostic(
            this,
            DiagnosticComponent.CAPTURE,
            DiagnosticEvent.CAPTURE_TASK_REMOVED,
            DiagnosticSeverity.INFO,
        )
        Log.i(TAG, "App task removed; foreground capture remains independent of the activity.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        mainHandler.removeCallbacks(captureWatchdog)
        if (stateMachine.state in ACTIVE_STATES) {
            stateMachine.transition(CaptureEvent.INTERRUPTED)
            serviceDetail = "Capture service stopped unexpectedly. The interrupted recording was preserved for recovery."
            publishSnapshot()
            postRecoveryNotification()
            recordEvent(CaptureEventType.SERVICE_DESTROYED, CaptureEventReason.SERVICE_DESTROYED)
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_SERVICE_DESTROYED,
                DiagnosticSeverity.WARNING,
            )
            val cleanup = commands.submit {
                val lastFrame = engine?.snapshot(CaptureState.INTERRUPTED)
                    ?.lastAudioFrameElapsedRealtimeMillis ?: 0
                try {
                    engine?.interruptForFailure(
                        eventReason = CaptureEventReason.SERVICE_DESTROYED,
                        gapReason = RecordingGapReason.KILLED,
                        lastAudioFrameElapsedRealtimeMillis = lastFrame,
                    )
                } catch (exception: Exception) {
                    recordAppDiagnostic(
                        this,
                        DiagnosticComponent.CAPTURE,
                        DiagnosticEvent.CAPTURE_CLEANUP_FAILED,
                        failure = exception,
                    )
                    // Recovery metadata is preserved even when finalization fails.
                } finally {
                    if (engine?.forceStop() == true) {
                        engine?.close()
                    } else {
                        recordAppDiagnostic(
                            this,
                            DiagnosticComponent.CAPTURE,
                            DiagnosticEvent.CAPTURE_CLEANUP_FAILED,
                        )
                        Log.e(TAG, "Capture teardown remained active during service destruction.")
                    }
                }
            }
            commands.shutdown()
            try {
                cleanup.get(DESTROY_CLEANUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (exception: Exception) {
                commands.shutdownNow()
                recordAppDiagnostic(
                    this,
                    DiagnosticComponent.CAPTURE,
                    DiagnosticEvent.CAPTURE_CLEANUP_FAILED,
                    failure = exception,
                )
                Log.e(TAG, "Capture cleanup did not finish before service destruction.")
            }
        } else {
            try {
                engine?.close()
            } catch (exception: Exception) {
                recordAppDiagnostic(
                    this,
                    DiagnosticComponent.CAPTURE,
                    DiagnosticEvent.CAPTURE_CLEANUP_FAILED,
                    failure = exception,
                )
                Log.e(TAG, "Capture engine close failed: ${exception.javaClass.simpleName}")
            }
        }
        commands.shutdown()
        super.onDestroy()
    }

    private fun startForegroundCapture(startId: Int) {
        if (stateMachine.state in ACTIVE_STATES) {
            if (!isMicrophoneForegroundService()) {
                failCapture(
                    IllegalStateException("Microphone foreground service status was lost."),
                    CaptureEventReason.FOREGROUND_STATUS_LOST,
                )
            }
            return
        }
        try {
            stateMachine.transition(CaptureEvent.START_REQUESTED)
            serviceDetail = null
            val snapshot = CaptureSnapshot(state = CaptureState.STARTING)
            CaptureStatusStore.publish(snapshot)
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(snapshot),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                },
            )
            foregroundActive = true
            mainHandler.removeCallbacks(captureWatchdog)
            mainHandler.postDelayed(captureWatchdog, WATCHDOG_INTERVAL_MILLIS)
            commands.execute {
                try {
                    if (!isMicrophoneForegroundService()) {
                        throw IllegalStateException("Android did not retain microphone foreground service status.")
                    }
                    engine?.start() ?: throw IllegalStateException("Capture engine is unavailable.")
                    stateMachine.transition(CaptureEvent.CAPTURE_STARTED)
                    recordEvent(CaptureEventType.STARTED, CaptureEventReason.USER_ACTION)
                    recordAppDiagnostic(
                        this,
                        DiagnosticComponent.CAPTURE,
                        DiagnosticEvent.CAPTURE_SERVICE_STARTED,
                        DiagnosticSeverity.INFO,
                    )
                    publishSnapshot()
                } catch (exception: Exception) {
                    failCapture(exception, failureReason(exception))
                }
            }
        } catch (exception: Exception) {
            failCapture(exception, failureReason(exception))
        }
    }

    private fun pauseCapture() {
        if (stateMachine.state != CaptureState.RECORDING) return
        try {
            stateMachine.transition(CaptureEvent.PAUSE_REQUESTED)
            serviceDetail = "Finishing the current AAC frame before pausing."
            publishSnapshot()
            engine?.pause() ?: throw IllegalStateException("Capture engine is unavailable.")
            serviceDetail = null
            stateMachine.transition(CaptureEvent.PAUSE_COMPLETED)
            recordEvent(CaptureEventType.PAUSED, CaptureEventReason.USER_ACTION)
            publishSnapshot()
        } catch (exception: Exception) {
            failCapture(exception, failureReason(exception))
        }
    }

    private fun resumeCapture() {
        if (stateMachine.state != CaptureState.PAUSED) return
        try {
            stateMachine.transition(CaptureEvent.RESUME_REQUESTED)
            serviceDetail = null
            publishSnapshot()
            engine?.resume() ?: throw IllegalStateException("Capture engine is unavailable.")
            stateMachine.transition(CaptureEvent.CAPTURE_STARTED)
            recordEvent(CaptureEventType.RESUMED, CaptureEventReason.USER_ACTION)
            publishSnapshot()
        } catch (exception: Exception) {
            failCapture(exception, failureReason(exception))
        }
    }

    private fun stopCapture() {
        if (stateMachine.state !in ACTIVE_STATES) return
        try {
            Log.i(TAG, "Stop processing; serviceState=${stateMachine.state}")
            stateMachine.transition(CaptureEvent.STOP_REQUESTED)
            serviceDetail = "Finalizing the current AAC segment."
            publishSnapshot()
            engine?.stop() ?: throw IllegalStateException("Capture engine is unavailable.")
            serviceDetail = null
            stateMachine.transition(CaptureEvent.STOP_COMPLETED)
            recordEvent(CaptureEventType.STOPPED, CaptureEventReason.USER_ACTION)
            publishSnapshot()
            Log.i(TAG, "Stop finalized; serviceState=${stateMachine.state}")
            mainHandler.removeCallbacks(captureWatchdog)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundActive = false
            stopSelf()
        } catch (exception: Exception) {
            failCapture(exception, failureReason(exception))
        }
    }

    private fun failCapture(
        exception: Exception,
        reason: CaptureEventReason,
    ) {
        if (destroyed || pendingFailure != null) return
        pendingFailure = exception
        pendingFailureReason = reason
        failureInterruptionPrepared = false
        recordAppDiagnostic(
            this,
            DiagnosticComponent.CAPTURE,
            DiagnosticEvent.CAPTURE_FAILED,
            failure = exception,
        )
        recordEvent(CaptureEventType.FAILED, reason)
        if (stateMachine.state in ACTIVE_STATES && stateMachine.state != CaptureState.STOPPING) {
            stateMachine.transition(CaptureEvent.STOP_REQUESTED)
        }
        serviceDetail = "Capture interruption detected. Stopping microphone and preserving recovery data."
        publishSnapshot()
        commands.execute(::attemptFailureCleanup)
    }

    private fun attemptFailureCleanup() {
        val exception = pendingFailure ?: return
        val reason = pendingFailureReason
        if (!failureInterruptionPrepared) {
            failureInterruptionPrepared = true
            val lastFrame = engine?.snapshot(CaptureState.STOPPING)
                ?.lastAudioFrameElapsedRealtimeMillis ?: 0
            try {
                engine?.interruptForFailure(
                    eventReason = reason,
                    gapReason = gapReason(reason),
                    lastAudioFrameElapsedRealtimeMillis = lastFrame,
                )
            } catch (stopException: Exception) {
                exception.addSuppressed(stopException)
            }
        }

        val engineStopped = try {
            engine?.forceStop() ?: true
        } catch (stopException: Exception) {
            exception.addSuppressed(stopException)
            false
        }
        if (!engineStopped) {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_CLEANUP_FAILED,
                DiagnosticSeverity.WARNING,
                exception,
            )
            serviceDetail = "Capture is still stopping. Keep this notification visible; teardown will retry."
            publishSnapshot()
            mainHandler.postDelayed(
                { if (!destroyed) commands.execute(::attemptFailureCleanup) },
                FAILURE_CLEANUP_RETRY_MILLIS,
            )
            return
        }

        try {
            engine?.close()
        } catch (closeException: Exception) {
            exception.addSuppressed(closeException)
        }
        mainHandler.post {
            if (destroyed) return@post
            if (stateMachine.state != CaptureState.FAILED) {
                if (stateMachine.state in ACTIVE_STATES && stateMachine.state != CaptureState.STOPPING) {
                    stateMachine.transition(CaptureEvent.STOP_REQUESTED)
                }
                if (stateMachine.state != CaptureState.FAILED) {
                    stateMachine.transition(CaptureEvent.FAILED)
                }
            }
            serviceDetail = "Recording stopped after an interruption. Tap EchoVault to review recovery and start again."
            publishSnapshot()
            notificationManager.notify(NOTIFICATION_ID, buildNotification(CaptureStatusStore.snapshot.value))
            mainHandler.removeCallbacks(captureWatchdog)
            if (foregroundActive) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                foregroundActive = false
            }
            stopSelf()
        }
    }

    @SuppressLint("ServiceCast")
    private fun isMicrophoneForegroundService(): Boolean {
        if (!foregroundActive) return false
        val serviceInfo = try {
            getSystemService(ActivityManager::class.java)
                ?.getRunningServices(MAX_RUNNING_SERVICES)
                ?.firstOrNull { it.service == ComponentName(this, javaClass) }
        } catch (_: Exception) {
            null
        } ?: return false
        val microphoneTypeDeclared = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0
        return CaptureHealthPolicy.hasMicrophoneForegroundStatus(
            localForegroundActive = foregroundActive,
            frameworkForeground = serviceInfo.foreground,
            microphoneTypeDeclared = microphoneTypeDeclared,
        )
    }

    private fun recordEvent(type: CaptureEventType, reason: CaptureEventReason? = null) {
        try {
            commands.execute {
                try {
                    eventLog.append(type, reason)
                } catch (exception: Exception) {
                    recordAppDiagnostic(
                        this,
                        DiagnosticComponent.CAPTURE,
                        DiagnosticEvent.CAPTURE_EVENT_LOG_FAILED,
                        failure = exception,
                    )
                    Log.w(TAG, "Capture event could not be persisted: ${exception.javaClass.simpleName}")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.CAPTURE,
                DiagnosticEvent.CAPTURE_EVENT_LOG_FAILED,
                DiagnosticSeverity.WARNING,
            )
            Log.w(TAG, "Capture event was skipped after service shutdown.")
        }
    }

    private fun failureReason(exception: Exception): CaptureEventReason {
        val cause = if (exception is CapturePipelineException) exception.cause else exception
        return when (cause) {
            is CaptureInterruptionException -> when (cause.reason) {
                RecordingGapReason.PERMISSION -> CaptureEventReason.MICROPHONE_PERMISSION
                RecordingGapReason.STORAGE -> CaptureEventReason.STORAGE_LOW
                else -> CaptureEventReason.UNKNOWN_FAILURE
            }
            is SecurityException -> CaptureEventReason.MICROPHONE_PERMISSION
            else -> CaptureEventReason.UNKNOWN_FAILURE
        }
    }

    private fun gapReason(reason: CaptureEventReason): RecordingGapReason = when (reason) {
        CaptureEventReason.FOREGROUND_STATUS_LOST,
        CaptureEventReason.SERVICE_DESTROYED,
        -> RecordingGapReason.KILLED
        CaptureEventReason.MICROPHONE_PERMISSION -> RecordingGapReason.PERMISSION
        CaptureEventReason.STORAGE_LOW -> RecordingGapReason.STORAGE
        CaptureEventReason.AUDIO_STALL,
        CaptureEventReason.AUDIO_READ_FAILURE,
        CaptureEventReason.FRAME_GAP,
        CaptureEventReason.SILENCED,
        CaptureEventReason.ENCODER_FAILURE,
        CaptureEventReason.UNKNOWN_FAILURE,
        CaptureEventReason.USER_ACTION,
        -> RecordingGapReason.UNKNOWN
    }

    private fun postRecoveryNotification() {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.echovault.app.R.drawable.ic_launcher_foreground)
            .setContentTitle("EchoVault · Recording interrupted")
            .setContentText("Tap EchoVault to review recovery. Recording will not restart automatically.")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setAutoCancel(true)
            .setContentIntent(activityPendingIntent())
            .build()
        notificationManager.notify(RECOVERY_NOTIFICATION_ID, notification)
    }

    private fun publishSnapshot() {
        val snapshot = engine?.snapshot(stateMachine.state, serviceDetail)
            ?: CaptureSnapshot(state = stateMachine.state, detail = serviceDetail)
        val detail = if (snapshot.framesBehindMonotonicClock >= CaptureConfig.FRAME_DRIFT_WARNING_FRAMES &&
            snapshot.state == CaptureState.RECORDING &&
            snapshot.detail == null
        ) {
            "Possible capture interruption: sample count is behind the monotonic clock."
        } else {
            snapshot.detail
        }
        val visibleSnapshot = snapshot.copy(detail = detail)
        CaptureStatusStore.publish(visibleSnapshot)
        if (foregroundActive) {
            val now = SystemClock.elapsedRealtime()
            if (visibleSnapshot.state != CaptureState.RECORDING ||
                now - lastNotificationUpdateElapsedMillis >= NOTIFICATION_UPDATE_INTERVAL_MILLIS
            ) {
                notificationManager.notify(NOTIFICATION_ID, buildNotification(visibleSnapshot))
                lastNotificationUpdateElapsedMillis = now
            }
        }
    }

    private fun buildNotification(snapshot: CaptureSnapshot): Notification {
        val stateLabel = when (snapshot.state) {
            CaptureState.RECORDING -> "Recording"
            CaptureState.PAUSING -> "Pausing"
            CaptureState.PAUSED -> "Paused"
            CaptureState.STARTING -> "Starting"
            CaptureState.STOPPING -> "Stopping"
            CaptureState.STOPPED -> "Stopped"
            CaptureState.INTERRUPTED -> "Interrupted"
            CaptureState.FAILED -> "Capture stopped"
            CaptureState.IDLE -> "Ready"
        }
        val text = snapshot.detail ?: if (snapshot.state == CaptureState.RECORDING) {
            "${snapshot.segmentCount} segment(s) · ${snapshot.capturedFrames} PCM frames"
        } else {
            "Tap EchoVault to manage capture."
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.echovault.app.R.drawable.ic_launcher_foreground)
            .setContentTitle("EchoVault · $stateLabel")
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(snapshot.state in ACTIVE_STATES)
            .setContentIntent(activityPendingIntent())

        when (snapshot.state) {
            CaptureState.RECORDING -> builder.addAction(
                android.R.drawable.ic_media_pause,
                "Pause",
                servicePendingIntent(ACTION_PAUSE, REQUEST_PAUSE),
            )
            CaptureState.PAUSED -> builder.addAction(
                android.R.drawable.ic_media_play,
                "Resume",
                servicePendingIntent(ACTION_RESUME, REQUEST_RESUME),
            )
            else -> Unit
        }
        if (snapshot.state in ACTIVE_STATES) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                servicePendingIntent(ACTION_STOP, REQUEST_STOP),
            )
        }
        return builder.build()
    }

    private fun activityPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            REQUEST_ACTIVITY,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, CaptureService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "EchoVault capture",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Visible controls and status while EchoVault is recording."
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_START = "com.echovault.app.capture.START"
        const val ACTION_PAUSE = "com.echovault.app.capture.PAUSE"
        const val ACTION_RESUME = "com.echovault.app.capture.RESUME"
        const val ACTION_STOP = "com.echovault.app.capture.STOP"

        private const val CHANNEL_ID = "echovault_capture"
        private const val TAG = "EchoVaultCapture"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_ACTIVITY = 1002
        private const val REQUEST_PAUSE = 1003
        private const val REQUEST_RESUME = 1004
        private const val REQUEST_STOP = 1005
        private const val NOTIFICATION_UPDATE_INTERVAL_MILLIS = 1_000L
        private const val WATCHDOG_INTERVAL_MILLIS = 5_000L
        private const val FAILURE_CLEANUP_RETRY_MILLIS = 5_000L
        private const val DESTROY_CLEANUP_TIMEOUT_SECONDS = 40L
        private const val RECOVERY_NOTIFICATION_ID = 1006
        private const val CAPTURE_EVENT_LOG_FILE = "capture-events.jsonl"
        private const val MAX_RUNNING_SERVICES = 64

        private val ACTIVE_STATES = setOf(
            CaptureState.STARTING,
            CaptureState.RECORDING,
            CaptureState.PAUSING,
            CaptureState.PAUSED,
            CaptureState.STOPPING,
        )
    }
}
