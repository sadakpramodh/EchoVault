package com.echovault.app.capture

internal object AdtsHeader {
    private val sampleRateIndices = mapOf(
        96_000 to 0,
        88_200 to 1,
        64_000 to 2,
        48_000 to 3,
        44_100 to 4,
        32_000 to 5,
        24_000 to 6,
        22_050 to 7,
        16_000 to 8,
        12_000 to 9,
        11_025 to 10,
        8_000 to 11,
        7_350 to 12,
    )

    fun forAacLcFrame(
        payloadBytes: Int,
        sampleRateHz: Int = CaptureConfig.SAMPLE_RATE_HZ,
        channelCount: Int = CaptureConfig.CHANNEL_COUNT,
    ): ByteArray {
        require(payloadBytes > 0)
        require(channelCount in 1..7)
        val sampleRateIndex = sampleRateIndices[sampleRateHz]
            ?: throw IllegalArgumentException("Unsupported ADTS sample rate: $sampleRateHz")
        val frameLength = payloadBytes + ADTS_HEADER_BYTES
        require(frameLength <= MAX_ADTS_FRAME_BYTES) {
            "AAC access unit exceeds the ADTS frame-size limit"
        }

        val profile = AAC_LC_OBJECT_TYPE - 1
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            ((profile shl 6) or (sampleRateIndex shl 2) or (channelCount shr 2)).toByte(),
            (((channelCount and 3) shl 6) or (frameLength shr 11)).toByte(),
            (frameLength shr 3).toByte(),
            (((frameLength and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
    }

    private const val AAC_LC_OBJECT_TYPE = 2
    private const val ADTS_HEADER_BYTES = 7
    private const val MAX_ADTS_FRAME_BYTES = 8_191
}
