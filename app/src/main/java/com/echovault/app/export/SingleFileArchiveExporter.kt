package com.echovault.app.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.echovault.app.crypto.SessionCrypto
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal data class ArchiveExportResult(
    val fileName: String,
    val sha256: String,
    val segmentCount: Int,
    val transcriptCount: Int,
)

internal class SingleFileArchiveExporter(
    private val context: Context,
    private val crypto: SessionCrypto,
    private val keyEnvelope: ByteArray,
    private val nowWallTimeMillis: Long,
) {
    fun export(
        treeUri: Uri,
        archiveName: String,
        sourceSegments: List<ExportSourceSegment>,
        sourceGaps: List<ExportSourceGap>,
        encryptedBundle: Boolean,
        includeM4aCopy: Boolean,
        sourceTranscripts: List<ExportSourceTranscript>,
    ): ArchiveExportResult {
        require(archiveName.matches(Regex("[A-Za-z0-9._-]{1,100}\\.zip")))
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Selected archive folder is unavailable.")
        if (!root.isDirectory) throw IOException("Select a folder for the day archive.")
        val outputFile = root.createFile("application/zip", archiveName)
            ?: throw IOException("Unable to create the day archive.")
        val staging = File(context.cacheDir, "day-archive-${UUID.randomUUID()}")
        if (!staging.mkdirs()) {
            outputFile.delete()
            throw IOException("Unable to prepare the day archive for verification.")
        }
        try {
            val exportResult = ExportManager(
                target = FileExportTarget(staging),
                crypto = crypto,
                keyEnvelope = keyEnvelope,
                nowWallTimeMillis = nowWallTimeMillis,
            ).export(
                sourceSegments,
                sourceGaps,
                encryptedBundle,
                includeM4aCopy,
                sourceTranscripts,
            )
            val stagedFiles = staging.walkTopDown()
                .filter(File::isFile)
                .associateBy { it.relativeTo(staging).invariantSeparatorsPath }
            val expectedEntries = stagedFiles.mapValues { (_, file) ->
                file.length() to file.sha256()
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val output = context.contentResolver.openOutputStream(outputFile.uri, "w")
                ?: throw IOException("Unable to write the day archive.")
            ZipOutputStream(DigestOutputStream(output, digest)).use { zip ->
                val rootPath = staging.canonicalFile.toPath()
                staging.walkTopDown()
                    .filter(File::isFile)
                    .sortedBy { it.relativeTo(staging).invariantSeparatorsPath }
                    .forEach { file ->
                        val canonical = file.canonicalFile.toPath()
                        if (!canonical.startsWith(rootPath)) {
                            throw IOException("Archive source escaped its temporary directory.")
                        }
                        val entryName = file.relativeTo(staging).invariantSeparatorsPath
                        zip.putNextEntry(ZipEntry(entryName))
                        file.inputStream().buffered().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }
            verifyZip(outputFile.uri, expectedEntries)
            val expectedSha256 = digest.digest().toHex()
            val actualSha256 = MessageDigest.getInstance("SHA-256").let { verifier ->
                val input = context.contentResolver.openInputStream(outputFile.uri)
                    ?: throw IOException("Unable to verify the saved day archive.")
                DigestInputStream(input, verifier).use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (stream.read(buffer) >= 0) Unit
                }
                verifier.digest().toHex()
            }
            if (actualSha256 != expectedSha256) {
                throw IOException("The saved day archive failed SHA-256 verification.")
            }
            return ArchiveExportResult(
                fileName = outputFile.name ?: archiveName,
                sha256 = actualSha256,
                segmentCount = exportResult.segmentCount,
                transcriptCount = exportResult.transcriptCount,
            )
        } catch (exception: Exception) {
            outputFile.delete()
            throw exception
        } finally {
            if (staging.exists() && !staging.deleteRecursively()) {
                throw IOException("Temporary day archive files could not be removed.")
            }
        }
    }

    private fun verifyZip(uri: Uri, expectedEntries: Map<String, Pair<Long, String>>) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to read the saved day archive.")
        val foundEntries = mutableSetOf<String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || entry.name !in expectedEntries || !foundEntries.add(entry.name)) {
                    throw IOException("The saved day archive contains an unexpected or duplicate entry.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var byteCount = 0L
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    byteCount += read
                }
                val actualHash = digest.digest().toHex()
                val expected = expectedEntries.getValue(entry.name)
                if (byteCount != expected.first || actualHash != expected.second) {
                    throw IOException("Day archive content failed verification.")
                }
                zip.closeEntry()
            }
        }
        if (foundEntries != expectedEntries.keys) {
            throw IOException("The saved day archive is missing expected files.")
        }
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}
