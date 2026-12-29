package com.echovault.app.storage

import com.echovault.app.crypto.SessionCrypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal object DurableFileOperations {
    fun writeAtomically(target: File, bytes: ByteArray, temporaryFile: File? = null) {
        val parent = target.parentFile ?: throw IOException("Metadata path has no parent directory.")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Unable to create metadata directory.")
        }
        val temporary = temporaryFile ?: File(parent, "${target.name}.part")
        validateTemporaryFile(parent, temporary, temporaryFile != null)
        FileOutputStream(temporary, false).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
        moveAtomically(temporary, target, replaceExisting = true)
    }

    fun writeEncryptedAtomically(
        target: File,
        bytes: ByteArray,
        crypto: SessionCrypto,
        associatedData: ByteArray,
        temporaryFile: File? = null,
    ) {
        val parent = target.parentFile ?: throw IOException("Metadata path has no parent directory.")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Unable to create metadata directory.")
        }
        val temporary = temporaryFile ?: File(parent, "${target.name}.part")
        validateTemporaryFile(parent, temporary, temporaryFile != null)
        val output = FileOutputStream(temporary, false)
        try {
            val nonClosingOutput = object : FilterOutputStream(output) {
                override fun close() {
                    flush()
                }
            }
            crypto.newEncryptingStream(nonClosingOutput, associatedData).use { encrypted ->
                encrypted.write(bytes)
                encrypted.flush()
            }
            output.fd.sync()
        } catch (exception: Exception) {
            try {
                output.close()
            } catch (closeException: IOException) {
                exception.addSuppressed(closeException)
            }
            if (exception is IOException) throw exception
            throw IOException("Unable to encrypt metadata file ${target.name}.", exception)
        }
        output.close()
        moveAtomically(temporary, target, replaceExisting = true)
    }

    fun readEncrypted(
        file: File,
        crypto: SessionCrypto,
        associatedData: ByteArray,
    ): ByteArray {
        val plaintext = ByteArrayOutputStream()
        FileInputStream(file).use { fileInput ->
            crypto.newDecryptingStream(fileInput, associatedData).use { decrypted ->
                decrypted.copyTo(plaintext)
            }
        }
        return plaintext.toByteArray()
    }

    fun encryptFileAtomically(
        source: File,
        target: File,
        crypto: SessionCrypto,
        associatedData: ByteArray,
    ) {
        if (!source.isFile) throw IOException("Source file is unavailable for encryption.")
        if (target.exists()) throw IOException("Refusing to overwrite ${target.name}.")
        val parent = target.parentFile ?: throw IOException("Encrypted file path has no parent directory.")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Unable to create encrypted file directory.")
        }
        val temporary = File(parent, "${target.name}.part")
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(temporary, false).use { output ->
                    val nonClosingOutput = object : FilterOutputStream(output) {
                        override fun close() {
                            flush()
                        }
                    }
                    crypto.newEncryptingStream(nonClosingOutput, associatedData).use { encrypted ->
                        input.copyTo(encrypted, HASH_BUFFER_BYTES)
                    }
                    output.fd.sync()
                }
            }
            finalizePartFile(temporary, target)
        } catch (exception: Exception) {
            if (exception is IOException) throw exception
            throw IOException("Unable to encrypt file ${source.name}.", exception)
        }
    }

    fun finalizePartFile(partFile: File, finalFile: File) {
        if (finalFile.exists()) throw IOException("Refusing to overwrite ${finalFile.name}.")
        moveAtomically(partFile, finalFile, replaceExisting = false)
    }

    fun moveFileAtomically(source: File, target: File, replaceExisting: Boolean = false) {
        moveAtomically(source, target, replaceExisting)
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    private fun moveAtomically(source: File, target: File, replaceExisting: Boolean) {
        val options = if (replaceExisting) {
            arrayOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } else {
            arrayOf(StandardCopyOption.ATOMIC_MOVE)
        }
        try {
            Files.move(source.toPath(), target.toPath(), *options)
        } catch (exception: AtomicMoveNotSupportedException) {
            throw IOException("Atomic rename is not supported for ${target.name}.", exception)
        } catch (exception: IOException) {
            throw IOException("Unable to atomically finalize ${target.name}.", exception)
        }
    }

    private fun validateTemporaryFile(parent: File, temporary: File, requireNew: Boolean) {
        if (temporary.canonicalFile.parentFile != parent.canonicalFile) {
            throw IOException("Temporary metadata path must be in the target directory.")
        }
        if (requireNew && temporary.exists()) {
            throw IOException("Refusing to overwrite an existing temporary metadata file.")
        }
    }

    private const val HASH_BUFFER_BYTES = 32 * 1_024
}
