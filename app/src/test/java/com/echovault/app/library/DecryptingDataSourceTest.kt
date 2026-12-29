package com.echovault.app.library

import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.storage.DurableFileOperations
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DecryptingDataSourceTest {
    @Test
    fun readsEncryptedSegmentAndHonorsSeekRange() {
        val root = Files.createTempDirectory("echovault-playback-test").toFile()
        val sessions = File(root, "sessions")
        val session = File(sessions, "playback-session").apply { mkdirs() }
        val file = File(session, "segment-000001.aac.ev")
        val crypto = SessionCrypto.generate()
        val plaintext = ByteArray(128) { it.toByte() }
        try {
            DurableFileOperations.writeEncryptedAtomically(
                file,
                plaintext,
                crypto,
                RecordingAssociatedData.segment(session.name, file.name),
            )
            val source = DecryptingDataSource(sessions, crypto)
            val spec = DataSpec.Builder()
                .setUri(Uri.fromFile(file))
                .setPosition(7)
                .setLength(11)
                .build()

            assertEquals(11L, source.open(spec))
            val read = ByteArray(22)
            assertEquals(11, source.read(read, 2, 20))
            assertArrayEquals(plaintext.copyOfRange(7, 18), read.copyOfRange(2, 13))
            source.close()
        } finally {
            root.deleteRecursively()
        }
    }
}
