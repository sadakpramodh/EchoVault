package com.echovault.app.capture

import android.Manifest
import android.os.Build

internal object CapturePlatformPolicy {
    fun supportsClientSilenced(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.Q

    fun requiresNotificationPermission(sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU

    fun requiredPermissions(sdkInt: Int): Array<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (requiresNotificationPermission(sdkInt)) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()
}
