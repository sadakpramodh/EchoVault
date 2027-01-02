package com.echovault.app.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import com.echovault.app.MainActivity
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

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

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        engine = AudioCaptureEngine(
            context = this,
            onProgress = {
                mainHandler.post { publishSnapshot() }
            },
            onFailure = { exception ->
                if (!destroyed) commands.execute { failCapture(exception) }
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        Log.i(TAG, "App task removed; foreground capture remains independent of the activity.")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        if (stateMachine.state in ACTIVE_STATES) {
            stateMachine.transition(CaptureEvent.INTERRUPTED)
            serviceDetail = "Capture service stopped unexpectedly. The interrupted recording was preserved for recovery."
            publishSnapshot()
            commands.execute {
                try {
                    engine?.recordServiceDestroyedInterruption()
                    engine?.stop()
                } catch (_: Exception) {
                    // The interruption is already visible; preserve any files that could not be finalized.
                } finally {
                    engine?.close()
                }
            }
        } else {
            engine?.close()
        }
        commands.shutdown()
        super.onDestroy()
    }

    private fun startForegroundCapture(startId: Int) {
        if (stateMachine.state in ACTIVE_STATES) return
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
            commands.execute {
                try {
                    engine?.start() ?: throw IllegalStateException("Capture engine is unavailable.")
                    stateMachine.transition(CaptureEvent.CAPTURE_STARTED)
                    publishSnapshot()
                } catch (exception: Exception) {
                    failCapture(exception)
                }
            }
        } catch (exception: Exception) {
            failCapture(exception)
            stopSelf(startId)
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
            publishSnapshot()
        } catch (exception: Exception) {
            failCapture(exception)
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
            publishSnapshot()
        } catch (exception: Exception) {
            failCapture(exception)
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
            publishSnapshot()
            Log.i(TAG, "Stop finalized; serviceState=${stateMachine.state}")
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundActive = false
            stopSelf()
        } catch (exception: Exception) {
            failCapture(exception)
        }
    }

    private fun failCapture(exception: Exception) {
        Log.e(TAG, "Capture command failed.", exception)
        if (stateMachine.state in ACTIVE_STATES) {
            stateMachine.transition(CaptureEvent.FAILED)
        }
        serviceDetail = buildString {
            append("Capture stopped: ")
            append(exception.message ?: "an audio or storage error occurred")
            append(". Unfinished segments will be checked for recovery the next time you start recording.")
        }
        try {
            engine?.stop()
        } catch (stopException: Exception) {
            exception.addSuppressed(stopException)
        }
        publishSnapshot()
        val finalSnapshot = CaptureStatusStore.snapshot.value
        notificationManager.notify(NOTIFICATION_ID, buildNotification(finalSnapshot))
        if (foregroundActive) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            foregroundActive = false
        }
        stopSelf()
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

        private val ACTIVE_STATES = setOf(
            CaptureState.STARTING,
            CaptureState.RECORDING,
            CaptureState.PAUSING,
            CaptureState.PAUSED,
            CaptureState.STOPPING,
        )
    }
}
