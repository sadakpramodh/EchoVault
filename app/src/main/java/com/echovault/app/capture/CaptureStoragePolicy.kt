package com.echovault.app.capture

internal object CaptureStoragePolicy {
    const val WARNING_BYTES = 256L * 1_024 * 1_024
    const val CRITICAL_BYTES = 64L * 1_024 * 1_024

    fun warning(availableBytes: Long): String? = when {
        availableBytes <= CRITICAL_BYTES -> "Critical storage: stopping capture; no recordings were deleted."
        availableBytes <= WARNING_BYTES -> "Low storage: export or free space soon. EchoVault will not delete recordings."
        else -> null
    }

    fun shouldStop(availableBytes: Long): Boolean = availableBytes <= CRITICAL_BYTES
}
