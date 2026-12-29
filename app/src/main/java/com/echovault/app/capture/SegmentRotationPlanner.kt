package com.echovault.app.capture

internal data class SegmentFramePlan(
    val currentSegmentIndex: Int,
    val segmentIndex: Int,
    val rotateBeforeWrite: Boolean,
)

internal data class SegmentAccounting(
    val nextSegmentIndex: Int,
    val completedSegments: Int,
    val currentSegmentFrames: Long,
    val totalEncodedFrames: Long,
)

internal class SegmentRotationPlanner(
    private val targetFrames: Long,
    private val framesPerAccessUnit: Int = CaptureConfig.AAC_SAMPLES_PER_ACCESS_UNIT,
    firstSegmentIndex: Int = 1,
) {
    private var currentSegmentIndex = firstSegmentIndex
    private var currentSegmentFrames = 0L
    private var completedSegments = firstSegmentIndex - 1
    private var totalEncodedFrames = 0L

    init {
        require(targetFrames > 0)
        require(framesPerAccessUnit > 0)
        require(firstSegmentIndex > 0)
    }

    fun planNextFrame(): SegmentFramePlan {
        val rotate = currentSegmentFrames > 0 &&
            currentSegmentFrames + framesPerAccessUnit > targetFrames
        return SegmentFramePlan(
            currentSegmentIndex = currentSegmentIndex,
            segmentIndex = if (rotate) currentSegmentIndex + 1 else currentSegmentIndex,
            rotateBeforeWrite = rotate,
        )
    }

    fun recordWritten(plan: SegmentFramePlan) {
        require(plan.currentSegmentIndex == currentSegmentIndex) {
            "A stale segment write plan was used"
        }
        if (plan.rotateBeforeWrite) {
            require(plan.segmentIndex == currentSegmentIndex + 1)
            currentSegmentIndex = plan.segmentIndex
            currentSegmentFrames = 0
        } else {
            require(plan.segmentIndex == currentSegmentIndex)
        }
        if (currentSegmentFrames == 0L) completedSegments++
        currentSegmentFrames += framesPerAccessUnit
        totalEncodedFrames += framesPerAccessUnit
    }

    fun snapshot(): SegmentAccounting = SegmentAccounting(
        nextSegmentIndex = currentSegmentIndex + if (currentSegmentFrames > 0) 1 else 0,
        completedSegments = completedSegments,
        currentSegmentFrames = currentSegmentFrames,
        totalEncodedFrames = totalEncodedFrames,
    )
}
