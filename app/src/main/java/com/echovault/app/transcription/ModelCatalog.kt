package com.echovault.app.transcription

import android.content.Context
import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class BundledModelCatalog(
    val schemaVersion: Int,
    val models: List<ModelCatalogEntry>,
)

@Serializable
internal data class ModelCatalogEntry(
    val id: String,
    val displayName: String,
    val adapter: ModelAdapterType,
    val languageTags: List<String>,
    val licenseId: String,
    val licenseUrl: String,
    val sourcePageUrl: String,
    val approximateSizeBytes: Long,
    val expectedFiles: List<String>,
)

@Serializable
internal enum class ModelAdapterType {
    @SerialName("sherpa-nemo-ctc")
    SHERPA_NEMO_CTC,

    @SerialName("sherpa-whisper")
    SHERPA_WHISPER,
}

internal object ModelCatalog {
    private val json = Json { ignoreUnknownKeys = false }

    fun load(context: Context): List<ModelCatalogEntry> {
        val catalog = try {
            context.assets.open(CATALOG_ASSET).bufferedReader().use {
                json.decodeFromString(BundledModelCatalog.serializer(), it.readText())
            }
        } catch (exception: Exception) {
            throw IOException("The bundled transcription model catalog is invalid.", exception)
        }
        if (catalog.schemaVersion != CATALOG_SCHEMA_VERSION || catalog.models.isEmpty()) {
            throw IOException("The bundled transcription model catalog version is unsupported.")
        }
        val ids = mutableSetOf<String>()
        catalog.models.forEach { model ->
            validate(model)
            if (!ids.add(model.id)) throw IOException("The model catalog contains duplicate IDs.")
        }
        return catalog.models
    }

    fun validate(model: ModelCatalogEntry) {
        require(model.id.matches(Regex("[a-z0-9][a-z0-9-]{1,63}"))) {
            "Model ID is invalid."
        }
        require(model.displayName.isNotBlank() && model.languageTags.isNotEmpty())
        require(model.licenseId.matches(Regex("[A-Za-z0-9.+-]{2,64}")))
        require(model.licenseUrl.startsWith("https://"))
        require(model.sourcePageUrl.startsWith("https://"))
        require(model.approximateSizeBytes > 0)
        require(model.expectedFiles.isNotEmpty() && model.expectedFiles.distinct().size == model.expectedFiles.size)
        model.expectedFiles.forEach(::validateRepositoryPath)

        val fileNames = model.expectedFiles.map { it.substringAfterLast('/') }
        when (model.adapter) {
            ModelAdapterType.SHERPA_NEMO_CTC -> {
                require(fileNames.count { it.matches(Regex("model(?:\\.int8)?\\.onnx")) } == 1)
                require(fileNames.count { it == "tokens.txt" } == 1)
                require(fileNames.size == 2) { "NeMo CTC layout must contain only its model and tokens." }
            }
            ModelAdapterType.SHERPA_WHISPER -> {
                require(fileNames.count { it.endsWith("-encoder.int8.onnx") } == 1)
                require(fileNames.count { it.endsWith("-decoder.int8.onnx") } == 1)
                require(fileNames.count { it.endsWith("-tokens.txt") } == 1)
                require(fileNames.size == 3) { "Whisper layout must contain its encoder, decoder, and tokens." }
            }
        }
    }

    internal fun validateRepositoryPath(path: String) {
        require(
            path.isNotBlank() &&
                !path.startsWith("/") &&
                '\\' !in path &&
                path.split('/').none { it.isBlank() || it == "." || it == ".." },
        ) { "Model repository file path is invalid." }
    }

    private const val CATALOG_ASSET = "transcription-models.json"
    private const val CATALOG_SCHEMA_VERSION = 1
}
