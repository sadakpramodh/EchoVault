package com.echovault.app.storage

import androidx.room.Room
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.util.UUID
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedTranscriptStoreTest {
    @Test
    fun encryptedVersionThreeCatalogMigratesToTranscriptSchema() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val databaseName = "echovault-migration-${UUID.randomUUID()}.db"
        val key = SessionCrypto.generate().deriveCatalogDatabaseKey()
        var legacyDatabase: LegacyRecordingCatalogDatabaseV3? = null
        var database: RecordingCatalogDatabase? = null
        try {
            System.loadLibrary("sqlcipher")
            legacyDatabase = Room.databaseBuilder(
                context,
                LegacyRecordingCatalogDatabaseV3::class.java,
                databaseName,
            )
                .openHelperFactory(SupportOpenHelperFactory(key))
                .build()
            requireNotNull(legacyDatabase).openHelper.writableDatabase
            requireNotNull(legacyDatabase).close()
            legacyDatabase = null

            database = Room.databaseBuilder(
                context,
                RecordingCatalogDatabase::class.java,
                databaseName,
            )
                .openHelperFactory(SupportOpenHelperFactory(key))
                .addMigrations(RecordingCatalogDatabase.MIGRATION_3_4)
                .build()
            assertEquals(4, requireNotNull(database).openHelper.writableDatabase.version)
        } finally {
            legacyDatabase?.close()
            database?.close()
            key.fill(0)
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun transcriptReopensAndSearchesWithoutPlaintextOnDisk() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val databaseName = "echovault-transcripts-${UUID.randomUUID()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val key = SessionCrypto.generate().deriveCatalogDatabaseKey()
        var database: RecordingCatalogDatabase? = null
        try {
            System.loadLibrary("sqlcipher")
            database = openDatabase(context, databaseName, key)
            val writableDatabase = requireNotNull(database)
            val sessionId = UUID.randomUUID().toString()
            val started = System.currentTimeMillis()
            writableDatabase.catalogDao().upsertSession(
                RecordingSessionEntity(
                    sessionId = sessionId,
                    startedWallTimeMillis = started,
                    startedElapsedRealtimeNanos = 1,
                    timeZoneId = "UTC",
                    state = PersistedSessionState.STOPPED,
                    endedWallTimeMillis = started + 1_000,
                ),
            )
            writableDatabase.catalogDao().upsertSegment(
                AudioSegmentEntity(
                    sessionId = sessionId,
                    segmentIndex = 1,
                    audioFileRelativePath = "$sessionId/segment-000001.aac",
                    sidecarRelativePath = "$sessionId/segment-000001.json",
                    startWallTimeMillis = started,
                    startElapsedRealtimeNanos = 1,
                    timeZoneId = "UTC",
                    sampleCount = 16_000,
                    sampleRateHz = 16_000,
                    durationMillis = 1_000,
                    byteCount = 64,
                    sha256 = "a".repeat(64),
                    state = SegmentFileState.FINALIZED,
                ),
            )
            val repository = RecordingCatalogRepository(context, databaseOverride = writableDatabase)
            val transcriptText = "private-transcript-marker-47caa2"
            val saved = repository.saveTranscript(
                sessionId = sessionId,
                segmentIndex = 1,
                languageTag = "en",
                modelId = "instrumentation-test",
                modelRevision = "test",
                text = transcriptText,
                createdWallTimeMillis = started + 1,
            )
            writableDatabase.close()
            database = openDatabase(context, databaseName, key)
            val reopenedRepository =
                RecordingCatalogRepository(context, databaseOverride = requireNotNull(database))
            assertEquals(transcriptText, reopenedRepository.transcript(sessionId, 1)?.text)
            assertEquals(saved.transcriptId, reopenedRepository.searchTranscripts(transcriptText).single().transcriptId)

            requireNotNull(database).close()
            database = null
            listOf(databaseFile, File("${databaseFile.path}-wal"), File("${databaseFile.path}-shm"))
                .filter(File::isFile)
                .forEach { file ->
                    assertFalse(
                        String(file.readBytes(), Charsets.ISO_8859_1).contains(transcriptText),
                    )
                }

        } finally {
            database?.close()
            key.fill(0)
            context.deleteDatabase(databaseName)
        }
    }

    private fun openDatabase(
        context: android.content.Context,
        databaseName: String,
        key: ByteArray,
    ): RecordingCatalogDatabase =
        Room.databaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
            databaseName,
        )
            .openHelperFactory(SupportOpenHelperFactory(key))
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
}

@Database(
    entities = [
        RecordingSessionEntity::class,
        AudioSegmentEntity::class,
        RecordingGapEntity::class,
        RecordingBookmarkEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class LegacyRecordingCatalogDatabaseV3 : RoomDatabase()
