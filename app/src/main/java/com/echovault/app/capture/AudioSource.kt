package com.echovault.app.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import com.echovault.app.storage.RecordingGapReason

internal interface AudioSource : AutoCloseable {
    fun start()
    fun read(buffer: ByteArray): Int
    fun stop()
}

internal class MicrophoneAudioSource(
    private val context: Context,
    private val onSilencedChanged: (Boolean) -> Unit,
) : AudioSource {
    private var audioRecord: AudioRecord? = null
    private val callbackExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "echovault-audio-recording-callback")
        }
    @Volatile
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    @Volatile
    private var lastReadElapsedRealtimeNanos = 0L

    override fun start() {
        if (audioRecord != null) throw IllegalStateException("Microphone source is already open.")
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw permissionInterruption("Microphone permission is required to start recording.")
        }
        val minimumBytes = AudioRecord.getMinBufferSize(
            CaptureConfig.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minimumBytes <= 0) {
            throw IOException("Android could not allocate a microphone input buffer.")
        }

        val record = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(CaptureConfig.SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minimumBytes, CaptureConfig.READ_BUFFER_BYTES * 2))
                .build()
        } catch (exception: SecurityException) {
            throw permissionInterruption(
                "Android denied microphone access while initializing capture.",
                exception,
            )
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("Android could not initialize the microphone.")
        }
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("Android did not start microphone capture.")
            }
            audioRecord = record
            lastReadElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            registerRecordingCallback(record)
        } catch (exception: SecurityException) {
            record.release()
            throw permissionInterruption(
                "Android denied microphone access while starting capture.",
                exception,
            )
        } catch (exception: Exception) {
            record.release()
            throw exception
        }
    }

    override fun read(buffer: ByteArray): Int {
        val record = audioRecord ?: throw IllegalStateException("Microphone source is not started.")
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw permissionInterruption("Microphone permission was revoked during capture.")
        }
        return try {
            record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING).also { bytesRead ->
                if (bytesRead > 0) lastReadElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
        } catch (exception: SecurityException) {
            throw permissionInterruption("Microphone permission was revoked during capture.", exception)
        }
    }

    override fun stop() {
        val record = audioRecord ?: return
        unregisterRecordingCallback(record)
        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
    }

    override fun close() {
        audioRecord?.let { record ->
            unregisterRecordingCallback(record)
            record.release()
        }
        audioRecord = null
        callbackExecutor.shutdown()
    }

    private fun registerRecordingCallback(record: AudioRecord) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val ownConfig = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                val isSilenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ownConfig?.isClientSilenced == true
                } else {
                    false
                }
                onSilencedChanged(isSilenced)
            }
        }
        record.registerAudioRecordingCallback(callbackExecutor, callback)
        recordingCallback = callback
    }

    private fun unregisterRecordingCallback(record: AudioRecord) {
        val callback = recordingCallback
        if (callback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            record.unregisterAudioRecordingCallback(callback)
        }
        recordingCallback = null
        onSilencedChanged(false)
    }

    private fun permissionInterruption(
        message: String,
        cause: Throwable? = null,
    ): CaptureInterruptionException {
        val end = SystemClock.elapsedRealtimeNanos()
        val start = lastReadElapsedRealtimeNanos.takeIf { it > 0 } ?: end
        return CaptureInterruptionException(
            reason = RecordingGapReason.PERMISSION,
            detectedBy = "audio_record_permission",
            startElapsedRealtimeNanos = start.coerceAtMost(end),
            endElapsedRealtimeNanos = end,
            message = message,
            cause = cause,
        )
    }
}
