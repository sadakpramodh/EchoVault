package com.echovault.app.export

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.io.IOException

internal interface AacM4aMuxer {
    fun mux(adtsAudio: ByteArray, destination: ExportMuxerOutput)
}

internal class AndroidAacM4aMuxer : AacM4aMuxer {
    override fun mux(adtsAudio: ByteArray, destination: ExportMuxerOutput) {
        if (adtsAudio.isEmpty()) throw IOException("AAC segment is empty.")
        val extractor = MediaExtractor()
        val muxer = MediaMuxer(destination.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            extractor.setDataSource(ByteArrayMediaDataSource(adtsAudio))
            val audioTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ==
                    MediaFormat.MIMETYPE_AUDIO_AAC
            } ?: throw IOException("The AAC segment could not be opened for M4A export.")
            extractor.selectTrack(audioTrack)
            val muxerTrack = muxer.addTrack(extractor.getTrackFormat(audioTrack))
            muxer.start()
            muxerStarted = true

            val sampleBuffer = java.nio.ByteBuffer.allocate(SAMPLE_BUFFER_BYTES)
            val bufferInfo = MediaCodec.BufferInfo()
            var sampleCount = 0
            while (true) {
                sampleBuffer.clear()
                val sampleSize = extractor.readSampleData(sampleBuffer, 0)
                if (sampleSize < 0) break
                val sampleFlags = if (
                    extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                ) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else {
                    0
                }
                bufferInfo.set(
                    0,
                    sampleSize,
                    extractor.sampleTime,
                    sampleFlags,
                )
                muxer.writeSampleData(muxerTrack, sampleBuffer, bufferInfo)
                sampleCount++
                if (!extractor.advance()) break
            }
            if (sampleCount == 0) throw IOException("The AAC segment contains no exportable frames.")
            muxer.stop()
            muxerStarted = false
        } catch (exception: IOException) {
            throw exception
        } catch (exception: Exception) {
            throw IOException("AAC could not be packaged as an M4A file.", exception)
        } finally {
            if (muxerStarted) {
                try {
                    muxer.stop()
                } catch (_: IllegalStateException) {
                    // Preserve the original muxing error.
                }
            }
            muxer.release()
            extractor.release()
        }
    }

    private class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0 || position >= data.size) return -1
            val bytesToRead = minOf(size, data.size - position.toInt())
            System.arraycopy(data, position.toInt(), buffer, offset, bytesToRead)
            return bytesToRead
        }

        override fun getSize(): Long = data.size.toLong()

        override fun close() = Unit
    }

    private companion object {
        const val SAMPLE_BUFFER_BYTES = 256 * 1024
    }
}

internal interface ExportMuxerOutput : AutoCloseable {
    val fileDescriptor: FileDescriptor
}
