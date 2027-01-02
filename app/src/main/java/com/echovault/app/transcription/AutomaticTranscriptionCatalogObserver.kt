package com.echovault.app.transcription

import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.SegmentFileState

internal class AutomaticTranscriptionCatalogObserver(
    private val currentMode: () -> AutoTranscribeMode,
    private val enabledSinceMillis: () -> Long?,
    private val preferredModel: () -> InstalledModelRecord?,
    private val finalizedSegmentsAfter: (Long) -> List<AudioSegmentEntity>,
    private val enqueue: (AudioSegmentEntity, InstalledModelRecord, AutoTranscribeMode) -> Unit,
    private val onFailure: (Exception) -> Unit,
) {
    fun scanOnce() {
        val mode = currentMode.readSafely() ?: return
        if (mode == AutoTranscribeMode.OFF) return

        val enabledSince = enabledSinceMillis.readSafely() ?: return
        val model = preferredModel.readSafely() ?: return
        val minimumFinalizeTime = maxOf(enabledSince, model.importedAtMillis)
        val segments = finalizedSegmentsAfter.readSafely(minimumFinalizeTime) ?: return

        segments.forEach { segment ->
            if (segment.state != SegmentFileState.FINALIZED ||
                finalizedAtMillis(segment) <= minimumFinalizeTime
            ) {
                return@forEach
            }
            try {
                enqueue(segment, model, mode)
            } catch (exception: Exception) {
                reportFailure(exception)
            }
        }
    }

    private fun finalizedAtMillis(segment: AudioSegmentEntity): Long =
        try {
            Math.addExact(segment.startWallTimeMillis, segment.durationMillis)
        } catch (_: ArithmeticException) {
            Long.MIN_VALUE
        }

    private fun <T> (() -> T).readSafely(): T? =
        try {
            invoke()
        } catch (exception: Exception) {
            reportFailure(exception)
            null
        }

    private fun <T> ((Long) -> T).readSafely(argument: Long): T? =
        try {
            invoke(argument)
        } catch (exception: Exception) {
            reportFailure(exception)
            null
        }

    private fun reportFailure(exception: Exception) {
        try {
            onFailure(exception)
        } catch (_: Exception) {
            // Observer reporting is isolated from catalog reads and transcription dispatch.
        }
    }
}
