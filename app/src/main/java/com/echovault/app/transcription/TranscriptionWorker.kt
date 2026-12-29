package com.echovault.app.transcription

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.SegmentFileState
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class TranscriptionWorker(
    appContext: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val jobId = inputData.getString(TranscriptionWorkScheduler.INPUT_JOB_ID)
            ?.takeIf { JOB_ID_PATTERN.matches(it) }
            ?: return@withContext terminalFailure(INVALID_JOB)
        if (shouldBackOffForThermalState()) return@withContext Result.retry()
        if (!RUNNING_JOB.compareAndSet(false, true)) return@withContext Result.retry()

        try {
            processJob(jobId)
        } catch (cancelled: CancellationException) {
            cancelJob(jobId)
            throw cancelled
        } catch (exception: Exception) {
            Log.e(TAG, "Transcription worker failed: ${exception.javaClass.simpleName}")
            if (failJob(jobId, WORKER_FAILED)) {
                terminalFailure(WORKER_FAILED)
            } else {
                Result.retry()
            }
        } finally {
            RUNNING_JOB.set(false)
        }
    }

    private suspend fun processJob(jobId: String): Result {
        val keyManager = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
        val crypto = keyManager.unlockWithDeviceKey() ?: return Result.retry()
        val repository = RecordingCatalogRepository(applicationContext, crypto)
        repository.initialize()
        val queue = TranscriptionQueue(repository)
        var job = queue.get(jobId) ?: return Result.success()
        when (job.state) {
            TranscriptionJobState.COMPLETED,
            TranscriptionJobState.CANCELLED,
            -> return Result.success()
            TranscriptionJobState.FAILED -> return terminalFailure(job.errorCode ?: WORKER_FAILED)
            TranscriptionJobState.RUNNING -> {
                if (!queue.requeueInterrupted(jobId, System.currentTimeMillis())) {
                    return Result.retry()
                }
                job = queue.get(jobId) ?: return Result.success()
            }
            TranscriptionJobState.QUEUED -> Unit
        }
        if (job.state != TranscriptionJobState.QUEUED ||
            !repository.tryStart(jobId, System.currentTimeMillis())
        ) {
            return Result.retry()
        }

        return try {
            val model = ModelImportStager(File(applicationContext.filesDir, MODELS_DIRECTORY))
                .installedModels()
                .firstOrNull {
                    it.modelId == job.spec.modelId && it.modelRevision == job.spec.modelRevision
                } ?: throw JobFailure(MODEL_MISSING)
            val files = ModelImportStager(File(applicationContext.filesDir, MODELS_DIRECTORY))
                .verifiedInstalledFiles(model)
            val segment = repository.segments(job.spec.sessionId)
                .firstOrNull { it.segmentIndex == job.spec.segmentIndex }
                ?.takeIf {
                    it.state != SegmentFileState.CORRUPT &&
                        it.sha256.equals(job.spec.segmentSha256, ignoreCase = true)
                } ?: throw JobFailure(AUDIO_MISSING)
            val session = repository.sessions()
                .firstOrNull { it.sessionId == segment.sessionId }
                ?: throw JobFailure(AUDIO_MISSING)
            val timelineStartMillis =
                ((segment.startElapsedRealtimeNanos - session.startedElapsedRealtimeNanos) / NANOS_PER_MILLISECOND)
                    .coerceAtLeast(0)
            val pcm = AacPcmDecoder(
                File(applicationContext.filesDir, SESSIONS_DIRECTORY),
                crypto,
            ).decode(segment) { isStopped }
            try {
                val chunks = EnergyVoiceActivityDetector.detect(pcm, TRANSCRIPTION_SAMPLE_RATE_HZ)
                val recognizer = SherpaOnnxAdapter.recognizer(
                    applicationContext.assets,
                    model,
                    files,
                )
                try {
                    val pipeline = TranscriptionPipeline(repository, recognizer)
                    when (
                        pipeline.processStarted(
                            jobId = jobId,
                            timelineStartMillis = timelineStartMillis,
                            sampleRateHz = TRANSCRIPTION_SAMPLE_RATE_HZ,
                            pcm = pcm,
                            chunks = chunks,
                            nowMillis = System::currentTimeMillis,
                        ).outcome
                    ) {
                        PipelineOutcome.COMPLETED,
                        PipelineOutcome.CANCELLED,
                        -> Result.success()
                        PipelineOutcome.FAILED -> terminalFailure(RECOGNITION_FAILED)
                        PipelineOutcome.ALREADY_RUNNING -> Result.retry()
                    }
                } finally {
                    (recognizer as? AutoCloseable)?.close()
                }
            } finally {
                pcm.fill(0f)
            }
        } catch (cancelled: CancellationException) {
            queue.cancel(jobId, System.currentTimeMillis())
            throw cancelled
        } catch (failure: JobFailure) {
            repository.fail(jobId, failure.errorCode, System.currentTimeMillis())
            terminalFailure(failure.errorCode)
        } catch (exception: Exception) {
            Log.e(TAG, "Transcription processing failed: ${exception.javaClass.simpleName}")
            repository.fail(jobId, processingErrorCode(exception), System.currentTimeMillis())
            terminalFailure(processingErrorCode(exception))
        }
    }

    private fun shouldBackOffForThermalState(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val powerManager = applicationContext.getSystemService(PowerManager::class.java)
            ?: return false
        return shouldBackOffForThermalStatus(powerManager.currentThermalStatus)
    }

    private fun cancelJob(jobId: String) {
        try {
            val crypto = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
                .unlockWithDeviceKey() ?: return
            TranscriptionQueue(RecordingCatalogRepository(applicationContext, crypto))
                .cancel(jobId, System.currentTimeMillis())
        } catch (exception: Exception) {
            Log.e(TAG, "Transcription cancellation persistence failed: ${exception.javaClass.simpleName}")
        }
    }

    private fun failJob(jobId: String, errorCode: String): Boolean {
        try {
            val crypto = LocalKeyManager(File(applicationContext.filesDir, KEYSET_PATH))
                .unlockWithDeviceKey() ?: return false
            val repository = RecordingCatalogRepository(applicationContext, crypto)
            return repository.fail(jobId, errorCode, System.currentTimeMillis())
        } catch (exception: Exception) {
            Log.e(TAG, "Transcription failure state could not be saved: ${exception.javaClass.simpleName}")
            return false
        }
    }

    private fun processingErrorCode(exception: Exception): String =
        if (exception is IOException) DECODING_FAILED else RECOGNITION_FAILED

    private fun terminalFailure(errorCode: String): Result =
        Result.failure(Data.Builder().putString(OUTPUT_ERROR_CODE, errorCode).build())

    private class JobFailure(val errorCode: String) : IOException(errorCode)

    private companion object {
        const val TAG = "EchoVaultTranscription"
        const val KEYSET_PATH = "keys/recording-keyset.json"
        const val MODELS_DIRECTORY = "models"
        const val SESSIONS_DIRECTORY = "sessions"
        const val OUTPUT_ERROR_CODE = "transcription_error_code"
        const val TRANSCRIPTION_SAMPLE_RATE_HZ = 16_000
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val INVALID_JOB = "invalid_job"
        const val WORKER_FAILED = "worker_failed"
        const val MODEL_MISSING = "model_missing"
        const val AUDIO_MISSING = "audio_missing"
        const val DECODING_FAILED = "decoding_failed"
        const val RECOGNITION_FAILED = "recognition_failed"
        val RUNNING_JOB = AtomicBoolean(false)
        val JOB_ID_PATTERN = Regex("[0-9a-f]{64}")
    }
}

internal fun shouldBackOffForThermalStatus(status: Int): Boolean =
    status >= PowerManager.THERMAL_STATUS_SEVERE
