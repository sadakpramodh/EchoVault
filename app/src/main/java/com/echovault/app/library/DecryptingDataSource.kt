package com.echovault.app.library

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.io.IOException

@UnstableApi
internal class DecryptingDataSource(
    private val sessionsDirectory: File,
    private val crypto: SessionCrypto,
) : DataSource {
    private var openedUri: Uri? = null
    private var plaintext: ByteArray? = null
    private var position = 0
    private var limit = 0

    override fun addTransferListener(transferListener: TransferListener) = Unit

    override fun open(dataSpec: DataSpec): Long {
        close()
        if (dataSpec.uri.scheme != "file") {
            throw IOException("EchoVault playback supports only local recording files.")
        }
        val file = File(dataSpec.uri.path ?: throw IOException("Recording file path is missing."))
            .canonicalFile
        val sessionDirectory = file.parentFile
        if (sessionDirectory == null ||
            !file.toPath().startsWith(sessionsDirectory.canonicalFile.toPath()) ||
            sessionDirectory.parentFile?.canonicalFile != sessionsDirectory.canonicalFile
        ) {
            throw IOException("Recording file is outside EchoVault's private storage.")
        }
        if (!file.isFile) throw IOException("Recording segment is unavailable.")
        if (file.length() > MAX_SEGMENT_FILE_BYTES) {
            throw IOException("Recording segment is too large for bounded local playback.")
        }

        val contents = if (file.name.endsWith(ENCRYPTED_AUDIO_SUFFIX)) {
            val ciphertext = file.readBytes()
            try {
                crypto.decrypt(
                    ciphertext,
                    RecordingAssociatedData.segment(sessionDirectory.name, file.name),
                )
            } catch (exception: Exception) {
                throw IOException("Unable to decrypt recording segment ${file.name}.", exception)
            } finally {
                ciphertext.fill(0)
            }
        } else if (file.name.endsWith(PLAIN_AUDIO_SUFFIX)) {
            file.readBytes()
        } else {
            throw IOException("Unsupported local recording format.")
        }

        val start = dataSpec.position
        if (start < 0 || start > contents.size || start > Int.MAX_VALUE) {
            contents.fill(0)
            throw IOException("Playback position is outside the recording segment.")
        }
        val requestedLength = dataSpec.length
        if (requestedLength < 0 && requestedLength != C.LENGTH_UNSET.toLong()) {
            contents.fill(0)
            throw IOException("Playback byte range is invalid.")
        }
        val remaining = contents.size - start.toInt()
        val available = if (requestedLength == C.LENGTH_UNSET.toLong()) {
            remaining
        } else {
            minOf(remaining.toLong(), requestedLength).toInt()
        }
        plaintext = contents
        position = start.toInt()
        limit = position + available
        openedUri = dataSpec.uri
        return available.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size || length > buffer.size - offset) {
            throw IndexOutOfBoundsException("Invalid playback read range.")
        }
        if (length == 0) return 0
        val bytes = plaintext ?: throw IOException("Playback data source is not open.")
        if (position >= limit) return C.RESULT_END_OF_INPUT
        val count = minOf(length, limit - position)
        bytes.copyInto(buffer, offset, position, position + count)
        position += count
        return count
    }

    override fun getUri(): Uri? = openedUri

    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        plaintext?.fill(0)
        plaintext = null
        openedUri = null
        position = 0
        limit = 0
    }

    internal class Factory(
        private val sessionsDirectory: File,
        private val crypto: SessionCrypto,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = DecryptingDataSource(sessionsDirectory, crypto)
    }

    private companion object {
        const val ENCRYPTED_AUDIO_SUFFIX = ".aac.ev"
        const val PLAIN_AUDIO_SUFFIX = ".aac"
        const val MAX_SEGMENT_FILE_BYTES = 16L * 1_024 * 1_024
    }
}
