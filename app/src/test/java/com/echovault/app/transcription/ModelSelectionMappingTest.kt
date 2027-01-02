package com.echovault.app.transcription

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelSelectionMappingTest {
    @Test
    fun mapsMultiFilePickerNamesBackToCatalogRelativePaths() {
        assertEquals(
            listOf("tokens.txt", "te/model.int8.onnx"),
            mapSelectedModelFileNames(
                expectedFiles = listOf("te/model.int8.onnx", "tokens.txt"),
                selectedNames = listOf("tokens.txt", "model.int8.onnx"),
            ),
        )
    }

    @Test
    fun rejectsMissingExtraDuplicateAndUnknownFiles() {
        val expected = listOf("te/model.int8.onnx", "tokens.txt")

        listOf(
            listOf("tokens.txt"),
            listOf("model.int8.onnx", "tokens.txt", "extra.bin"),
            listOf("tokens.txt", "tokens.txt"),
            listOf("model.int8.onnx", "wrong.bin"),
        ).forEach { selected ->
            assertThrows(IOException::class.java) {
                mapSelectedModelFileNames(expected, selected)
            }
        }
    }

    @Test
    fun rejectsCatalogPathsThatCannotBeDisambiguatedByFileName() {
        assertThrows(IOException::class.java) {
            mapSelectedModelFileNames(
                expectedFiles = listOf("first/model.onnx", "second/model.onnx"),
                selectedNames = listOf("model.onnx", "model.onnx"),
            )
        }
    }
}
