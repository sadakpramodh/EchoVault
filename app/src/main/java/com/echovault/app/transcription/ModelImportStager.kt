package com.echovault.app.transcription

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class IncomingModelFile(
    val relativePath: String,
    val reportedSizeBytes: Long?,
    val openStream: () -> InputStream,
)

internal fun interface ModelImportValidator {
    fun validate(model: ModelCatalogEntry, filesByPath: Map<String, File>)
}

@Serializable
internal data class InstalledModelRecord(
    val schemaVersion: Int = 1,
    val modelId: String,
    val displayName: String,
    val adapter: ModelAdapterType,
    val languageTags: List<String>,
    val licenseId: String,
    val licenseUrl: String,
    val sourcePageUrl: String,
    val modelRevision: String,
    val importedAtMillis: Long,
    val files: List<InstalledModelFile>,
)

@Serializable
internal data class InstalledModelFile(
    val path: String,
    val sizeBytes: Long,
    val sha256: String,
)

internal fun List<InstalledModelRecord>.preferredTranscriptionModel(): InstalledModelRecord? =
    firstOrNull { it.modelId == "whisper-base-multilingual" }
        ?: maxByOrNull(InstalledModelRecord::importedAtMillis)

internal fun interface ModelUseGuard {
    fun isInUse(modelId: String, revision: String): Boolean
}

internal class ModelImportStager(
    private val modelsDirectory: File,
    private val validator: ModelImportValidator? = null,
    private val useGuard: ModelUseGuard = ModelUseGuard { _, _ -> false },
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = false }

    fun importModel(
        model: ModelCatalogEntry,
        incomingFiles: List<IncomingModelFile>,
        licenseAccepted: Boolean,
        availableStorageBytes: Long,
    ): InstalledModelRecord {
        ModelCatalog.validate(model)
        val modelValidator = validator
            ?: throw IOException("A compatible speech-model adapter is not available.")
        if (!licenseAccepted) throw IOException("Accept the model licence before importing files.")
        if (availableStorageBytes < 0) throw IllegalArgumentException("Available storage is invalid.")
        validateSelectedLayout(model, incomingFiles)

        val knownSizes = incomingFiles.mapNotNull(IncomingModelFile::reportedSizeBytes)
        if (knownSizes.any { it < 0 }) throw IOException("A selected model file has an invalid size.")
        val knownTotal = knownSizes.sumOrNull()
            ?: throw IOException("Selected model file sizes exceed the supported limit.")
        val estimatedBytes = if (knownSizes.size == incomingFiles.size) {
            maxOf(model.approximateSizeBytes, knownTotal)
        } else {
            model.approximateSizeBytes
        }
        val requiredStorage = estimatedBytes + maxOf(MINIMUM_STORAGE_RESERVE_BYTES, estimatedBytes / 10)
        if (availableStorageBytes < requiredStorage) {
            throw IOException("Not enough free storage to safely import this model.")
        }

        val stage = File(File(File(modelsDirectory, STAGING_DIRECTORY), model.id), UUID.randomUUID().toString())
        if (!stage.mkdirs()) throw IOException("Unable to create a private model import directory.")
        try {
            val filesByPath = linkedMapOf<String, File>()
            val importedFiles = incomingFiles.map { source ->
                val destination = fileUnder(stage, source.relativePath)
                destination.parentFile?.let { parent ->
                    if (!parent.isDirectory && !parent.mkdirs()) {
                        throw IOException("Unable to create a model file directory.")
                    }
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var byteCount = 0L
                source.openStream().buffered().use { input ->
                    FileOutputStream(destination).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            byteCount += count
                            if (byteCount > MAX_MODEL_FILE_BYTES) {
                                throw IOException("A selected model file exceeds the supported size limit.")
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                        output.fd.sync()
                    }
                }
                if (byteCount == 0L ||
                    (source.reportedSizeBytes != null && source.reportedSizeBytes != byteCount)
                ) {
                    throw IOException("A selected model file is empty or changed while importing.")
                }
                filesByPath[source.relativePath] = destination
                InstalledModelFile(
                    path = source.relativePath,
                    sizeBytes = byteCount,
                    sha256 = digest.digest().toLowerHex(),
                )
            }.sortedBy(InstalledModelFile::path)

            modelValidator.validate(model, filesByPath)
            val fingerprint = modelFingerprint(model.id, importedFiles)
            val record = InstalledModelRecord(
                modelId = model.id,
                displayName = model.displayName,
                adapter = model.adapter,
                languageTags = model.languageTags,
                licenseId = model.licenseId,
                licenseUrl = model.licenseUrl,
                sourcePageUrl = model.sourcePageUrl,
                modelRevision = fingerprint,
                importedAtMillis = nowMillis().coerceAtLeast(0),
                files = importedFiles,
            )
            writeRecord(stage, record)

            val destination = installedDirectory(model.id, fingerprint)
            destination.parentFile?.let { parent ->
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw IOException("Unable to create the installed model directory.")
                }
            }
            try {
                Files.move(stage.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (exception: Exception) {
                if (destination.exists()) {
                    val existing = readRecord(File(destination, RECORD_FILE_NAME))
                    if (existing.modelId == record.modelId &&
                        existing.modelRevision == record.modelRevision &&
                        existing.files == record.files
                    ) return existing
                }
                throw IOException("The validated model could not be installed atomically.", exception)
            }
            return record
        } catch (exception: Exception) {
            deleteStagingDirectory(stage)
            throw exception
        }
    }

    fun installedModels(): List<InstalledModelRecord> {
        if (!modelsDirectory.isDirectory) return emptyList()
        val result = mutableListOf<InstalledModelRecord>()
        modelsDirectory.listFiles()?.filter(File::isDirectory)?.forEach { modelDirectory ->
            if (!MODEL_ID_PATTERN.matches(modelDirectory.name)) return@forEach
            modelDirectory.listFiles()?.filter(File::isDirectory)?.forEach { revisionDirectory ->
                if (!SHA256_PATTERN.matches(revisionDirectory.name)) return@forEach
                val recordFile = File(revisionDirectory, RECORD_FILE_NAME)
                if (!recordFile.isFile) return@forEach
                val record = readRecord(recordFile)
                if (record.modelId != modelDirectory.name ||
                    record.modelRevision != revisionDirectory.name
                ) {
                    throw IOException("Installed model record does not match its directory.")
                }
                result += record
            }
        }
        return result.sortedWith(
            compareBy(InstalledModelRecord::modelId)
                .thenByDescending(InstalledModelRecord::importedAtMillis),
        )
    }

    fun verifiedInstalledFiles(record: InstalledModelRecord): Map<String, File> {
        val directory = installedDirectory(record.modelId, record.modelRevision)
        if (readRecord(File(directory, RECORD_FILE_NAME)) != record) {
            throw IOException("Installed model metadata changed; refresh before transcription.")
        }
        if (record.files.isEmpty() ||
            record.files.map(InstalledModelFile::path).distinct().size != record.files.size
        ) {
            throw IOException("Installed model file metadata is invalid.")
        }
        return record.files.associate { expected ->
            try {
                ModelCatalog.validateRepositoryPath(expected.path)
            } catch (exception: IllegalArgumentException) {
                throw IOException("Installed model file path is invalid.", exception)
            }
            val file = fileUnder(directory, expected.path)
            if (!file.isFile || file.length() != expected.sizeBytes ||
                sha256(file) != expected.sha256
            ) {
                throw IOException("An installed model file failed integrity verification.")
            }
            expected.path to file
        }
    }

    fun deleteInstalled(record: InstalledModelRecord) {
        if (useGuard.isInUse(record.modelId, record.modelRevision)) {
            throw IOException("This model is used by an active transcription job.")
        }
        val directory = installedDirectory(record.modelId, record.modelRevision)
        if (readRecord(File(directory, RECORD_FILE_NAME)) != record) {
            throw IOException("Installed model metadata changed; refresh before deleting.")
        }
        deleteTree(directory)
        directory.parentFile?.takeIf { it.isDirectory && it.list()?.isEmpty() == true }?.delete()
    }

    private fun validateSelectedLayout(
        model: ModelCatalogEntry,
        incomingFiles: List<IncomingModelFile>,
    ) {
        if (incomingFiles.isEmpty() ||
            incomingFiles.map(IncomingModelFile::relativePath).distinct().size != incomingFiles.size ||
            incomingFiles.map(IncomingModelFile::relativePath).toSet() != model.expectedFiles.toSet()
        ) {
            throw IOException("Selected files do not match the required model layout.")
        }
        incomingFiles.forEach { source ->
            try {
                ModelCatalog.validateRepositoryPath(source.relativePath)
            } catch (exception: IllegalArgumentException) {
                throw IOException("Selected model contains an invalid file path.", exception)
            }
        }
    }

    private fun modelFingerprint(modelId: String, files: List<InstalledModelFile>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val material = buildString {
            append(modelId.length).append(':').append(modelId)
            files.forEach { file ->
                append(file.path.length).append(':').append(file.path)
                append(file.sizeBytes).append(':').append(file.sha256)
            }
        }
        return digest.digest(material.toByteArray(StandardCharsets.UTF_8)).toLowerHex()
    }

    private fun writeRecord(directory: File, record: InstalledModelRecord) {
        val bytes = json.encodeToString(InstalledModelRecord.serializer(), record)
            .toByteArray(StandardCharsets.UTF_8)
        try {
            val temporary = File(directory, "$RECORD_FILE_NAME.${UUID.randomUUID()}.tmp")
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            atomicMove(temporary, File(directory, RECORD_FILE_NAME))
        } finally {
            bytes.fill(0)
        }
    }

    private fun readRecord(file: File): InstalledModelRecord {
        if (!file.isFile || file.length() > MAX_RECORD_BYTES) {
            throw IOException("Installed model metadata is unavailable.")
        }
        return try {
            json.decodeFromString(InstalledModelRecord.serializer(), file.readText())
        } catch (exception: Exception) {
            throw IOException("Installed model metadata is invalid.", exception)
        }
    }

    private fun installedDirectory(modelId: String, revision: String): File {
        if (!MODEL_ID_PATTERN.matches(modelId) || !SHA256_PATTERN.matches(revision)) {
            throw IOException("Installed model identifier is invalid.")
        }
        return File(File(modelsDirectory, modelId), revision.lowercase())
    }

    private fun fileUnder(parent: File, relativePath: String): File {
        ModelCatalog.validateRepositoryPath(relativePath)
        val root = parent.canonicalFile.toPath()
        val result = File(parent, relativePath).canonicalFile
        if (!result.toPath().startsWith(root)) throw IOException("Model import path escaped private storage.")
        return result
    }

    private fun deleteStagingDirectory(directory: File) {
        if (!directory.exists()) return
        val stagingRoot = File(modelsDirectory, STAGING_DIRECTORY).canonicalFile.toPath()
        val canonical = directory.canonicalFile
        if (!canonical.toPath().startsWith(stagingRoot) || canonical == File(modelsDirectory, STAGING_DIRECTORY).canonicalFile) {
            throw IOException("Refusing to remove a path outside model staging.")
        }
        deleteTree(directory)
    }

    private fun deleteTree(directory: File) {
        val root = modelsDirectory.canonicalFile.toPath()
        val target = directory.canonicalFile
        if (!target.toPath().startsWith(root) || target == modelsDirectory.canonicalFile) {
            throw IOException("Refusing to remove a path outside model storage.")
        }
        target.walkBottomUp().forEach { file ->
            if (!file.delete() && file.exists()) throw IOException("Unable to remove a model file.")
        }
    }

    private fun atomicMove(source: File, destination: File) {
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (exception: Exception) {
            throw IOException("Atomic model import is unavailable.", exception)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toLowerHex()
    }

    private fun List<Long>.sumOrNull(): Long? {
        var total = 0L
        for (value in this) total = try {
            Math.addExact(total, value)
        } catch (_: ArithmeticException) {
            return null
        }
        return total
    }

    private fun ByteArray.toLowerHex(): String =
        joinToString("") { "%02x".format(it) }

    companion object {
        const val RECORD_FILE_NAME = "installed-model.json"
        private const val STAGING_DIRECTORY = ".staging"
        private const val MINIMUM_STORAGE_RESERVE_BYTES = 64L * 1024 * 1024
        private const val MAX_MODEL_FILE_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_RECORD_BYTES = 128 * 1024
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private val MODEL_ID_PATTERN = Regex("[a-z0-9][a-z0-9-]{1,63}")
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
