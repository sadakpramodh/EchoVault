package com.echovault.app.crypto

import java.nio.charset.StandardCharsets

internal object RecordingAssociatedData {
    fun segment(sessionId: String, fileName: String): ByteArray =
        "com.echovault:segment:v1:$sessionId:$fileName".toByteArray(StandardCharsets.UTF_8)

    fun metadata(sessionId: String, fileName: String): ByteArray =
        "com.echovault:metadata:v1:$sessionId:$fileName".toByteArray(StandardCharsets.UTF_8)

    fun metadataReadCandidates(sessionId: String, encryptedFileName: String): List<ByteArray> {
        val current = metadata(sessionId, encryptedFileName)
        if (!encryptedFileName.endsWith(".ev")) return listOf(current)
        return listOf(current, metadata(sessionId, encryptedFileName.removeSuffix(".ev")))
    }
}
