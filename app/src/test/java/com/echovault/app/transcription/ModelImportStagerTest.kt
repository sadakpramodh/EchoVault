package com.echovault.app.transcription

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModelImportStagerTest {
    private lateinit var modelsDirectory: File

    @Before
    fun setUp() {
        modelsDirectory = Files.createTempDirectory("echovault-model-import").toFile()
    }

    @After
    fun tearDown() {
        modelsDirectory.deleteRecursively()
    }

    @Test
    fun importHashesFilesRunsAdapterValidationAndPersistsRecord() {
        var validatorCalled = false
        val stager = ModelImportStager(
            modelsDirectory = modelsDirectory,
            validator = ModelImportValidator { _, files ->
                validatorCalled = true
                assertTrue(files.values.all(File::isFile))
            },
            nowMillis = { 100L },
        )

        val record = stager.importModel(
            model = model(),
            incomingFiles = incomingFiles(),
            licenseAccepted = true,
            availableStorageBytes = AVAILABLE_STORAGE_BYTES,
        )

        assertTrue(validatorCalled)
        assertEquals(2, record.files.size)
        assertEquals(sha256(MODEL_BYTES), record.files.single { it.path == "te/model.int8.onnx" }.sha256)
        assertEquals(sha256(TOKEN_BYTES), record.files.single { it.path == "tokens.txt" }.sha256)
        assertEquals(100L, record.importedAtMillis)
        assertEquals(record, stager.installedModels().single())
        assertEquals(
            MODEL_BYTES.toList(),
            File(modelsDirectory, "${model().id}/${record.modelRevision}/te/model.int8.onnx")
                .readBytes()
                .toList(),
        )
    }

    @Test
    fun importRejectsAdapterValidationFailureAndCleansStaging() {
        val stager = ModelImportStager(
            modelsDirectory = modelsDirectory,
            validator = ModelImportValidator { _, _ -> throw IOException("invalid adapter model") },
        )

        assertThrows(IOException::class.java) {
            stager.importModel(model(), incomingFiles(), true, AVAILABLE_STORAGE_BYTES)
        }

        assertTrue(stager.installedModels().isEmpty())
        assertFalse(File(modelsDirectory, ".staging/${model().id}").listFiles()
            ?.any(File::isDirectory) == true)
    }

    @Test
    fun inventoryCanBeReadWithoutAnAdapterButImportIsRejected() {
        val withoutAdapter = ModelImportStager(modelsDirectory)
        assertTrue(withoutAdapter.installedModels().isEmpty())

        assertThrows(IOException::class.java) {
            withoutAdapter.importModel(
                model(),
                incomingFiles(),
                licenseAccepted = true,
                availableStorageBytes = AVAILABLE_STORAGE_BYTES,
            )
        }
        assertTrue(withoutAdapter.installedModels().isEmpty())
    }

    @Test
    fun importRejectsMissingFilesAndDoesNotOpenSelectedStreams() {
        var streamOpened = false
        val files = incomingFiles().dropLast(1).map { file ->
            file.copy(openStream = {
                streamOpened = true
                ByteArrayInputStream(MODEL_BYTES)
            })
        }
        val stager = ModelImportStager(modelsDirectory, ModelImportValidator { _, _ -> })

        assertThrows(IOException::class.java) {
            stager.importModel(model(), files, true, AVAILABLE_STORAGE_BYTES)
        }

        assertFalse(streamOpened)
    }

    @Test
    fun importRequiresLicenceAcceptanceAndEnoughStorageBeforeOpeningFiles() {
        var streamOpened = false
        val files = incomingFiles().map { file ->
            file.copy(openStream = {
                streamOpened = true
                file.openStream()
            })
        }
        val stager = ModelImportStager(modelsDirectory, ModelImportValidator { _, _ -> })

        assertThrows(IOException::class.java) {
            stager.importModel(
                model(),
                files,
                licenseAccepted = false,
                availableStorageBytes = AVAILABLE_STORAGE_BYTES,
            )
        }
        assertThrows(IOException::class.java) {
            stager.importModel(model(), files, licenseAccepted = true, availableStorageBytes = 1)
        }

        assertFalse(streamOpened)
    }

    @Test
    fun deletionIsBlockedWhileTheImportedRevisionIsInUse() {
        val record = ModelImportStager(
            modelsDirectory,
            ModelImportValidator { _, _ -> },
        ).importModel(model(), incomingFiles(), true, AVAILABLE_STORAGE_BYTES)
        val guardedStager = ModelImportStager(
            modelsDirectory,
            ModelImportValidator { _, _ -> },
            useGuard = ModelUseGuard { modelId, revision ->
                modelId == record.modelId && revision == record.modelRevision
            },
        )

        assertThrows(IOException::class.java) { guardedStager.deleteInstalled(record) }
        assertTrue(guardedStager.installedModels().isNotEmpty())
    }

    @Test
    fun installedFilesAreRehashedBeforeRuntimeUse() {
        val stager = ModelImportStager(modelsDirectory, ModelImportValidator { _, _ -> })
        val record = stager.importModel(model(), incomingFiles(), true, AVAILABLE_STORAGE_BYTES)
        val verified = stager.verifiedInstalledFiles(record)

        assertEquals(2, verified.size)
        verified.getValue("te/model.int8.onnx").writeText("tampered")

        assertThrows(IOException::class.java) {
            stager.verifiedInstalledFiles(record)
        }
    }

    private fun model() = ModelCatalogEntry(
        id = "test-model",
        displayName = "Test model",
        adapter = ModelAdapterType.SHERPA_NEMO_CTC,
        languageTags = listOf("te"),
        licenseId = "MIT",
        licenseUrl = "https://example.test/license",
        sourcePageUrl = "https://example.test/model",
        approximateSizeBytes = 16,
        expectedFiles = listOf("te/model.int8.onnx", "tokens.txt"),
    )

    private fun incomingFiles() = listOf(
        IncomingModelFile("te/model.int8.onnx", MODEL_BYTES.size.toLong()) {
            ByteArrayInputStream(MODEL_BYTES)
        },
        IncomingModelFile("tokens.txt", TOKEN_BYTES.size.toLong()) {
            ByteArrayInputStream(TOKEN_BYTES)
        },
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private val MODEL_BYTES = "small fake model".toByteArray()
        private val TOKEN_BYTES = "tokens".toByteArray()
        private const val AVAILABLE_STORAGE_BYTES = 1L * 1024 * 1024 * 1024
    }
}
