package com.echovault.app.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.io.IOException
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Entity(tableName = "recording_sessions")
internal data class RecordingSessionEntity(
    @PrimaryKey val sessionId: String,
    val startedWallTimeMillis: Long,
    val startedElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val state: PersistedSessionState,
    val endedWallTimeMillis: Long?,
)

@Entity(
    tableName = "audio_segments",
    primaryKeys = ["sessionId", "segmentIndex"],
    foreignKeys = [
        ForeignKey(
            entity = RecordingSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId")],
)
internal data class AudioSegmentEntity(
    val sessionId: String,
    val segmentIndex: Int,
    val audioFileRelativePath: String,
    val sidecarRelativePath: String,
    val startWallTimeMillis: Long,
    val startElapsedRealtimeNanos: Long,
    val timeZoneId: String,
    val sampleCount: Long,
    val sampleRateHz: Int,
    val durationMillis: Long,
    val byteCount: Long,
    val sha256: String,
    val state: SegmentFileState,
)

internal enum class RecordingGapReason {
    CALL,
    SILENCED,
    PERMISSION,
    KILLED,
    STORAGE,
    UNKNOWN,
}

@Entity(
    tableName = "recording_gaps",
    foreignKeys = [
        ForeignKey(
            entity = RecordingSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId")],
)
internal data class RecordingGapEntity(
    @PrimaryKey val gapId: String,
    val sessionId: String,
    val startElapsedRealtimeNanos: Long,
    val endElapsedRealtimeNanos: Long?,
    val reason: RecordingGapReason,
    val detectedBy: String,
    val recovered: Boolean,
)

@Entity(
    tableName = "recording_bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = RecordingSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId")],
)
internal data class RecordingBookmarkEntity(
    @PrimaryKey val bookmarkId: String,
    val sessionId: String,
    val segmentIndex: Int,
    val positionMillis: Long,
    val createdWallTimeMillis: Long,
    val label: String?,
)

@Entity(
    tableName = "transcripts",
    foreignKeys = [
        ForeignKey(
            entity = AudioSegmentEntity::class,
            parentColumns = ["sessionId", "segmentIndex"],
            childColumns = ["sessionId", "segmentIndex"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId", "segmentIndex"], unique = true)],
)
internal data class TranscriptEntity(
    @PrimaryKey(autoGenerate = true) val transcriptId: Long = 0,
    val sessionId: String,
    val segmentIndex: Int,
    val languageTag: String?,
    val modelId: String,
    val modelRevision: String,
    val text: String,
    val createdWallTimeMillis: Long,
    val updatedWallTimeMillis: Long,
)

@Entity(
    tableName = "transcript_revisions",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["transcriptId"],
            childColumns = ["transcriptId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("transcriptId")],
)
internal data class TranscriptRevisionEntity(
    @PrimaryKey(autoGenerate = true) val revisionId: Long = 0,
    val transcriptId: Long,
    val revisionNumber: Int,
    val languageTag: String?,
    val modelId: String,
    val modelRevision: String,
    val text: String,
    val createdWallTimeMillis: Long,
)

@Fts4(contentEntity = TranscriptEntity::class)
@Entity(tableName = "transcript_fts")
internal data class TranscriptFtsEntity(
    val text: String,
)

@Dao
internal interface RecordingCatalogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSession(session: RecordingSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSessions(sessions: List<RecordingSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSegments(segments: List<AudioSegmentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSegment(segment: AudioSegmentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertGap(gap: RecordingGapEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertGaps(gaps: List<RecordingGapEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBookmark(bookmark: RecordingBookmarkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBookmarks(bookmarks: List<RecordingBookmarkEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertTranscript(transcript: TranscriptEntity): Long

    @Update
    fun updateTranscript(transcript: TranscriptEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun insertTranscriptRevision(revision: TranscriptRevisionEntity)

    @Query(
        "SELECT * FROM transcripts WHERE sessionId = :sessionId AND segmentIndex = :segmentIndex",
    )
    fun transcript(sessionId: String, segmentIndex: Int): TranscriptEntity?

    @Query("SELECT * FROM transcript_revisions WHERE transcriptId = :transcriptId ORDER BY revisionNumber")
    fun transcriptRevisions(transcriptId: Long): List<TranscriptRevisionEntity>

    @Query(
        """
        SELECT transcripts.* FROM transcripts
        JOIN transcript_fts ON transcripts.transcriptId = transcript_fts.rowid
        WHERE transcript_fts MATCH :query
        ORDER BY transcripts.updatedWallTimeMillis DESC
        """,
    )
    fun searchTranscripts(query: String): List<TranscriptEntity>

    @Query("DELETE FROM transcripts WHERE sessionId = :sessionId AND segmentIndex = :segmentIndex")
    fun deleteTranscript(sessionId: String, segmentIndex: Int)

    @Query("SELECT COUNT(*) FROM recording_sessions")
    fun sessionCount(): Int

    @Query("SELECT COUNT(*) FROM audio_segments")
    fun segmentCount(): Int

    @Query("DELETE FROM recording_gaps")
    fun deleteAllGaps()

    @Query(
        "SELECT * FROM recording_sessions WHERE state IN ('RECORDING', 'FINALIZING')",
    )
    fun unfinishedSessions(): List<RecordingSessionEntity>

    @Query("SELECT * FROM recording_sessions ORDER BY startedWallTimeMillis DESC")
    fun sessions(): List<RecordingSessionEntity>

    @Query("SELECT * FROM audio_segments WHERE sessionId = :sessionId ORDER BY segmentIndex")
    fun segments(sessionId: String): List<AudioSegmentEntity>

    @Query("SELECT * FROM audio_segments WHERE sessionId = :sessionId AND segmentIndex = :segmentIndex")
    fun segment(sessionId: String, segmentIndex: Int): AudioSegmentEntity?

    @Query("SELECT * FROM recording_gaps WHERE sessionId = :sessionId ORDER BY startElapsedRealtimeNanos")
    fun gaps(sessionId: String): List<RecordingGapEntity>

    @Query("SELECT * FROM recording_bookmarks WHERE sessionId = :sessionId ORDER BY createdWallTimeMillis")
    fun bookmarks(sessionId: String): List<RecordingBookmarkEntity>

    @Query("DELETE FROM recording_bookmarks")
    fun deleteAllBookmarks()

    @Query("DELETE FROM recording_bookmarks WHERE sessionId = :sessionId")
    fun deleteBookmarks(sessionId: String)

    @Query("DELETE FROM recording_bookmarks WHERE sessionId = :sessionId AND segmentIndex = :segmentIndex")
    fun deleteBookmarksForSegment(sessionId: String, segmentIndex: Int)

    @Query("DELETE FROM recording_bookmarks WHERE bookmarkId = :bookmarkId")
    fun deleteBookmark(bookmarkId: String)

    @Query("DELETE FROM audio_segments WHERE sessionId = :sessionId AND segmentIndex = :segmentIndex")
    fun deleteSegment(sessionId: String, segmentIndex: Int)

    @Query("DELETE FROM audio_segments")
    fun deleteAllSegments()

    @Query("DELETE FROM recording_sessions")
    fun deleteAllSessions()
}

internal class RecordingCatalogConverters {
    @TypeConverter
    fun sessionStateFromStorage(value: String): PersistedSessionState =
        PersistedSessionState.valueOf(value)

    @TypeConverter
    fun sessionStateToStorage(value: PersistedSessionState): String = value.name

    @TypeConverter
    fun segmentStateFromStorage(value: String): SegmentFileState = SegmentFileState.valueOf(value)

    @TypeConverter
    fun segmentStateToStorage(value: SegmentFileState): String = value.name

    @TypeConverter
    fun gapReasonFromStorage(value: String): RecordingGapReason = RecordingGapReason.valueOf(value)

    @TypeConverter
    fun gapReasonToStorage(value: RecordingGapReason): String = value.name
}

@Database(
    entities = [
        RecordingSessionEntity::class,
        AudioSegmentEntity::class,
        RecordingGapEntity::class,
        RecordingBookmarkEntity::class,
        TranscriptEntity::class,
        TranscriptRevisionEntity::class,
        TranscriptFtsEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
@TypeConverters(RecordingCatalogConverters::class)
internal abstract class RecordingCatalogDatabase : RoomDatabase() {
    abstract fun catalogDao(): RecordingCatalogDao

    companion object {
        private const val DATABASE_NAME = "echovault-recordings.db"

        @Volatile
        private var instance: RecordingCatalogDatabase? = null

        @Volatile
        private var pendingLegacyBackup: LegacyCatalogDatabaseBackup? = null

        private var sqlCipherLoaded = false

        fun get(context: Context, crypto: SessionCrypto): RecordingCatalogDatabase =
            instance ?: synchronized(this) {
                instance ?: openEncrypted(context.applicationContext, crypto)
            }

        @Synchronized
        fun completeLegacyMigration() {
            pendingLegacyBackup?.delete()
            pendingLegacyBackup = null
        }

        @Synchronized
        private fun openEncrypted(context: Context, crypto: SessionCrypto): RecordingCatalogDatabase {
            if (!sqlCipherLoaded) {
                try {
                    System.loadLibrary("sqlcipher")
                } catch (error: UnsatisfiedLinkError) {
                    throw IOException("SQLCipher is unavailable for the encrypted recording catalog.", error)
                }
                sqlCipherLoaded = true
            }
            val databaseFile = context.getDatabasePath(DATABASE_NAME)
            val legacyBackup = LegacyCatalogDatabaseBackup.prepare(databaseFile)
            val password = crypto.deriveCatalogDatabaseKey()
            val database = try {
                Room.databaseBuilder(
                    context,
                    RecordingCatalogDatabase::class.java,
                    DATABASE_NAME,
                )
                    .openHelperFactory(SupportOpenHelperFactory(password))
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
            } catch (failure: Exception) {
                restoreLegacyBackup(legacyBackup, failure)
                throw IOException("The encrypted recording catalog could not be opened.", failure)
            } catch (failure: LinkageError) {
                restoreLegacyBackup(legacyBackup, failure)
                throw IOException("SQLCipher is unavailable for the encrypted recording catalog.", failure)
            }
            try {
                database.openHelper.writableDatabase
            } catch (failure: Exception) {
                database.close()
                restoreLegacyBackup(legacyBackup, failure)
                throw IOException("The encrypted recording catalog could not be opened.", failure)
            } catch (failure: LinkageError) {
                database.close()
                restoreLegacyBackup(legacyBackup, failure)
                throw IOException("SQLCipher is unavailable for the encrypted recording catalog.", failure)
            }
            instance = database
            pendingLegacyBackup = legacyBackup
            return database
        }

        private fun restoreLegacyBackup(backup: LegacyCatalogDatabaseBackup?, failure: Throwable) {
            try {
                backup?.restore()
            } catch (restoreFailure: Exception) {
                failure.addSuppressed(restoreFailure)
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recording_gaps` (
                        `gapId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `startElapsedRealtimeNanos` INTEGER NOT NULL,
                        `endElapsedRealtimeNanos` INTEGER,
                        `reason` TEXT NOT NULL,
                        `detectedBy` TEXT NOT NULL,
                        `recovered` INTEGER NOT NULL,
                        PRIMARY KEY(`gapId`),
                        FOREIGN KEY(`sessionId`) REFERENCES `recording_sessions`(`sessionId`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recording_gaps_sessionId` ON `recording_gaps` (`sessionId`)",
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recording_bookmarks` (
                        `bookmarkId` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `segmentIndex` INTEGER NOT NULL,
                        `positionMillis` INTEGER NOT NULL,
                        `createdWallTimeMillis` INTEGER NOT NULL,
                        `label` TEXT,
                        PRIMARY KEY(`bookmarkId`),
                        FOREIGN KEY(`sessionId`) REFERENCES `recording_sessions`(`sessionId`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recording_bookmarks_sessionId` ON `recording_bookmarks` (`sessionId`)",
                )
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transcripts` (
                        `transcriptId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `segmentIndex` INTEGER NOT NULL,
                        `languageTag` TEXT,
                        `modelId` TEXT NOT NULL,
                        `modelRevision` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `createdWallTimeMillis` INTEGER NOT NULL,
                        `updatedWallTimeMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`sessionId`, `segmentIndex`)
                            REFERENCES `audio_segments`(`sessionId`, `segmentIndex`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_transcripts_sessionId_segmentIndex` " +
                        "ON `transcripts` (`sessionId`, `segmentIndex`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transcript_revisions` (
                        `revisionId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `transcriptId` INTEGER NOT NULL,
                        `revisionNumber` INTEGER NOT NULL,
                        `languageTag` TEXT,
                        `modelId` TEXT NOT NULL,
                        `modelRevision` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `createdWallTimeMillis` INTEGER NOT NULL,
                        FOREIGN KEY(`transcriptId`) REFERENCES `transcripts`(`transcriptId`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_transcript_revisions_transcriptId` " +
                        "ON `transcript_revisions` (`transcriptId`)",
                )
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `transcript_fts` USING FTS4(`text` TEXT NOT NULL, content=`transcripts`)",
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_transcript_fts_BEFORE_UPDATE`
                    BEFORE UPDATE ON `transcripts` BEGIN
                        DELETE FROM `transcript_fts` WHERE `docid` = OLD.`rowid`;
                    END
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_transcript_fts_BEFORE_DELETE`
                    BEFORE DELETE ON `transcripts` BEGIN
                        DELETE FROM `transcript_fts` WHERE `docid` = OLD.`rowid`;
                    END
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_transcript_fts_AFTER_UPDATE`
                    AFTER UPDATE ON `transcripts` BEGIN
                        INSERT INTO `transcript_fts`(`docid`, `text`)
                        VALUES (NEW.`rowid`, NEW.`text`);
                    END
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_transcript_fts_AFTER_INSERT`
                    AFTER INSERT ON `transcripts` BEGIN
                        INSERT INTO `transcript_fts`(`docid`, `text`)
                        VALUES (NEW.`rowid`, NEW.`text`);
                    END
                    """.trimIndent(),
                )
            }
        }
    }
}
