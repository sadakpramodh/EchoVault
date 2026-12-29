package com.echovault.app.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

internal interface ExportTarget {
    val folderName: String
    fun openOutput(relativePath: String, mimeType: String): OutputStream
    fun openMuxerOutput(relativePath: String, mimeType: String): ExportMuxerOutput
    fun openInput(relativePath: String): InputStream
}

internal class FileExportTarget(private val root: File) : ExportTarget {
    override val folderName: String
        get() = root.name

    init {
        if (!root.exists() && !root.mkdirs()) {
            throw IOException("Unable to create the export directory.")
        }
        if (!root.isDirectory) throw IOException("Export destination is not a directory.")
    }

    override fun openOutput(relativePath: String, mimeType: String): OutputStream {
        val file = createDestinationFile(relativePath)
        return FileOutputStream(file, false)
    }

    override fun openMuxerOutput(relativePath: String, mimeType: String): ExportMuxerOutput {
        val output = FileOutputStream(createDestinationFile(relativePath), false)
        return object : ExportMuxerOutput {
            override val fileDescriptor: FileDescriptor = output.fd
            override fun close() = output.close()
        }
    }

    override fun openInput(relativePath: String): InputStream {
        val file = resolve(relativePath)
        if (!file.isFile) throw IOException("Exported file is unavailable for verification.")
        return FileInputStream(file)
    }

    private fun resolve(relativePath: String): File {
        val components = validateRelativePath(relativePath)
        val rootPath = root.canonicalFile.toPath()
        val file = components.fold(root) { parent, child -> File(parent, child) }.canonicalFile
        if (!file.toPath().startsWith(rootPath)) {
            throw IOException("Export path escapes the selected destination.")
        }
        return file
    }

    private fun createDestinationFile(relativePath: String): File {
        val file = resolve(relativePath)
        val parent = file.parentFile ?: throw IOException("Export file path has no parent directory.")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Unable to create an export subdirectory.")
        }
        if (file.exists()) throw IOException("Export destination already contains ${file.name}.")
        return file
    }
}

internal class SafExportTarget(
    context: Context,
    treeUri: Uri,
) : ExportTarget {
    private val contentResolver = context.contentResolver
    private val exportDirectory: DocumentFile

    override val folderName: String
        get() = exportDirectory.name ?: "EchoVault export"

    init {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IOException("Selected export folder is unavailable.")
        if (!tree.isDirectory) throw IOException("Select a folder for the EchoVault export.")
        exportDirectory = tree.createDirectory("EchoVault-${UUID.randomUUID()}")
            ?: throw IOException("Unable to create an EchoVault export folder.")
    }

    override fun openOutput(relativePath: String, mimeType: String): OutputStream {
        val file = createDocument(relativePath, mimeType)
        return contentResolver.openOutputStream(file.uri, "w")
            ?: throw IOException("Unable to open exported file ${file.name} for writing.")
    }

    override fun openMuxerOutput(relativePath: String, mimeType: String): ExportMuxerOutput {
        val file = createDocument(relativePath, mimeType)
        val descriptor = contentResolver.openFileDescriptor(file.uri, "rw")
            ?: throw IOException("Unable to open exported file ${file.name} for M4A muxing.")
        return object : ExportMuxerOutput {
            override val fileDescriptor: FileDescriptor = descriptor.fileDescriptor
            override fun close() = descriptor.close()
        }
    }

    override fun openInput(relativePath: String): InputStream {
        val components = validateRelativePath(relativePath)
        var document = exportDirectory
        components.forEachIndexed { index, component ->
            document = document.findFile(component)
                ?: throw IOException("Exported file $relativePath is missing during verification.")
            if (index != components.lastIndex && !document.isDirectory) {
                throw IOException("Export path is not a directory during verification.")
            }
        }
        return contentResolver.openInputStream(document.uri)
            ?: throw IOException("Unable to read exported file $relativePath for verification.")
    }

    private fun createDocument(relativePath: String, mimeType: String): DocumentFile {
        val components = validateRelativePath(relativePath)
        var directory = exportDirectory
        components.dropLast(1).forEach { component ->
            directory = directory.findFile(component)
                ?: directory.createDirectory(component)
                ?: throw IOException("Unable to create an export subdirectory.")
        }
        val fileName = components.last()
        if (directory.findFile(fileName) != null) {
            throw IOException("Export destination already contains $fileName.")
        }
        return directory.createFile(mimeType, fileName)
            ?: throw IOException("Unable to create exported file $fileName.")
    }

}

private fun validateRelativePath(relativePath: String): List<String> {
    val components = relativePath.split('/')
    if (components.isEmpty() || components.any { component ->
            component.isBlank() || component == "." || component == ".." ||
                !SAFE_COMPONENT.matches(component)
        }
    ) {
        throw IOException("Invalid relative export path.")
    }
    return components
}

private val SAFE_COMPONENT = Regex("[A-Za-z0-9._-]+")
