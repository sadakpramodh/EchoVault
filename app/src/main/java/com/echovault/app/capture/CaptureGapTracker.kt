package com.echovault.app.capture

import com.echovault.app.storage.RecordingGapEntity
import com.echovault.app.storage.RecordingGapReason
import java.util.ArrayDeque
import java.util.UUID

internal data class CaptureGapSnapshot(
    val gapId: String,
    val reason: RecordingGapReason,
    val startElapsedRealtimeNanos: Long,
    val endElapsedRealtimeNanos: Long?,
    val detectedBy: String,
    val recovered: Boolean,
)

internal class CaptureGapTracker(
    private val sessionId: String,
    private val persist: (RecordingGapEntity) -> Unit,
    private val onChanged: () -> Unit,
    private val onPersistenceFailure: (Exception) -> Unit,
) {
    private val activeGaps = LinkedHashMap<RecordingGapReason, RecordingGapEntity>()
    private val recentGaps = ArrayDeque<RecordingGapEntity>()

    @Synchronized
    fun begin(
        reason: RecordingGapReason,
        detectedBy: String,
        startElapsedRealtimeNanos: Long,
    ) {
        require(startElapsedRealtimeNanos >= 0)
        if (reason in activeGaps) return
        val gap = RecordingGapEntity(
            gapId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            startElapsedRealtimeNanos = startElapsedRealtimeNanos,
            endElapsedRealtimeNanos = null,
            reason = reason,
            detectedBy = detectedBy,
            recovered = false,
        )
        activeGaps[reason] = gap
        persistSafely(gap)
        onChanged()
    }

    @Synchronized
    fun end(
        reason: RecordingGapReason,
        recovered: Boolean,
        endElapsedRealtimeNanos: Long,
    ) {
        val active = activeGaps.remove(reason) ?: return
        val end = endElapsedRealtimeNanos.coerceAtLeast(active.startElapsedRealtimeNanos)
        val completed = active.copy(
            endElapsedRealtimeNanos = end,
            recovered = recovered,
        )
        remember(completed)
        persistSafely(completed)
        onChanged()
    }

    @Synchronized
    fun recordInterval(
        reason: RecordingGapReason,
        detectedBy: String,
        startElapsedRealtimeNanos: Long,
        endElapsedRealtimeNanos: Long,
        recovered: Boolean,
    ) {
        require(startElapsedRealtimeNanos >= 0)
        require(endElapsedRealtimeNanos >= 0)
        val start = minOf(startElapsedRealtimeNanos, endElapsedRealtimeNanos)
        val end = maxOf(startElapsedRealtimeNanos, endElapsedRealtimeNanos)
        val gap = RecordingGapEntity(
            gapId = UUID.randomUUID().toString(),
            sessionId = sessionId,
            startElapsedRealtimeNanos = start,
            endElapsedRealtimeNanos = end,
            reason = reason,
            detectedBy = detectedBy,
            recovered = recovered,
        )
        remember(gap)
        persistSafely(gap)
        onChanged()
    }

    @Synchronized
    fun closeAll(recovered: Boolean, endElapsedRealtimeNanos: Long) {
        activeGaps.keys.toList().forEach { reason ->
            end(reason, recovered, endElapsedRealtimeNanos)
        }
    }

    @Synchronized
    fun snapshot(): List<CaptureGapSnapshot> =
        (recentGaps + activeGaps.values)
            .map { gap ->
                CaptureGapSnapshot(
                    gapId = gap.gapId,
                    reason = gap.reason,
                    startElapsedRealtimeNanos = gap.startElapsedRealtimeNanos,
                    endElapsedRealtimeNanos = gap.endElapsedRealtimeNanos,
                    detectedBy = gap.detectedBy,
                    recovered = gap.recovered,
                )
            }
            .sortedBy( CaptureGapSnapshot::startElapsedRealtimeNanos)

    private fun remember(gap: RecordingGapEntity) {
        recentGaps.addLast(gap)
        while (recentGaps.size > MAX_VISIBLE_GAPS) recentGaps.removeFirst()
    }

    private fun persistSafely(gap: RecordingGapEntity) {
        try {
            persist(gap)
        } catch (exception: Exception) {
            onPersistenceFailure(exception)
        }
    }

    private companion object {
        const val MAX_VISIBLE_GAPS = 8
    }
}
