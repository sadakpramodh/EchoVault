package com.echovault.app.crypto

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkJsonProtoKeysetFormat
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import com.google.crypto.tink.streamingaead.StreamingAeadKeyTemplates
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

internal class SessionCrypto private constructor(
    private val streamingAead: StreamingAead,
    private val serializedKeyset: String,
) {
    fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream =
        streamingAead.newEncryptingStream(output, associatedData)

    fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream =
        streamingAead.newDecryptingStream(input, associatedData)

    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        newEncryptingStream(output, associatedData).use { it.write(plaintext) }
        return output.toByteArray()
    }

    fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        newDecryptingStream(ByteArrayInputStream(ciphertext), associatedData).use { input ->
            input.copyTo(output)
        }
        return output.toByteArray()
    }

    internal fun serializedKeysetBytes(): ByteArray =
        serializedKeyset.toByteArray(StandardCharsets.UTF_8)

    companion object {
        fun generate(): SessionCrypto {
            registerTink()
            val handle = KeysetHandle.generateNew(StreamingAeadKeyTemplates.AES256_GCM_HKDF_4KB)
            return fromHandle(handle)
        }

        fun fromSerializedKeyset(bytes: ByteArray): SessionCrypto {
            registerTink()
            val serialized = bytes.toString(StandardCharsets.UTF_8)
            val handle = TinkJsonProtoKeysetFormat.parseKeyset(
                serialized,
                InsecureSecretKeyAccess.get(),
            )
            return fromHandle(handle, serialized)
        }

        private fun fromHandle(
            handle: KeysetHandle,
            serialized: String? = null,
        ): SessionCrypto {
            val keysetJson = serialized ?: TinkJsonProtoKeysetFormat.serializeKeyset(
                handle,
                InsecureSecretKeyAccess.get(),
            )
            return SessionCrypto(handle.getPrimitive(StreamingAead::class.java), keysetJson)
        }

        private fun registerTink() {
            try {
                StreamingAeadConfig.register()
            } catch (exception: GeneralSecurityException) {
                throw IllegalStateException("Unable to initialize streaming audio encryption.", exception)
            }
        }
    }
}
