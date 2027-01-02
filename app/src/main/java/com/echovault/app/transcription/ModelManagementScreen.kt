package com.echovault.app.transcription

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.recordAppDiagnostic
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.storage.RecordingCatalogRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ModelManagementScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<ModelCatalogEntry>>(emptyList()) }
    var installed by remember { mutableStateOf<List<InstalledModelRecord>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var activeModel by remember { mutableStateOf<ModelCatalogEntry?>(null) }
    var deleteModel by remember { mutableStateOf<InstalledModelRecord?>(null) }
    var acceptLicense by remember { mutableStateOf(false) }
    var showLicense by remember { mutableStateOf(false) }
    var showPickerChoice by remember { mutableStateOf(false) }
    var importingModelId by remember { mutableStateOf<String?>(null) }
    var expandedModelId by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun reloadInventory() {
        val loaded = withContext(Dispatchers.IO) {
            ModelCatalog.load(context) to
                ModelImportStager(File(context.filesDir, MODELS_DIRECTORY)).installedModels()
        }
        models = loaded.first
        installed = loaded.second
    }

    fun completeImport(model: ModelCatalogEntry, sourceProvider: () -> List<IncomingModelFile>) {
        scope.launch {
            importingModelId = model.id
            error = null
            try {
                installed = withContext(Dispatchers.IO) {
                    val availableStorageBytes = StatFs(context.filesDir.absolutePath).availableBytes
                    val stager = createModelStager(context)
                    stager.importModel(
                        model = model,
                        incomingFiles = sourceProvider(),
                        licenseAccepted = true,
                        availableStorageBytes = availableStorageBytes,
                    )
                    stager.installedModels()
                }
                activeModel = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                recordAppDiagnostic(
                    context,
                    DiagnosticComponent.MODEL,
                    DiagnosticEvent.MODEL_IMPORT_FAILED,
                    failure = exception,
                )
                Log.e("EchoVaultModels", "Model import failed: ${exception.javaClass.simpleName}")
                error = exception.message ?: "The selected model could not be imported."
            } finally {
                importingModelId = null
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        val model = activeModel
        if (uri == null || model == null) {
            activeModel = null
        } else {
            completeImport(model) { incomingFilesFromFolder(context, model, uri) }
        }
    }
    val filesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val model = activeModel
        if (uris.isEmpty() || model == null) {
            activeModel = null
        } else {
            completeImport(model) { incomingFilesFromDocuments(context, model, uris) }
        }
    }

    LaunchedEffect(context) {
        try {
            reloadInventory()
        } catch (exception: Exception) {
            recordAppDiagnostic(
                context,
                DiagnosticComponent.MODEL,
                DiagnosticEvent.MODEL_CATALOG_LOAD_FAILED,
                failure = exception,
            )
            Log.e("EchoVaultModels", "Model catalog load failed: ${exception.javaClass.simpleName}")
            error = "The model catalog or installed-model inventory could not be loaded."
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.semantics { contentDescription = "Back" },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Speech models", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${installed.size} imported · ${models.size} available",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        "EchoVault never downloads model weights. Download them on this device, then import the files here. Imported models stay in app-private storage.",
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            error?.let { message ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Text(
                        message,
                        modifier = Modifier.padding(14.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            if (importingModelId != null) {
                Text(
                    "Validating and importing model files…",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            models.forEach { model ->
                val installedRecord = installed.firstOrNull { it.modelId == model.id }
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(model.displayName, style = MaterialTheme.typography.titleLarge)
                            Text(
                                "${model.adapter.name.lowercase()} · ${model.languageTags.joinToString()}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            "Approx. ${formatBytes(model.approximateSizeBytes)} · ${model.licenseId} licence",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                "Required files · ${model.expectedFiles.joinToString()}",
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    openSourcePage(context, model.licenseUrl) { error = it }
                                },
                                enabled = importingModelId == null,
                            ) {
                                Text("View licence")
                            }
                        }
                        if (installedRecord == null) {
                            Text(
                                "Import a speech model first to enable transcription.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "Imported · ${installedRecord.files.size} verified file(s)",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                TextButton(
                                    onClick = {
                                        expandedModelId = if (expandedModelId == model.id) null else model.id
                                    },
                                    modifier = Modifier.align(Alignment.Start),
                                ) {
                                    Text(
                                        if (expandedModelId == model.id) {
                                            "Hide verification details"
                                        } else {
                                            "Show verification details"
                                        },
                                    )
                                    Icon(
                                        if (expandedModelId == model.id) {
                                            Icons.Outlined.ExpandLess
                                        } else {
                                            Icons.Outlined.ExpandMore
                                        },
                                        contentDescription = null,
                                    )
                                }
                            }
                            if (expandedModelId == model.id) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    SelectionContainer {
                                        Column(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                "Revision · ${installedRecord.modelRevision}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                            installedRecord.files.forEach { file ->
                                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        "${file.path} · ${formatBytes(file.sizeBytes)}",
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                    Text(
                                                        "SHA-256 · ${file.sha256}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontFamily = FontFamily.Monospace,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    openSourcePage(context, model.sourcePageUrl) { error = it }
                                },
                                modifier = Modifier.weight(1f),
                                enabled = importingModelId == null,
                            ) {
                                Text("Open model page")
                            }
                            if (installedRecord == null) {
                                Button(
                                    onClick = {
                                        activeModel = model
                                        acceptLicense = false
                                        showLicense = true
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = importingModelId == null,
                                ) {
                                    Text("Import model")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { deleteModel = installedRecord },
                                    modifier = Modifier.weight(1f),
                                    enabled = importingModelId == null,
                                ) {
                                    Icon(Icons.Outlined.Delete, contentDescription = null)
                                    Text("Delete")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLicense) {
        val model = activeModel
        if (model != null) {
            AlertDialog(
                onDismissRequest = {
                    showLicense = false
                    activeModel = null
                },
                title = { Text("Review model licence") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${model.displayName} is provided under ${model.licenseId}.")
                        Text("Review the licence before importing: ${model.licenseUrl}")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = acceptLicense,
                                    role = Role.Checkbox,
                                    onValueChange = { acceptLicense = it },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = acceptLicense,
                                onCheckedChange = null,
                            )
                            Text("I accept the ${model.licenseId} licence terms.")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = acceptLicense,
                        onClick = {
                            showLicense = false
                            showPickerChoice = true
                        },
                    ) { Text("Continue") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showLicense = false
                            activeModel = null
                        },
                    ) { Text("Cancel") }
                },
            )
        }
    }

    if (showPickerChoice) {
        AlertDialog(
            onDismissRequest = {
                showPickerChoice = false
                activeModel = null
            },
            title = { Text("Choose model files") },
            text = { Text("Select the downloaded model folder or its required files.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPickerChoice = false
                        folderPicker.launch(null)
                    },
                ) { Text("Choose folder") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showPickerChoice = false
                        filesPicker.launch(arrayOf("*/*"))
                    },
                ) { Text("Select files") }
            },
        )
    }

    deleteModel?.let { record ->
        AlertDialog(
            onDismissRequest = { deleteModel = null },
            title = { Text("Delete imported model?") },
            text = {
                Text(
                    "Delete ${record.displayName} from app-private storage? " +
                        "Active transcription jobs prevent deletion.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteModel = null
                        scope.launch {
                            try {
                                val updated = withContext(Dispatchers.IO) {
                                    createModelStager(context).apply { deleteInstalled(record) }.installedModels()
                                }
                                installed = updated
                                error = null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (exception: Exception) {
                                recordAppDiagnostic(
                                    context,
                                    DiagnosticComponent.MODEL,
                                    DiagnosticEvent.MODEL_DELETE_FAILED,
                                    failure = exception,
                                )
                                Log.e("EchoVaultModels", "Model deletion failed: ${exception.javaClass.simpleName}")
                                error = exception.message ?: "The model could not be deleted."
                            }
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteModel = null }) { Text("Cancel") }
            },
        )
    }
}

private fun createModelStager(context: Context): ModelImportStager {
    val keyManager = LocalKeyManager(File(context.filesDir, "keys/recording-keyset.json"))
    val repository = keyManager.unlockWithDeviceKey()?.let { crypto ->
        RecordingCatalogRepository(context.applicationContext, crypto)
    }
    return ModelImportStager(
        modelsDirectory = File(context.filesDir, MODELS_DIRECTORY),
        validator = SherpaOnnxAdapter.validator(),
        useGuard = ModelUseGuard { modelId, revision ->
            repository?.hasActiveTranscriptionJob(modelId, revision) ?: true
        },
    )
}

private fun incomingFilesFromFolder(
    context: Context,
    model: ModelCatalogEntry,
    uri: Uri,
): List<IncomingModelFile> {
    persistReadPermission(context, uri)
    val root = DocumentFile.fromTreeUri(context, uri)
        ?: throw IOException("The selected folder is unavailable.")
    return model.expectedFiles.map { relativePath ->
        val components = relativePath.split('/')
        var current = root
        components.forEachIndexed { index, component ->
            current = current.findFile(component)
                ?: throw IOException("The selected folder is missing $relativePath.")
            if (index < components.lastIndex && !current.isDirectory) {
                throw IOException("The selected model folder layout is invalid.")
            }
        }
        if (!current.isFile) throw IOException("The selected model file is unavailable.")
        incomingFile(context, relativePath, current.uri, current.length())
    }
}

private fun incomingFilesFromDocuments(
    context: Context,
    model: ModelCatalogEntry,
    uris: List<Uri>,
): List<IncomingModelFile> {
    val selectedNames = uris.map { uri -> queryDisplayName(context, uri) }
    val relativePaths = mapSelectedModelFileNames(model.expectedFiles, selectedNames)
    return uris.mapIndexed { index, uri ->
        persistReadPermission(context, uri)
        incomingFile(context, relativePaths[index], uri, querySize(context, uri))
    }
}

internal fun mapSelectedModelFileNames(
    expectedFiles: List<String>,
    selectedNames: List<String>,
): List<String> {
    val pathsByName = expectedFiles.associateBy { it.substringAfterLast('/') }
    if (pathsByName.size != expectedFiles.size ||
        selectedNames.size != expectedFiles.size ||
        selectedNames.distinct().size != selectedNames.size
    ) {
        throw IOException("Select exactly the required, uniquely named model files.")
    }
    return selectedNames.map { name ->
        pathsByName[name] ?: throw IOException("Selected file $name is not part of this model layout.")
    }
}

private fun incomingFile(
    context: Context,
    relativePath: String,
    uri: Uri,
    reportedSize: Long,
) = IncomingModelFile(
    relativePath = relativePath,
    reportedSizeBytes = reportedSize.takeIf { it > 0 },
) {
    context.contentResolver.openInputStream(uri)
        ?: throw IOException("The selected model file could not be opened.")
}

private fun persistReadPermission(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (exception: SecurityException) {
        throw IOException("EchoVault could not retain permission to read the selected model files.", exception)
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) return cursor.getString(index)
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: throw IOException("A selected file has no name.")
}

private fun querySize(context: Context, uri: Uri): Long {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index >= 0) return cursor.getLong(index)
        }
    }
    return -1L
}

private fun openSourcePage(context: Context, url: String, onError: (String) -> Unit) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (exception: Exception) {
        onError("The model page could not be opened in a browser.")
    }
}

private fun formatBytes(bytes: Long): String =
    if (bytes >= 1_000_000_000) {
        "%.1f GB".format(bytes / 1_000_000_000.0)
    } else {
        "%.0f MB".format(bytes / 1_000_000.0)
    }

private const val MODELS_DIRECTORY = "models"
