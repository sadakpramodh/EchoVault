package com.echovault.app.storage

internal data class AdtsTruncation(
    val validBytes: ByteArray,
    val frameCount: Int,
    val discardedBytes: Int,
)

internal object AdtsFrameTruncator {
    fun truncate(bytes: ByteArray): AdtsTruncation {
        var offset = 0
        var frames = 0
        while (offset + ADTS_HEADER_BYTES <= bytes.size) {
            val first = bytes[offset].toInt() and 0xff
            val second = bytes[offset + 1].toInt() and 0xff
            if (first != 0xff || second and ADTS_SYNC_MASK != ADTS_SYNC_PREFIX) break
            val frameLength =
                ((bytes[offset + 3].toInt() and 0x03) shl 11) or
                    ((bytes[offset + 4].toInt() and 0xff) shl 3) or
                    ((bytes[offset + 5].toInt() and 0xe0) ushr 5)
            if (frameLength < ADTS_HEADER_BYTES || offset + frameLength > bytes.size) break
            offset += frameLength
            frames++
        }
        return AdtsTruncation(
            validBytes = bytes.copyOfRange(0, offset),
            frameCount = frames,
            discardedBytes = bytes.size - offset,
        )
    }

    private const val ADTS_HEADER_BYTES = 7
    private const val ADTS_SYNC_MASK = 0xf6
    private const val ADTS_SYNC_PREFIX = 0xf0
}
