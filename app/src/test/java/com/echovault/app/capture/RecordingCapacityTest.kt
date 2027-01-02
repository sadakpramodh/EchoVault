package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingCapacityTest {
    @Test
    fun estimatesWholeRecordingHoursAtConfiguredBitrate() {
        val oneHourBytes = 32_000L * 3_600 / 8

        assertEquals(
            RecordingCapacityEstimate(oneHourBytes * 3, 3),
            estimateRecordingCapacity(oneHourBytes * 3),
        )
    }

    @Test
    fun reportsLessThanOneHourWhenStorageIsBelowOneHour() {
        assertEquals(
            RecordingCapacityEstimate(1, 0),
            estimateRecordingCapacity(1),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeAvailableStorage() {
        estimateRecordingCapacity(-1)
    }
}
