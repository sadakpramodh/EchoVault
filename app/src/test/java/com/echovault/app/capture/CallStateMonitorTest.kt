@file:Suppress("DEPRECATION")

package com.echovault.app.capture

import android.Manifest
import android.os.Build
import android.telephony.TelephonyManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 31])
class CallStateMonitorTest {
    @Test
    fun registersVersionAppropriateCallStateListenerOnlyWithPermission() {
        val application = RuntimeEnvironment.getApplication()
        val telephonyManager = application.getSystemService(TelephonyManager::class.java)
        assertNotNull(telephonyManager)
        val shadowTelephony = Shadows.shadowOf(telephonyManager)

        val deniedMonitor = CallStateMonitor(application) {}
        assertFalse(deniedMonitor.start())
        deniedMonitor.close()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertNull(shadowTelephony.lastTelephonyCallback)
        } else {
            assertNull(shadowTelephony.listener)
        }

        Shadows.shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val permittedMonitor = CallStateMonitor(application) {}
        assertTrue(permittedMonitor.start())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertNotNull(shadowTelephony.lastTelephonyCallback)
        } else {
            assertNotNull(shadowTelephony.listener)
        }
        permittedMonitor.close()
    }
}
