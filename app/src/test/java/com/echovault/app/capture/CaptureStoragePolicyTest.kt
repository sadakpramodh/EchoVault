package com.echovault.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStoragePolicyTest {
    @Test
    fun distinguishesNormalWarningAndCriticalStorage() {
        assertNull(CaptureStoragePolicy.warning(CaptureStoragePolicy.WARNING_BYTES + 1))
        assertFalse(CaptureStoragePolicy.shouldStop(CaptureStoragePolicy.WARNING_BYTES + 1))

        assertEquals(
            "Low storage: export or free space soon. EchoVault will not delete recordings.",
            CaptureStoragePolicy.warning(CaptureStoragePolicy.WARNING_BYTES),
        )
        assertFalse(CaptureStoragePolicy.shouldStop(CaptureStoragePolicy.WARNING_BYTES))

        assertTrue(CaptureStoragePolicy.shouldStop(CaptureStoragePolicy.CRITICAL_BYTES))
        assertTrue(
            CaptureStoragePolicy.warning(CaptureStoragePolicy.CRITICAL_BYTES)
                ?.contains("stopping capture") == true,
        )
    }
}
