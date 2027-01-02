package com.echovault.app.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyCatalogDatabaseBackupTest {
    @Test
    fun preservesPlaintextCatalogAndWalUntilSidecarRebuildCompletes() {
        val directory = Files.createTempDirectory("echovault-legacy-catalog").toFile()
        val database = File(directory, "catalog.db")
        val legacyFiles = listOf(
            database to "SQLite format 3\u0000legacy catalog".toByteArray(Charsets.US_ASCII),
            File("${database.path}-wal") to byteArrayOf(1, 2, 3),
            File("${database.path}-shm") to byteArrayOf(4, 5, 6),
        )
        try {
            legacyFiles.forEach { (file, bytes) -> file.writeBytes(bytes) }

            val backup = LegacyCatalogDatabaseBackup.prepare(database)

            assertNotNull(backup)
            legacyFiles.forEach { (file, _) -> assertFalse(file.exists()) }
            backup!!.restore()
            legacyFiles.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun doesNotClassifyEncryptedOrUnknownFilesAsPlaintextSqlite() {
        val directory = Files.createTempDirectory("echovault-nonlegacy-catalog").toFile()
        val database = File(directory, "catalog.db")
        try {
            database.writeBytes(ByteArray(32) { it.toByte() })

            assertNull(LegacyCatalogDatabaseBackup.prepare(database))
            assertFalse(File("${database.path}.plaintext-backup").exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
