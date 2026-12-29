package com.echovault.app.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
    ],
    version = 3,
    exportSchema = false,
)
@TypeConverters(RecordingCatalogConverters::class)
internal abstract class RecordingCatalogDatabase : RoomDatabase() {
    abstract fun catalogDao(): RecordingCatalogDao

    companion object {
        private const val DATABASE_NAME = "echovault-recordings.db"

        @Volatile
        private var instance: RecordingCatalogDatabase? = null

        fun get(context: Context): RecordingCatalogDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    RecordingCatalogDatabase::class.java,
                    DATABASE_NAME,
                )
                    .addMigrations(MIGRATION_1_2)
                    .addMigrations(MIGRATION_2_3)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { instance = it }
            }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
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
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recording_gaps_sessionId` ON `recording_gaps` (`sessionId`)",
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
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
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_recording_bookmarks_sessionId` ON `recording_bookmarks` (`sessionId`)",
                )
            }
        }
    }
}
