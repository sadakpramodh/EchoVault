package com.echovault.app.transcription

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

internal data class TranscriptionConstraintPolicy(
    val requiresCharging: Boolean,
    val requiresBatteryNotLow: Boolean,
    val requiresStorageNotLow: Boolean,
)

internal fun transcriptionConstraintPolicy(
    mode: AutoTranscribeMode,
    userInitiated: Boolean,
): TranscriptionConstraintPolicy = TranscriptionConstraintPolicy(
    requiresCharging = !userInitiated && mode == AutoTranscribeMode.WHILE_CHARGING,
    requiresBatteryNotLow = true,
    requiresStorageNotLow = true,
)

internal class TranscriptionWorkScheduler(context: Context) {
    private val appContext = context.applicationContext

    fun schedule(
        jobId: String,
        mode: AutoTranscribeMode,
        userInitiated: Boolean = false,
    ) {
        require(JOB_ID_PATTERN.matches(jobId)) { "Transcription job identifier is invalid." }
        val policy = transcriptionConstraintPolicy(mode, userInitiated)
        val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
            .setInputData(Data.Builder().putString(INPUT_JOB_ID, jobId).build())
            .setConstraints(
                Constraints.Builder()
                    .setRequiresCharging(policy.requiresCharging)
                    .setRequiresBatteryNotLow(policy.requiresBatteryNotLow)
                    .setRequiresStorageNotLow(policy.requiresStorageNotLow)
                    .build(),
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MILLIS,
                TimeUnit.MILLISECONDS,
            )
            .addTag("$WORK_TAG_PREFIX$jobId")
            .build()
        WorkManager.getInstance(appContext)
            .enqueueUniqueWork("$UNIQUE_WORK_PREFIX$jobId", ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(jobId: String) {
        require(JOB_ID_PATTERN.matches(jobId)) { "Transcription job identifier is invalid." }
        WorkManager.getInstance(appContext).cancelUniqueWork("$UNIQUE_WORK_PREFIX$jobId")
    }

    companion object {
        const val INPUT_JOB_ID = "transcription_job_id"
        const val WORK_TAG_PREFIX = "echovault-transcription-job:"
        private const val UNIQUE_WORK_PREFIX = "echovault-transcription:"
        private const val BACKOFF_DELAY_MILLIS = 30_000L
        private val JOB_ID_PATTERN = Regex("[0-9a-f]{64}")
    }
}
