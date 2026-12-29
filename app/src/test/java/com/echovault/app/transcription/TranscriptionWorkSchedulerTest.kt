package com.echovault.app.transcription

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionWorkSchedulerTest {
    @Test
    fun automaticDefaultRequiresChargingAndNonLowBattery() {
        assertEquals(
            TranscriptionConstraintPolicy(requiresCharging = true, requiresBatteryNotLow = true),
            transcriptionConstraintPolicy(AutoTranscribeMode.WHILE_CHARGING, userInitiated = false),
        )
    }

    @Test
    fun anytimeAndManualRequestsDoNotRequireCharging() {
        assertEquals(
            TranscriptionConstraintPolicy(requiresCharging = false, requiresBatteryNotLow = true),
            transcriptionConstraintPolicy(AutoTranscribeMode.ANYTIME, userInitiated = false),
        )
        assertEquals(
            TranscriptionConstraintPolicy(requiresCharging = false, requiresBatteryNotLow = true),
            transcriptionConstraintPolicy(AutoTranscribeMode.WHILE_CHARGING, userInitiated = true),
        )
    }

    @Test
    fun thermalBackoffStartsAtSevere() {
        assertFalse(shouldBackOffForThermalStatus(PowerManager.THERMAL_STATUS_MODERATE))
        assertTrue(shouldBackOffForThermalStatus(PowerManager.THERMAL_STATUS_SEVERE))
        assertTrue(shouldBackOffForThermalStatus(PowerManager.THERMAL_STATUS_CRITICAL))
    }
}
