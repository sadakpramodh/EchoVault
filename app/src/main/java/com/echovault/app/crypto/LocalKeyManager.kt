package com.echovault.app.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.IOException
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.bouncycastle.crypto.generators.SCrypt
import com.echovault.app.storage.DurableFileOperations

internal interface DeviceKeyProtector {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray
}

internal class AndroidKeystoreKeyProtector(
    private val alias: String = KEYSTORE_ALIAS,
) : DeviceKeyProtector {
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintext)
        return cipher.iv + ciphertext
    }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        if (ciphertext.size <= GCM_IV_BYTES) throw GeneralSecurityException("Invalid wrapped keyset.")
        val iv = ciphertext.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = ciphertext.copyOfRange(GCM_IV_BYTES, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(encrypted)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun getExistingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
            ?: throw GeneralSecurityException("This device's protected key is unavailable.")
    }

    private companion object {
        const val KEYSTORE_ALIAS = "echovault-recording-key-v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}

internal class LocalKeyManager(
    private val keyEnvelopeFile: File,
    private val deviceProtector: DeviceKeyProtector = AndroidKeystoreKeyProtector(),
) {
    fun hasKeyset(): Boolean = keyEnvelopeFile.isFile

    fun exportWrappedKeyEnvelope(): ByteArray {
        if (!keyEnvelopeFile.isFile) throw IOException("The recovery key envelope is unavailable.")
        if (keyEnvelopeFile.length() > MAX_ENVELOPE_BYTES) {
            throw IOException("The recovery key envelope is unexpectedly large.")
        }
        return keyEnvelopeFile.readBytes()
    }

    @Synchronized
    fun create(passphrase: CharArray): SessionCrypto {
        require(passphrase.size in MINIMUM_PASSPHRASE_CHARACTERS..MAXIMUM_PASSPHRASE_CHARACTERS) {
            "Recovery passphrase must contain at least $MINIMUM_PASSPHRASE_CHARACTERS characters."
        }
        if (keyEnvelopeFile.exists()) {
            throw IOException("A recovery keyset already exists; unlock it instead of replacing it.")
        }
        val crypto = SessionCrypto.generate()
        val keysetBytes = crypto.serializedKeysetBytes()
        val salt = ByteArray(SCRYPT_SALT_BYTES).also(SecureRandom()::nextBytes)
        val passphraseKey = derivePassphraseKey(passphrase, salt)
        try {
            val envelope = KeyEnvelope(
                salt = encode(salt),
                passphraseWrappedKeyset = encode(
                    encryptAesGcm(passphraseKey, keysetBytes, PASSPHRASE_AAD),
                ),
                deviceWrappedKeyset = encode(
                    deviceProtector.encrypt(keysetBytes, DEVICE_AAD),
                ),
            )
            writeEnvelope(envelope)
        } finally {
            keysetBytes.fill(0)
            passphraseKey.fill(0)
            salt.fill(0)
        }
        return crypto
    }

    fun unlockWithDeviceKey(): SessionCrypto? {
        if (!keyEnvelopeFile.isFile) return null
        val envelope = readEnvelope()
        val keysetBytes = deviceProtector.decrypt(
            decode(envelope.deviceWrappedKeyset),
            DEVICE_AAD,
        )
        return try {
            SessionCrypto.fromSerializedKeyset(keysetBytes)
        } finally {
            keysetBytes.fill(0)
        }
    }

    @Synchronized
    fun unlockWithPassphrase(passphrase: CharArray): SessionCrypto {
        require(passphrase.isNotEmpty()) { "Recovery passphrase cannot be empty." }
        val envelope = readEnvelope()
        val salt = decode(envelope.salt)
        val passphraseKey = derivePassphraseKey(
            passphrase,
            salt,
            envelope.scryptN,
            envelope.scryptR,
            envelope.scryptP,
        )
        val keysetBytes = try {
            decryptAesGcm(
                passphraseKey,
                decode(envelope.passphraseWrappedKeyset),
                PASSPHRASE_AAD,
            )
        } catch (exception: AEADBadTagException) {
            throw GeneralSecurityException("Recovery passphrase is incorrect or the key envelope is damaged.", exception)
        } finally {
            passphraseKey.fill(0)
            salt.fill(0)
        }
        return try {
            val crypto = SessionCrypto.fromSerializedKeyset(keysetBytes)
            val updatedEnvelope = envelope.copy(
                deviceWrappedKeyset = encode(deviceProtector.encrypt(keysetBytes, DEVICE_AAD)),
            )
            writeEnvelope(updatedEnvelope)
            crypto
        } finally {
            keysetBytes.fill(0)
        }
    }

    private fun readEnvelope(): KeyEnvelope = try {
        json.decodeFromString(KeyEnvelope.serializer(), keyEnvelopeFile.readText())
            .also { envelope ->
                if (envelope.schemaVersion != KEY_ENVELOPE_SCHEMA_VERSION) {
                    throw IOException("Unsupported recovery key envelope version.")
                }
            }
    } catch (exception: SerializationException) {
        throw IOException("Recovery key envelope is invalid.", exception)
    }

    private fun writeEnvelope(envelope: KeyEnvelope) {
        val bytes = json.encodeToString(KeyEnvelope.serializer(), envelope)
            .toByteArray(StandardCharsets.UTF_8)
        DurableFileOperations.writeAtomically(keyEnvelopeFile, bytes)
        bytes.fill(0)
    }

    private fun derivePassphraseKey(
        passphrase: CharArray,
        salt: ByteArray,
        n: Int = SCRYPT_N,
        r: Int = SCRYPT_R,
        p: Int = SCRYPT_P,
    ): ByteArray {
        require(passphrase.size in MINIMUM_PASSPHRASE_CHARACTERS..MAXIMUM_PASSPHRASE_CHARACTERS)
        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(passphrase))
        val passphraseBytes = ByteArray(encoded.remaining())
        encoded.get(passphraseBytes)
        return try {
            SCrypt.generate(
                passphraseBytes,
                salt,
                n,
                r,
                p,
                AES_KEY_BYTES,
            )
        } finally {
            passphraseBytes.fill(0)
        }
    }

    private fun encryptAesGcm(key: ByteArray, plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"))
        cipher.updateAAD(associatedData)
        return cipher.iv + cipher.doFinal(plaintext)
    }

    private fun decryptAesGcm(key: ByteArray, ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        if (ciphertext.size <= GCM_IV_BYTES) throw GeneralSecurityException("Invalid passphrase-wrapped keyset.")
        val iv = ciphertext.copyOfRange(0, GCM_IV_BYTES)
        val encrypted = ciphertext.copyOfRange(GCM_IV_BYTES, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        cipher.updateAAD(associatedData)
        return cipher.doFinal(encrypted)
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    private fun decode(encoded: String): ByteArray = try {
        Base64.getDecoder().decode(encoded)
    } catch (exception: IllegalArgumentException) {
        throw IOException("Recovery key envelope contains invalid encoding.", exception)
    }

    @Serializable
    private data class KeyEnvelope(
        val schemaVersion: Int = KEY_ENVELOPE_SCHEMA_VERSION,
        val scryptN: Int = SCRYPT_N,
        val scryptR: Int = SCRYPT_R,
        val scryptP: Int = SCRYPT_P,
        val salt: String,
        val passphraseWrappedKeyset: String,
        val deviceWrappedKeyset: String,
    )

    private companion object {
        const val KEY_ENVELOPE_SCHEMA_VERSION = 1
        const val MINIMUM_PASSPHRASE_CHARACTERS = 12
        const val MAXIMUM_PASSPHRASE_CHARACTERS = 1_024
        const val SCRYPT_N = 32_768
        const val SCRYPT_R = 8
        const val SCRYPT_P = 1
        const val SCRYPT_SALT_BYTES = 16
        const val MAX_ENVELOPE_BYTES = 64 * 1_024
        const val AES_KEY_BYTES = 32
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val PASSPHRASE_AAD = "com.echovault:keyset:passphrase:v1".toByteArray(StandardCharsets.UTF_8)
        val DEVICE_AAD = "com.echovault:keyset:device:v1".toByteArray(StandardCharsets.UTF_8)
        val json = Json { encodeDefaults = true }
    }
}
