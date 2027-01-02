package com.echovault.app.capture

import android.content.Context
import android.os.SystemClock
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.PersistedSessionEvent
import com.echovault.app.storage.PersistedSessionState
import com.echovault.app.storage.PersistedSessionStateMachine
import com.echovault.app.storage.RecordingGapEntity
import com.echovault.app.storage.RecordingGapReason
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.RecoveryManager
import com.echovault.app.storage.SessionSidecar
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class AudioCaptureEngine(
    context: Context,
    private val onProgress: (CaptureSnapshot) -> Unit,
    private val onFailure: (Exception) -> Unit,
    private val onCaptureEvent: (CaptureEventType, CaptureEventReason?) -> Unit,
) {
    private val appContext = context.applicationContext
    private val recordingsDirectory = File(appContext.filesDir, "sessions")
    private val keyManager = LocalKeyManager(File(appContext.filesDir, "keys/recording-keyset.json"))
    private lateinit var catalog: RecordingCatalogRepository
    private val gapPersistence: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "echovault-gap-persistence")
    }

    @Volatile
    private var activePipeline: AudioCapturePipeline? = null

    private var sessionId: String? = null
    private var sessionDirectory: File? = null
    private var sessionStartElapsedRealtimeNanos = 0L
    private var sessionStartWallTimeMillis = 0L
    private var capturedFramesBeforeRun = 0L
    private var encodedFramesBeforeRun = 0L
    private var segmentCount = 0
    private var nextSegmentIndex = 1
    private var lastFrameDrift = 0L
    private var sessionMetadata: SessionSidecar? = null
    private var persistedStateMachine: PersistedSessionStateMachine? = null
    private var activeCrypto: SessionCrypto? = null
    private var gapTracker: CaptureGapTracker? = null
    private var lastReportedFailure: Exception? = null
    private var lastProgress = CaptureProgress()

    fun start() {
        check(activePipeline == null) { "A capture session is already active." }
        val crypto = keyManager.unlockWithDeviceKey()
            ?: throw IOException("Set up a recovery passphrase before starting a recording.")
        activeCrypto = crypto
        catalog = RecordingCatalogRepository(appContext, crypto)
        val recoveryManager = RecoveryManager(recordingsDirectory, crypto)
        val recoveryOutcomes = recoveryManager.recover(SystemClock.elapsedRealtimeNanos())
        catalog.initialize()
        recoveryOutcomes.forEach { outcome ->
            catalog.persistSession(outcome.session)
            outcome.recoveredSegments.forEach(catalog::persistSegment)
            outcome.gaps.forEach(catalog::persistGap)
            recoveryManager.complete(outcome)
        }
        sessionId = UUID.randomUUID().toString()
        sessionStartElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        sessionStartWallTimeMillis = System.currentTimeMillis()
        capturedFramesBeforeRun = 0
        encodedFramesBeforeRun = 0
        segmentCount = 0
        nextSegmentIndex = 1
        lastFrameDrift = 0
        lastProgress = CaptureProgress()
        lastReportedFailure = null
        sessionDirectory = File(recordingsDirectory, sessionId!!)
        gapTracker = CaptureGapTracker(
            sessionId = sessionId!!,
            persist = ::enqueueGapPersistence,
            onChanged = { onProgress(snapshot(CaptureState.RECORDING)) },
            onPersistenceFailure = { exception ->
                onFailure(IOException("Could not persist a detected recording gap.", exception))
            },
        )
        sessionMetadata = SessionSidecar(
            sessionId = sessionId!!,
            startedWallTimeMillis = sessionStartWallTimeMillis,
            startedElapsedRealtimeNanos = sessionStartElapsedRealtimeNanos,
            timeZoneId = ZoneId.systemDefault().id,
            state = PersistedSessionState.RECORDING,
        )
        persistedStateMachine = PersistedSessionStateMachine()
        try {
            persistSessionState()
            startRun()
        } catch (exception: Exception) {
            markRecoveryNeeded(exception)
            throw exception
        }
    }

    fun pause() {
        val machine = persistedStateMachine ?: throw IllegalStateException("No capture session is active.")
        try {
            machine.transition(PersistedSessionEvent.PAUSE_REQUESTED)
            persistSessionState()
            finishCurrentRun()
            machine.transition(PersistedSessionEvent.PAUSE_COMPLETED)
            persistSessionState()
        } catch (exception: Exception) {
            markRecoveryNeeded(exception)
            throw exception
        }
    }

    fun resume() {
        check(sessionId != null) { "No capture session is available to resume." }
        check(activePipeline == null) { "The capture session is already recording." }
        val machine = persistedStateMachine ?: throw IllegalStateException("Session state is unavailable.")
        try {
            machine.transition(PersistedSessionEvent.RESUME_REQUESTED)
            persistSessionState()
            startRun()
        } catch (exception: Exception) {
            markRecoveryNeeded(exception)
            throw exception
        }
    }

    fun stop() {
        val machine = persistedStateMachine
        try {
            if (machine != null) {
                when (machine.state) {
                    PersistedSessionState.RECORDING,
                    PersistedSessionState.PAUSED,
                    -> {
                        machine.transition(PersistedSessionEvent.STOP_REQUESTED)
                        persistSessionState()
                    }
                    PersistedSessionState.FINALIZING -> Unit
                    PersistedSessionState.STOPPED,
                    PersistedSessionState.RECOVERY_NEEDED,
                    -> return
                }
            }
            finishCurrentRun()
            if (machine?.state == PersistedSessionState.FINALIZING) {
                machine.transition(PersistedSessionEvent.STOP_COMPLETED)
                persistSessionState(endedWallTimeMillis = System.currentTimeMillis())
            }
        } catch (exception: Exception) {
            markRecoveryNeeded(exception)
            throw exception
        }
    }

    fun interruptForFailure(
        eventReason: CaptureEventReason,
        gapReason: RecordingGapReason,
        lastAudioFrameElapsedRealtimeMillis: Long,
    ) {
        val nowElapsedRealtimeMillis = SystemClock.elapsedRealtime()
        val gapStartMillis = lastAudioFrameElapsedRealtimeMillis
            .takeIf { it > 0 }
            ?.coerceAtMost(nowElapsedRealtimeMillis)
            ?: nowElapsedRealtimeMillis
        gapTracker?.recordInterval(
            reason = gapReason,
            detectedBy = when (eventReason) {
                CaptureEventReason.AUDIO_STALL -> "capture_stall_watchdog"
                CaptureEventReason.FOREGROUND_STATUS_LOST -> "foreground_service_watchdog"
                else -> "capture_service_failure"
            },
            startElapsedRealtimeNanos = gapStartMillis * NANOS_PER_MILLISECOND,
            endElapsedRealtimeNanos = nowElapsedRealtimeMillis * NANOS_PER_MILLISECOND,
            recovered = false,
        )
        onCaptureEvent(CaptureEventType.GAP, eventReason)
        markRecoveryNeeded(IOException("Capture was interrupted before the session could be stopped normally."))
        try {
            finishCurrentRun()
        } catch (exception: Exception) {
            markRecoveryNeeded(exception)
            throw exception
        }
    }

    fun forceStop(): Boolean {
        val pipeline = activePipeline ?: return true
        val stopped = try {
            pipeline.abort()
        } catch (exception: Exception) {
            onCaptureEvent(CaptureEventType.FAILED, CaptureEventReason.UNKNOWN_FAILURE)
            false
        }
        if (stopped) {
            lastProgress = pipeline.progress()
            activePipeline = null
            markRecoveryNeeded(IOException("Capture was forcibly stopped after an interruption."))
        }
        return stopped
    }

    fun close() {
        check(forceStop()) { "Microphone capture could not be stopped safely." }
        gapPersistence.shutdown()
        try {
            gapPersistence.awaitTermination(GAP_PERSISTENCE_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    fun snapshot(state: CaptureState, detail: String? = null): CaptureSnapshot {
        val activeProgress = activePipeline?.progress()
        val totalCapturedFrames = capturedFramesBeforeRun + (activeProgress?.capturedFrames ?: 0)
        val elapsedNanos = (SystemClock.elapsedRealtimeNanos() - sessionStartElapsedRealtimeNanos)
            .coerceAtLeast(0)
        val expectedFrames = elapsedNanosToFrames(elapsedNanos)
        val coveragePercent = if (sessionId == null || expectedFrames == 0L) {
            null
        } else {
            ((totalCapturedFrames.toDouble() / expectedFrames.toDouble()) * 100.0)
                .toInt()
                .coerceIn(0, 100)
        }
        return CaptureSnapshot(
            state = state,
            sessionId = sessionId,
            capturedFrames = totalCapturedFrames,
            encodedFrames = encodedFramesBeforeRun + (activeProgress?.encodedFrames ?: 0),
            segmentCount = activeProgress?.segmentCount ?: segmentCount,
            framesBehindMonotonicClock = activeProgress?.framesBehindMonotonicClock ?: lastFrameDrift,
            coveragePercent = coveragePercent,
            gaps = gapTracker?.snapshot().orEmpty(),
            storageWarning = activeProgress?.storageWarning ?: lastProgress.storageWarning,
            detail = detail,
            liveWaveform = activeProgress?.liveWaveform ?: lastProgress.liveWaveform,
            lastAudioFrameElapsedRealtimeMillis =
                activeProgress?.lastAudioFrameElapsedRealtimeMillis
                    ?: lastProgress.lastAudioFrameElapsedRealtimeMillis,
        )
    }

    private fun startRun() {
        check(sessionId != null) { "Capture session has not started." }
        val directory = sessionDirectory ?: throw IllegalStateException("Capture directory is unavailable.")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create the local recording directory.")
        }
        val runStartNanos = SystemClock.elapsedRealtimeNanos()
        val crypto = activeCrypto
            ?: throw IOException("Unlock the recovery key before starting a recording.")
        val presentationOffsetFrames = elapsedNanosToFrames(
            runStartNanos - sessionStartElapsedRealtimeNanos,
        )
        val pipeline = AudioCapturePipeline(
            context = appContext,
            session = sessionMetadata ?: throw IllegalStateException("Session metadata is unavailable."),
            sessionDirectory = directory,
            firstSegmentIndex = nextSegmentIndex,
            presentationOffsetFrames = presentationOffsetFrames,
            crypto = crypto,
            onSilencedChanged = { silenced ->
                updateGap(
                    reason = RecordingGapReason.SILENCED,
                    active = silenced,
                    detectedBy = "audio_recording_configuration",
                )
            },
            onFrameGap = { startNanos, endNanos ->
                gapTracker?.recordInterval(
                    reason = RecordingGapReason.UNKNOWN,
                    detectedBy = "monotonic_frame_accounting",
                    startElapsedRealtimeNanos = startNanos,
                    endElapsedRealtimeNanos = endNanos,
                    recovered = true,
                )
                onCaptureEvent(CaptureEventType.GAP, CaptureEventReason.FRAME_GAP)
            },
            onSegmentFinalized = catalog::persistSegment,
            onProgress = {
                lastProgress = it
                onProgress(snapshot(CaptureState.RECORDING))
            },
            onFailure = { exception ->
                reportInterruption(exception)
                onFailure(exception)
            },
        )
        activePipeline = pipeline
        try {
            pipeline.start()
            onProgress(snapshot(CaptureState.RECORDING))
        } catch (exception: Exception) {
            reportInterruption(exception)
            if (pipeline.abort()) activePipeline = null
            throw exception
        }
    }

    private fun persistSessionState(endedWallTimeMillis: Long? = null) {
        val machine = persistedStateMachine ?: throw IllegalStateException("Session state is unavailable.")
        val current = sessionMetadata ?: throw IllegalStateException("Session metadata is unavailable.")
        val updated = current.copy(
            state = machine.state,
            endedWallTimeMillis = endedWallTimeMillis,
        )
        catalog.persistSession(updated)
        sessionMetadata = updated
    }

    private fun markRecoveryNeeded(originalException: Exception) {
        val machine = persistedStateMachine ?: return
        if (machine.state == PersistedSessionState.RECORDING ||
            machine.state == PersistedSessionState.FINALIZING
        ) {
            machine.transition(PersistedSessionEvent.RECOVERY_DETECTED)
        }
        if (machine.state == PersistedSessionState.RECOVERY_NEEDED) {
            try {
                persistSessionState()
            } catch (persistenceException: Exception) {
                originalException.addSuppressed(persistenceException)
            }
        }
    }

    private fun finishCurrentRun() {
        val pipeline = activePipeline ?: return
        try {
            val result = pipeline.stop()
            lastProgress = pipeline.progress()
            accumulate(result)
            activePipeline = null
        } catch (exception: CapturePipelineException) {
            lastProgress = exception.progress
            reportInterruption(exception)
            accumulate(exception.progress)
            if (pipeline.abort()) activePipeline = null
            throw exception
        } catch (exception: Exception) {
            reportInterruption(exception)
            if (pipeline.abort()) activePipeline = null
            throw exception
        }
    }

    private fun accumulate(result: CapturePipelineResult) {
        capturedFramesBeforeRun += result.capturedFrames
        encodedFramesBeforeRun += result.encodedFrames
        segmentCount = result.segmentCount
        nextSegmentIndex = result.nextSegmentIndex
        lastFrameDrift = result.framesBehindMonotonicClock
    }

    private fun accumulate(progress: CaptureProgress) {
        capturedFramesBeforeRun += progress.capturedFrames
        encodedFramesBeforeRun += progress.encodedFrames
        segmentCount = progress.segmentCount
        lastFrameDrift = progress.framesBehindMonotonicClock
        lastProgress = progress
    }

    private fun updateGap(
        reason: RecordingGapReason,
        active: Boolean,
        detectedBy: String,
    ) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (active) {
            gapTracker?.begin(reason, detectedBy, now)
            onCaptureEvent(CaptureEventType.GAP, eventReason(reason))
        } else {
            val recovered = persistedStateMachine?.state == PersistedSessionState.RECORDING
            gapTracker?.end(reason, recovered, now)
            onCaptureEvent(CaptureEventType.GAP, eventReason(reason))
        }
    }

    private fun eventReason(reason: RecordingGapReason): CaptureEventReason = when (reason) {
        RecordingGapReason.SILENCED -> CaptureEventReason.SILENCED
        RecordingGapReason.STORAGE -> CaptureEventReason.STORAGE_LOW
        RecordingGapReason.PERMISSION -> CaptureEventReason.MICROPHONE_PERMISSION
        RecordingGapReason.CALL,
        RecordingGapReason.KILLED,
        RecordingGapReason.UNKNOWN,
        -> CaptureEventReason.UNKNOWN_FAILURE
    }

    @Synchronized
    private fun reportInterruption(exception: Exception) {
        val cause = if (exception is CapturePipelineException) {
            exception.cause as? Exception ?: exception
        } else {
            exception
        }
        if (lastReportedFailure === cause) return
        lastReportedFailure = cause
        val interruption = cause as? CaptureInterruptionException
        val reason = interruption?.reason ?: when (cause) {
            is SecurityException -> RecordingGapReason.PERMISSION
            else -> RecordingGapReason.UNKNOWN
        }
        val now = SystemClock.elapsedRealtimeNanos()
        gapTracker?.recordInterval(
            reason = reason,
            detectedBy = interruption?.detectedBy ?: "capture_failure",
            startElapsedRealtimeNanos = interruption?.startElapsedRealtimeNanos ?: now,
            endElapsedRealtimeNanos = interruption?.endElapsedRealtimeNanos ?: now,
            recovered = false,
        )
    }

    private fun enqueueGapPersistence(gap: RecordingGapEntity) {
        gapPersistence.execute {
            try {
                catalog.persistGap(gap)
            } catch (exception: Exception) {
                onFailure(IOException("Could not persist a detected recording gap.", exception))
            }
        }
    }

    private fun elapsedNanosToFrames(elapsedNanos: Long): Long {
        val seconds = elapsedNanos / NANOS_PER_SECOND
        val remainderNanos = elapsedNanos % NANOS_PER_SECOND
        return seconds * CaptureConfig.SAMPLE_RATE_HZ +
            remainderNanos * CaptureConfig.SAMPLE_RATE_HZ / NANOS_PER_SECOND
    }

    private companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val GAP_PERSISTENCE_SHUTDOWN_TIMEOUT_SECONDS = 5L
    }
}
