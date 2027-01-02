package com.echovault.app

import android.app.Application
import android.util.Log
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.settings.EchoVaultPreferences
import com.echovault.app.settings.DailyTranscriptExportScheduler
import com.echovault.app.settings.RetentionWorkScheduler
import com.echovault.app.settings.ScheduledCapturePromptScheduler
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.transcription.AutomaticTranscriptionCatalogObserver
import com.echovault.app.transcription.AutoTranscribeMode
import com.echovault.app.transcription.DEFAULT_PIPELINE_PARAMETERS
import com.echovault.app.transcription.InstalledModelRecord
import com.echovault.app.transcription.ModelImportStager
import com.echovault.app.transcription.TranscriptionJobSpec
import com.echovault.app.transcription.TranscriptionPreferences
import com.echovault.app.transcription.TranscriptionQueue
import com.echovault.app.transcription.TranscriptionWorkScheduler
import com.echovault.app.transcription.preferredTranscriptionModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class EchoVaultApplication : Application() {
    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installUncaughtExceptionLogger()
        recordAppDiagnostic(
            this,
            DiagnosticComponent.APPLICATION,
            DiagnosticEvent.APPLICATION_STARTED,
            DiagnosticSeverity.INFO,
        )
        try {
            val preferences = EchoVaultPreferences(this)
            if (preferences.retentionDays() != null) {
                RetentionWorkScheduler(this).schedule()
            }
            if (preferences.dailyTranscriptExportEnabled()) {
                DailyTranscriptExportScheduler(this).schedule()
            }
            if (preferences.scheduledDailyPromptEnabled()) {
                ScheduledCapturePromptScheduler(this).schedule()
            }
        } catch (exception: Exception) {
            recordAppDiagnostic(
                this,
                DiagnosticComponent.SCHEDULER,
                DiagnosticEvent.APPLICATION_SCHEDULER_SETUP_FAILED,
                failure = exception,
            )
            Log.e(TAG, "Background work could not be scheduled: ${exception.javaClass.simpleName}")
        }
        startAutomaticTranscriptionObserver()
    }

    override fun onTerminate() {
        observerScope.cancel()
        super.onTerminate()
    }

    private fun installUncaughtExceptionLogger() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler() ?: return
        Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            try {
                recordAppDiagnostic(
                    this,
                    DiagnosticComponent.APPLICATION,
                    DiagnosticEvent.UNCAUGHT_EXCEPTION,
                    DiagnosticSeverity.FATAL,
                    failure,
                )
            } finally {
                previousHandler.uncaughtException(thread, failure)
            }
        }
    }

    private fun startAutomaticTranscriptionObserver() {
        val preferences = TranscriptionPreferences(this)
        val modelStager = ModelImportStager(File(filesDir, MODELS_DIRECTORY))
        val keyManager = LocalKeyManager(File(filesDir, KEYSET_PATH))
        var repository: RecordingCatalogRepository? = null
        val observer = AutomaticTranscriptionCatalogObserver(
            currentMode = preferences::autoTranscribeMode,
            enabledSinceMillis = preferences::autoTranscribeEnabledSinceMillis,
            preferredModel = {
                modelStager.installedModels().preferredTranscriptionModel()
            },
            finalizedSegmentsAfter = { minimumTime ->
                repository?.finalizedSegmentsAfter(minimumTime).orEmpty()
            },
            enqueue = { segment: AudioSegmentEntity, model: InstalledModelRecord, mode ->
                val currentRepository = repository
                    ?: throw IllegalStateException("Recording catalog is not initialized.")
                val queue = TranscriptionQueue(currentRepository)
                val job = queue.enqueue(
                    TranscriptionJobSpec(
                        sessionId = segment.sessionId,
                        segmentIndex = segment.segmentIndex,
                        segmentSha256 = segment.sha256,
                        modelId = model.modelId,
                        modelRevision = model.modelRevision,
                        pipelineParameters = DEFAULT_PIPELINE_PARAMETERS,
                    ),
                    System.currentTimeMillis(),
                )
                if (job.state == com.echovault.app.transcription.TranscriptionJobState.QUEUED) {
                    TranscriptionWorkScheduler(this).schedule(
                        job.spec.jobId,
                        mode,
                    )
                }
            },
            onFailure = { exception ->
                recordAppDiagnostic(
                    this,
                    DiagnosticComponent.TRANSCRIPTION,
                    DiagnosticEvent.AUTO_TRANSCRIPTION_OBSERVER_FAILED,
                    failure = exception,
                )
                Log.e(TAG, "Automatic transcription observer failed: ${exception.javaClass.simpleName}")
            },
        )

        observerScope.launch {
            while (isActive) {
                try {
                    if (repository == null) {
                        val crypto = keyManager.unlockWithDeviceKey()
                        if (crypto != null) {
                            repository = RecordingCatalogRepository(
                                applicationContext,
                                crypto,
                            ).also { it.initialize() }
                        }
                    }
                    if (repository != null) {
                        observer.scanOnce()
                    }
                } catch (exception: Exception) {
                    recordAppDiagnostic(
                        this@EchoVaultApplication,
                        DiagnosticComponent.TRANSCRIPTION,
                        DiagnosticEvent.AUTO_TRANSCRIPTION_SCAN_FAILED,
                        failure = exception,
                    )
                    Log.e(TAG, "Automatic transcription catalog scan failed: ${exception.javaClass.simpleName}")
                }
                delay(OBSERVER_INTERVAL_MILLIS)
            }
        }
    }

    private companion object {
        const val TAG = "EchoVaultTranscription"
        const val KEYSET_PATH = "keys/recording-keyset.json"
        const val MODELS_DIRECTORY = "models"
        const val OBSERVER_INTERVAL_MILLIS = 15_000L
    }
}
