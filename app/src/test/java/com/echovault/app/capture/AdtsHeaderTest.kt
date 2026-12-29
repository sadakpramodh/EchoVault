package com.echovault.app.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class AdtsHeaderTest {
    @Test
    fun buildsAacLcHeaderForSixteenKhzMono() {
        assertArrayEquals(
            byteArrayOf(
                0xFF.toByte(),
                0xF1.toByte(),
                0x60,
                0x40,
                0x01,
                0xDF.toByte(),
                0xFC.toByte(),
            ),
            AdtsHeader.forAacLcFrame(payloadBytes = 7),
        )
    }
}
