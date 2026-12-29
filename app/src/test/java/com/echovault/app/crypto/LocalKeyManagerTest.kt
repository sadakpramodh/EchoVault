package com.echovault.app.crypto

import com.echovault.app.capture.AdtsHeader
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalKeyManagerTest {
    @Test
    fun recoveryPassphraseUnlocksKeysetAndDecryptsRawAdtsWithoutDeviceKey() {
        val directory = Files.createTempDirectory("echovault-crypto-test").toFile()
        try {
            val envelope = File(directory, "keyset.json")
            val testDeviceProtector = TestDeviceKeyProtector()
            val creator = LocalKeyManager(envelope, testDeviceProtector)
            val passphrase = "correct horse battery staple".toCharArray()
            val createdCrypto = creator.create(passphrase)
            val rawAdts = byteArrayOf(
                *AdtsHeader.forAacLcFrame(3),
                1,
                2,
                3,
            )
            val associatedData = RecordingAssociatedData.segment("session-1", "segment-000001.aac.ev")
            val encrypted = createdCrypto.encrypt(rawAdts, associatedData)

            val freshInstallManager = LocalKeyManager(envelope, TestDeviceKeyProtector())
            val recoveredCrypto = freshInstallManager.unlockWithPassphrase(passphrase)

            assertArrayEquals(rawAdts, recoveredCrypto.decrypt(encrypted, associatedData))
            assertTrue(freshInstallManager.hasKeyset())
            assertFalse(envelope.readText().contains(String(passphrase)))
            assertThrows(GeneralSecurityException::class.java) {
                freshInstallManager.unlockWithPassphrase("not the right recovery phrase".toCharArray())
            }
            assertThrows(Exception::class.java) {
                recoveredCrypto.decrypt(encrypted, "different session".toByteArray())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private class TestDeviceKeyProtector : DeviceKeyProtector {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = plaintext.copyOf()

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray = ciphertext.copyOf()
    }
}
