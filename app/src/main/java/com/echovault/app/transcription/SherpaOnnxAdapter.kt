package com.echovault.app.transcription

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OfflineStream
import java.io.File

internal object SherpaOnnxAdapter {
    fun validator(assetManager: AssetManager): ModelImportValidator =
        ModelImportValidator { model, filesByPath ->
            val recognizer = createRecognizer(
                assetManager = assetManager,
                adapter = model.adapter,
                languageTags = model.languageTags,
                filesByPath = filesByPath,
            )
            recognizer.release()
        }

    fun recognizer(
        assetManager: AssetManager,
        model: InstalledModelRecord,
        filesByPath: Map<String, File>,
    ): SpeechRecognizer =
        SherpaSpeechRecognizer(
            recognizer = createRecognizer(
                assetManager = assetManager,
                adapter = model.adapter,
                languageTags = model.languageTags,
                filesByPath = filesByPath,
            ),
            fallbackLanguageTag = model.languageTags.singleOrNull(),
        )

    private fun createRecognizer(
        assetManager: AssetManager,
        adapter: ModelAdapterType,
        languageTags: List<String>,
        filesByPath: Map<String, File>,
    ): OfflineRecognizer {
        val files = filesByPath.mapValues { (_, file) -> file.canonicalPath }
        val tokenPath = files.entries.singleOrNull { it.key.endsWith("tokens.txt") }?.value
            ?: throw IllegalArgumentException("Model tokens file is missing.")
        val modelConfig = OfflineModelConfig().apply {
            tokens = tokenPath
            provider = "cpu"
            numThreads = RECOGNIZER_THREAD_COUNT
            when (adapter) {
                ModelAdapterType.SHERPA_NEMO_CTC -> {
                    val modelPath = files.entries.singleOrNull {
                        it.key.substringAfterLast('/').matches(Regex("model(?:\\.int8)?\\.onnx"))
                    }?.value ?: throw IllegalArgumentException("NeMo CTC model file is missing.")
                    nemo = OfflineNemoEncDecCtcModelConfig().apply {
                        model = modelPath
                    }
                }
                ModelAdapterType.SHERPA_WHISPER -> {
                    val encoderPath = files.entries.singleOrNull {
                        it.key.endsWith("-encoder.int8.onnx")
                    }?.value ?: throw IllegalArgumentException("Whisper encoder file is missing.")
                    val decoderPath = files.entries.singleOrNull {
                        it.key.endsWith("-decoder.int8.onnx")
                    }?.value ?: throw IllegalArgumentException("Whisper decoder file is missing.")
                    whisper = OfflineWhisperModelConfig().apply {
                        encoder = encoderPath
                        decoder = decoderPath
                        language = ""
                        task = "transcribe"
                        enableTokenTimestamps = true
                        enableSegmentTimestamps = true
                    }
                }
            }
        }
        require(languageTags.isNotEmpty()) { "Model language metadata is missing." }
        val featureConfig = FeatureConfig().apply {
            sampleRate = INPUT_SAMPLE_RATE_HZ
            featureDim = FEATURE_DIMENSION
        }
        val recognizerConfig = OfflineRecognizerConfig().apply {
            featConfig = featureConfig
            this.modelConfig = modelConfig
        }
        return OfflineRecognizer(assetManager, recognizerConfig)
    }

    private class SherpaSpeechRecognizer(
        private val recognizer: OfflineRecognizer,
        private val fallbackLanguageTag: String?,
    ) : SpeechRecognizer, AutoCloseable {
        override suspend fun transcribe(pcm: FloatArray, sampleRateHz: Int): List<RecognizedSpan> {
            require(sampleRateHz == INPUT_SAMPLE_RATE_HZ) {
                "Speech recognizer input must be 16 kHz mono PCM."
            }
            if (pcm.isEmpty()) return emptyList()
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(pcm, sampleRateHz)
                recognizer.decode(stream)
                val result = recognizer.getResult(stream)
                val text = result.text.trim()
                if (text.isEmpty()) return emptyList()
                return listOf(
                    RecognizedSpan(
                        startOffsetMillis = 0,
                        endOffsetMillis = pcm.size.toLong() * 1_000L / sampleRateHz,
                        text = text,
                        languageTag = result.lang.takeIf(String::isNotBlank) ?: fallbackLanguageTag,
                    ),
                )
            } finally {
                stream.release()
            }
        }

        override fun close() {
            recognizer.release()
        }
    }

    private const val INPUT_SAMPLE_RATE_HZ = 16_000
    private const val FEATURE_DIMENSION = 80
    private const val RECOGNIZER_THREAD_COUNT = 2
}
