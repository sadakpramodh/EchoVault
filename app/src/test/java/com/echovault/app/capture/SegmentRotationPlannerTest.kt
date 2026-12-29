package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentRotationPlannerTest {
    @Test
    fun rotatesOnlyBetweenAacFramesWithoutLosingAccounting() {
        val planner = SegmentRotationPlanner(targetFrames = 3_072, framesPerAccessUnit = 1_024)
        val perSegmentFrames = mutableListOf<Long>()
        var currentSegmentFrames = 0L
        var rotations = 0

        repeat(303) {
            val plan = planner.planNextFrame()
            if (plan.rotateBeforeWrite) {
                perSegmentFrames += currentSegmentFrames
                currentSegmentFrames = 0
                rotations++
            }
            assertEquals(perSegmentFrames.size + 1, plan.segmentIndex)
            planner.recordWritten(plan)
            currentSegmentFrames += 1_024
        }
        perSegmentFrames += currentSegmentFrames

        val result = planner.snapshot()
        assertEquals(100, rotations)
        assertEquals(101, perSegmentFrames.size)
        assertTrue(perSegmentFrames.all { it == 3_072L })
        assertEquals(303L * 1_024L, result.totalEncodedFrames)
        assertEquals(102, result.nextSegmentIndex)
        assertEquals(101, result.completedSegments)
    }

    @Test
    fun doesNotRotateBeforeFirstAccessUnit() {
        val planner = SegmentRotationPlanner(targetFrames = 1_024, framesPerAccessUnit = 1_024)

        val first = planner.planNextFrame()
        planner.recordWritten(first)
        val second = planner.planNextFrame()

        assertFalse(first.rotateBeforeWrite)
        assertTrue(second.rotateBeforeWrite)
        assertEquals(2, second.segmentIndex)
    }
}
