package com.echovault.app.capture

import android.Manifest
import android.os.Build
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 28, 29, 30, 31, 32, 33, 35])
class CapturePlatformPolicyTest {
    @Test
    fun notificationPermissionIsRequiredOnlyOnAndroid13AndLater() {
        val expected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }

        assertArrayEquals(expected, CapturePlatformPolicy.requiredPermissions(Build.VERSION.SDK_INT))
    }

    @Test
    fun onlyAndroid29AndLaterExposeClientSilencingState() {
        assertEquals(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            CapturePlatformPolicy.supportsClientSilenced(Build.VERSION.SDK_INT),
        )
    }
}
