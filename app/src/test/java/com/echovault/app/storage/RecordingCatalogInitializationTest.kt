package com.echovault.app.storage

import androidx.room.Room
import com.echovault.app.crypto.RecordingAssociatedData
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RecordingCatalogInitializationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val sessionId = UUID.randomUUID().toString()
    private val crypto = SessionCrypto.generate()
    private lateinit var database: RecordingCatalogDatabase
    private lateinit var sessionDirectory: File

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            context,
            RecordingCatalogDatabase::class.java,
        ).allowMainThreadQueries().build()
        sessionDirectory = File(context.filesDir, "sessions/$sessionId")
    }

    @After
    fun tearDown() {
        database.close()
        sessionDirectory.deleteRecursively()
    }

    @Test
    fun migratesLegacyPlaintextMetadataOnceAndPersistsCompletionMarker() {
        val gap = gap()
        writeFixture(listOf(gap))
        val repository = repository()

        repository.initialize()
        val encryptedGaps = File(sessionDirectory, "gaps.json.ev")
        val encryptedHash = DurableFileOperations.sha256(encryptedGaps)

        assertEquals(listOf(gap), repository.gaps(sessionId))
        assertFalse(File(sessionDirectory, "session.json").exists())
        assertFalse(File(sessionDirectory, "segment-000001.json").exists())
        assertFalse(File(sessionDirectory, "gaps.json").exists())
        assertTrue(database.catalogDao().isCatalogMigrationComplete(MIGRATION_ID))

        repository.initialize()

        assertEquals(encryptedHash, DurableFileOperations.sha256(encryptedGaps))
        assertEquals(listOf(gap), repository.gaps(sessionId))
    }

    @Test
    fun readsLegacyMetadataAssociatedDataWithoutEncryptedSuffix() {
        val gap = gap()
        writeFixture()
        val gapsFile = File(sessionDirectory, "gaps.json.ev")
        DurableFileOperations.writeEncryptedAtomically(
            gapsFile,
            RecordingMetadataCodec.encode(
                RecordingGapsSidecar(sessionId = sessionId, gaps = listOf(gap.toRecord())),
            ),
            crypto,
            RecordingAssociatedData.metadata(sessionId, "gaps.json"),
        )

        val repository = repository()
        repository.initialize()

        assertEquals(listOf(gap), repository.gaps(sessionId))
    }

    @Test
    fun concurrentInitializationsSerializeLegacyMigration() {
        writeFixture(listOf(gap()))
        val repositories = listOf(repository(), repository())
        val ready = CountDownLatch(repositories.size)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(repositories.size)
        try {
            val futures = repositories.map { repository ->
                executor.submit {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    repository.initialize()
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }

            assertTrue(database.catalogDao().isCatalogMigrationComplete(MIGRATION_ID))
            assertEquals(1, repository().gaps(sessionId).size)
            assertFalse(File(sessionDirectory, "gaps.json.ev.part").exists())
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun undecryptableSidecarIsCopiedAndNotOverwritten() {
        writeFixture()
        val gapFile = File(sessionDirectory, "gaps.json.ev")
        val originalBytes = crypto.encrypt(
            RecordingMetadataCodec.encode(
                RecordingGapsSidecar(sessionId = sessionId, gaps = listOf(gap().toRecord())),
            ),
            "unsupported-aad".toByteArray(),
        )
        gapFile.writeBytes(originalBytes)

        val repository = repository()
        repository.initialize()

        val note = repository.metadataRecoveryNotes(sessionId).single()
        val quarantine = File(File(context.filesDir, "sessions"), note.quarantineRelativePath)
        assertEquals("UNDECRYPTABLE_METADATA", note.reasonCode)
        assertEquals(originalBytes.size.toLong(), note.byteCount)
        assertTrue(gapFile.isFile)
        assertTrue(gapFile.readBytes().contentEquals(originalBytes))
        assertTrue(quarantine.isFile)
        assertTrue(quarantine.readBytes().contentEquals(originalBytes))
        assertTrue(repository.gaps(sessionId).isEmpty())
    }

    @Test
    fun validLeftoverGapPartIsFinalizedBeforeCatalogRebuild() {
        val gap = gap()
        writeFixture()
        val part = File(sessionDirectory, "gaps.json.ev.part")
        DurableFileOperations.writeEncryptedAtomically(
            part,
            RecordingMetadataCodec.encode(
                RecordingGapsSidecar(sessionId = sessionId, gaps = listOf(gap.toRecord())),
            ),
            crypto,
            RecordingAssociatedData.metadata(sessionId, "gaps.json.ev"),
        )

        val repository = repository()
        repository.initialize()

        assertFalse(part.exists())
        assertTrue(File(sessionDirectory, "gaps.json.ev").isFile)
        assertEquals(listOf(gap), repository.gaps(sessionId))
    }

    @Test
    fun missingGapPartDoesNotPreventAtomicPersistence() {
        sessionDirectory.mkdirs()
        database.catalogDao().upsertSession(
            RecordingSessionEntity(
                sessionId = sessionId,
                startedWallTimeMillis = STARTED_AT,
                startedElapsedRealtimeNanos = STARTED_ELAPSED,
                timeZoneId = "UTC",
                state = PersistedSessionState.STOPPED,
                endedWallTimeMillis = STARTED_AT + 1_000,
            ),
        )
        val gap = gap()

        val repository = repository()
        repository.persistGap(gap)

        assertFalse(File(sessionDirectory, "gaps.json.ev.part").exists())
        assertEquals(listOf(gap), repository.gaps(sessionId))
        assertTrue(File(sessionDirectory, "gaps.json.ev").isFile)
    }

    private fun repository() = RecordingCatalogRepository(context, crypto, database)

    private fun writeFixture(gaps: List<RecordingGapEntity>? = null) {
        sessionDirectory.mkdirs()
        val session = SessionSidecar(
            sessionId = sessionId,
            startedWallTimeMillis = STARTED_AT,
            startedElapsedRealtimeNanos = STARTED_ELAPSED,
            timeZoneId = "UTC",
            state = PersistedSessionState.STOPPED,
            endedWallTimeMillis = STARTED_AT + 1_000,
        )
        val audioFile = File(sessionDirectory, "segment-000001.aac").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val segment = SegmentSidecar(
            sessionId = sessionId,
            segmentIndex = 1,
            fileName = audioFile.name,
            sessionStartedWallTimeMillis = STARTED_AT,
            sessionStartedElapsedRealtimeNanos = STARTED_ELAPSED,
            sessionTimeZoneId = "UTC",
            startWallTimeMillis = STARTED_AT,
            startElapsedRealtimeNanos = STARTED_ELAPSED,
            timeZoneId = "UTC",
            sampleCount = 16_000,
            sampleRateHz = 16_000,
            durationMillis = 1_000,
            byteCount = audioFile.length(),
            sha256 = DurableFileOperations.sha256(audioFile),
        )
        DurableFileOperations.writeAtomically(
            File(sessionDirectory, "session.json"),
            RecordingMetadataCodec.encode(session),
        )
        DurableFileOperations.writeAtomically(
            File(sessionDirectory, "segment-000001.json"),
            RecordingMetadataCodec.encode(segment),
        )
        gaps?.let {
            DurableFileOperations.writeAtomically(
                File(sessionDirectory, "gaps.json"),
                RecordingMetadataCodec.encode(
                    RecordingGapsSidecar(
                        sessionId = sessionId,
                        gaps = it.map { gap -> gap.toRecord() },
                    ),
                ),
            )
        }
    }

    private fun gap() = RecordingGapEntity(
        gapId = UUID.randomUUID().toString(),
        sessionId = sessionId,
        startElapsedRealtimeNanos = STARTED_ELAPSED + 10_000_000L,
        endElapsedRealtimeNanos = STARTED_ELAPSED + 20_000_000L,
        reason = RecordingGapReason.SILENCED,
        detectedBy = "test",
        recovered = true,
    )

    private fun RecordingGapEntity.toRecord() = RecordingGapRecord(
        gapId = gapId,
        startElapsedRealtimeNanos = startElapsedRealtimeNanos,
        endElapsedRealtimeNanos = endElapsedRealtimeNanos,
        reason = reason.name,
        detectedBy = detectedBy,
        recovered = recovered,
    )

    private companion object {
        const val MIGRATION_ID = "legacy-sidecars-to-encrypted-v1"
        const val STARTED_AT = 1_735_000_000_000L
        const val STARTED_ELAPSED = 10_000_000_000L
    }
}
