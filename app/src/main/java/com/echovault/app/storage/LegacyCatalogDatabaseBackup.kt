package com.echovault.app.storage

import java.io.File
import java.io.IOException
import java.nio.file.Files

internal class LegacyCatalogDatabaseBackup private constructor(
    private val files: List<Pair<File, File>>,
) {
    fun delete() {
        files.forEach { (_, backup) ->
            try {
                Files.deleteIfExists(backup.toPath())
            } catch (exception: Exception) {
                throw IOException("Unable to remove the plaintext catalog backup.", exception)
            }
        }
    }

    fun restore() {
        files.asReversed().forEach { (original, backup) ->
            if (!backup.exists()) return@forEach
            if (original.exists() && !original.delete()) {
                throw IOException("Unable to replace a failed encrypted catalog file.")
            }
            try {
                Files.move(backup.toPath(), original.toPath())
            } catch (exception: Exception) {
                throw IOException("Unable to restore the plaintext catalog backup.", exception)
            }
        }
    }

    companion object {
        private const val SQLITE_HEADER = "SQLite format 3\u0000"
        private const val BACKUP_SUFFIX = ".plaintext-backup"

        fun prepare(databaseFile: File): LegacyCatalogDatabaseBackup? {
            val files = databaseFiles(databaseFile)
            val backups = files.map { (original, backup) -> original to backup }
            val backupExists = backups.any { (_, backup) -> backup.exists() }
            if (isPlaintextSQLite(databaseFile)) {
                if (backupExists) {
                    throw IOException("A previous plaintext catalog migration needs recovery.")
                }
                val moved = mutableListOf<Pair<File, File>>()
                try {
                    backups.forEach { (original, backup) ->
                        if (original.exists()) {
                            Files.move(original.toPath(), backup.toPath())
                            moved += original to backup
                        }
                    }
                } catch (exception: Exception) {
                    moved.asReversed().forEach { (original, backup) ->
                        if (backup.exists()) Files.move(backup.toPath(), original.toPath())
                    }
                    throw IOException("Unable to preserve the plaintext catalog before migration.", exception)
                }
                return LegacyCatalogDatabaseBackup(moved)
            }
            return if (backupExists) {
                LegacyCatalogDatabaseBackup(backups.filter { (_, backup) -> backup.exists() })
            } else {
                null
            }
        }

        internal fun isPlaintextSQLite(databaseFile: File): Boolean {
            if (!databaseFile.isFile || databaseFile.length() < SQLITE_HEADER.length) return false
            return databaseFile.inputStream().buffered().use { input ->
                val header = ByteArray(SQLITE_HEADER.length)
                input.read(header) == header.size &&
                    header.contentEquals(SQLITE_HEADER.toByteArray(Charsets.US_ASCII))
            }
        }

        private fun databaseFiles(databaseFile: File): List<Pair<File, File>> =
            listOf(databaseFile, File("${databaseFile.path}-wal"), File("${databaseFile.path}-shm"))
                .map { file -> file to File("${file.path}$BACKUP_SUFFIX") }
    }
}
