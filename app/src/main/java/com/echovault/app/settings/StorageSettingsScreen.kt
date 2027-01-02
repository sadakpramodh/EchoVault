package com.echovault.app.settings

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.io.IOException
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StorageSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { EchoVaultPreferences(context) }
    var limitText by rememberSaveable {
        mutableStateOf(preferences.retentionDays()?.toString().orEmpty())
    }
    var remindersEnabled by rememberSaveable { mutableStateOf(preferences.deletionReminderEnabled()) }
    var retentionExpanded by rememberSaveable { mutableStateOf(false) }
    var exportEnabled by rememberSaveable { mutableStateOf(preferences.dailyTranscriptExportEnabled()) }
    var exportFolder by rememberSaveable {
        mutableStateOf(preferences.dailyTranscriptExportFolder()?.toString())
    }
    var exportExpanded by rememberSaveable { mutableStateOf(false) }
    var diaryEnabled by rememberSaveable { mutableStateOf(preferences.aiDiaryEnabled()) }
    var diaryExpanded by rememberSaveable { mutableStateOf(false) }
    var scheduledRemindersExpanded by rememberSaveable { mutableStateOf(false) }
    var scheduledPromptEnabled by rememberSaveable { mutableStateOf(preferences.scheduledDailyPromptEnabled()) }
    var scheduledMinute by rememberSaveable { mutableStateOf(preferences.scheduledDailyPromptMinuteOfDay()) }
    var resumeAfterRestart by rememberSaveable { mutableStateOf(preferences.resumeAfterRestartEnabled()) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var recordingsStorageBytes by rememberSaveable { mutableStateOf<Long?>(null) }
    val exportFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                preferences.setDailyTranscriptExportFolder(uri)
                exportFolder = uri.toString()
                statusMessage = "Export folder saved."
                errorMessage = null
            } catch (exception: SecurityException) {
                errorMessage = "EchoVault could not keep access to that folder. Choose another folder."
                statusMessage = null
            } catch (exception: IOException) {
                errorMessage = "Export folder could not be saved."
                statusMessage = null
            }
        }
    }
    val notificationPermissionRequest = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            try {
                preferences.setScheduledDailyPrompt(true, scheduledMinute)
                scheduledPromptEnabled = true
                ScheduledCapturePromptScheduler(context).schedule()
                errorMessage = null
                statusMessage = "Daily recording reminder enabled."
            } catch (exception: Exception) {
                errorMessage = "The daily recording reminder could not be enabled."
            }
        } else {
            errorMessage = "Allow notifications in Android settings before enabling the daily reminder."
        }
    }
    LaunchedEffect(context) {
        recordingsStorageBytes = withContext(Dispatchers.IO) {
            val sessionsDirectory = File(context.filesDir, "sessions")
            if (sessionsDirectory.isDirectory) {
                sessionsDirectory.walkTopDown().filter(File::isFile).sumOf(File::length)
            } else {
                0L
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to diagnostics")
                }
                Column {
                    Text("Storage and privacy", style = MaterialTheme.typography.headlineSmall)
                    Text("Control how long recordings stay on this device.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Storage, contentDescription = null)
                        Spacer(Modifier.padding(horizontal = 4.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Recording retention", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (retentionExpanded) "Choose when recordings are removed."
                                else retentionSummary(limitText),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SettingsGroupToggle("recording retention", retentionExpanded) {
                            retentionExpanded = !retentionExpanded
                        }
                    }
                    if (retentionExpanded) {
                        Text(
                            "Recording storage used: ${recordingsStorageBytes?.let(::formatStorageBytes) ?: "calculating"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            "Keep everything is the default. If you set a limit, EchoVault will remind you " +
                                "before deletion when notifications are available. Active or recovery-needed " +
                                "recordings are never removed.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = limitText,
                            onValueChange = { value ->
                                limitText = value.filter(Char::isDigit).take(4)
                                statusMessage = null
                                errorMessage = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Keep recordings for (days)") },
                            placeholder = { Text("Leave blank to keep everything") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            supportingText = { Text("Enter 1–3650 days, or leave blank for no automatic deletion.") },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Deletion reminders", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Wait at least 24 hours after a reminder before deleting.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = remindersEnabled,
                                onCheckedChange = {
                                    remindersEnabled = it
                                    statusMessage = null
                                    errorMessage = null
                                },
                            )
                        }
                        Button(
                            onClick = {
                                val days = limitText.toIntOrNull()
                                if (limitText.isNotBlank() && (days == null || days !in 1..3_650)) {
                                    errorMessage = "Choose a whole number from 1 to 3650, or leave the field blank."
                                    statusMessage = null
                                } else {
                                    try {
                                        preferences.setRetentionDays(days)
                                        preferences.setDeletionReminderEnabled(remindersEnabled)
                                        if (days == null) RetentionWorkScheduler(context).cancel()
                                        else RetentionWorkScheduler(context).schedule()
                                        errorMessage = null
                                        statusMessage = if (days == null) {
                                            "Recordings will be kept until you delete them."
                                        } else {
                                            "Retention settings saved."
                                        }
                                    } catch (exception: IOException) {
                                        errorMessage = "Settings could not be saved. Please try again."
                                        statusMessage = null
                                    } catch (exception: IllegalArgumentException) {
                                        errorMessage = exception.message ?: "Retention settings are invalid."
                                        statusMessage = null
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Save retention settings") }
                    }
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Daily transcript export", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (exportExpanded) "Copies completed transcripts to a folder you choose."
                                else if (exportEnabled) "On · ${exportFolderLabel(exportFolder)}"
                                else "Off",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SettingsGroupToggle("daily transcript export", exportExpanded) {
                            exportExpanded = !exportExpanded
                        }
                    }
                    if (exportExpanded) {
                        Text(
                            "Exports are plaintext and leave EchoVault's private storage. Audio is never included. " +
                                "Only transcripts completed after you enable this setting are exported.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = { exportFolderPicker.launch(null) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(if (exportFolder == null) "Choose export folder" else "Change export folder") }
                        Text(
                            exportFolderLabel(exportFolder),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Export transcripts daily", style = MaterialTheme.typography.bodyLarge)
                                Text("Runs in the background when Android allows.", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(
                                checked = exportEnabled,
                                onCheckedChange = { enabled ->
                                    if (enabled && exportFolder == null) {
                                        errorMessage = "Choose a folder before enabling daily export."
                                    } else {
                                        try {
                                            preferences.setDailyTranscriptExportEnabled(enabled)
                                            if (enabled) {
                                                preferences.setDailyTranscriptExportEnabledSinceMillis(
                                                    System.currentTimeMillis().coerceAtLeast(0),
                                                )
                                                preferences.setLastDailyTranscriptExportDate(null)
                                                DailyTranscriptExportScheduler(context).schedule()
                                            } else {
                                                preferences.setDailyTranscriptExportEnabledSinceMillis(null)
                                                preferences.setLastDailyTranscriptExportDate(null)
                                                DailyTranscriptExportScheduler(context).cancel()
                                            }
                                            exportEnabled = enabled
                                            errorMessage = null
                                            statusMessage = if (enabled) "Daily transcript export enabled." else "Daily transcript export disabled."
                                        } catch (exception: Exception) {
                                            errorMessage = exception.message ?: "Daily export settings could not be saved."
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AI Diary", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (diaryExpanded) "Optional, on-device extractive summaries."
                                else if (diaryEnabled) "On · processed only on this device"
                                else "Off",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SettingsGroupToggle("AI Diary", diaryExpanded) {
                            diaryExpanded = !diaryExpanded
                        }
                    }
                    if (diaryExpanded) {
                        Text(
                            "EchoVault selects representative sentences from transcripts on this device. " +
                                "It does not contact an AI service or upload data.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Show extractive diary summaries")
                            Switch(
                                checked = diaryEnabled,
                                onCheckedChange = { enabled ->
                                    try {
                                        preferences.setAiDiaryEnabled(enabled)
                                        diaryEnabled = enabled
                                        errorMessage = null
                                        statusMessage = if (enabled) "AI Diary enabled on this device." else "AI Diary disabled."
                                    } catch (exception: IOException) {
                                        errorMessage = "AI Diary setting could not be saved."
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Scheduled reminders", style = MaterialTheme.typography.titleMedium)
                            Text(
                                scheduledRemindersSummary(
                                    scheduledPromptEnabled,
                                    scheduledMinute,
                                    resumeAfterRestart,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SettingsGroupToggle("scheduled reminders", scheduledRemindersExpanded) {
                            scheduledRemindersExpanded = !scheduledRemindersExpanded
                        }
                    }
                    if (scheduledRemindersExpanded) {
                        Text(
                            "At the chosen time EchoVault posts a notification. Recording starts only if you tap " +
                                "Start recording now on that notification. Android may delay the reminder.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = {
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        scheduledMinute = hour * 60 + minute
                                        try {
                                            preferences.setScheduledDailyPrompt(
                                                scheduledPromptEnabled,
                                                scheduledMinute,
                                            )
                                            if (scheduledPromptEnabled) {
                                                ScheduledCapturePromptScheduler(context).schedule()
                                            }
                                            errorMessage = null
                                        } catch (exception: Exception) {
                                            errorMessage = "The reminder time could not be saved."
                                        }
                                    },
                                    scheduledMinute / 60,
                                    scheduledMinute % 60,
                                    false,
                                ).show()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("Choose daily reminder time") }
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Daily recording reminder")
                            Switch(
                                checked = scheduledPromptEnabled,
                                onCheckedChange = { enabled ->
                                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        try {
                                            preferences.setScheduledDailyPrompt(enabled, scheduledMinute)
                                            scheduledPromptEnabled = enabled
                                            if (enabled) ScheduledCapturePromptScheduler(context).schedule()
                                            else ScheduledCapturePromptScheduler(context).cancel()
                                            errorMessage = null
                                        } catch (exception: Exception) {
                                            errorMessage = "The daily reminder setting could not be saved."
                                        }
                                    }
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Offer resume after reboot or update")
                                Text(
                                    "Notification only; never starts recording automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Switch(
                                checked = resumeAfterRestart,
                                onCheckedChange = { enabled ->
                                    try {
                                        preferences.setResumeAfterRestartEnabled(enabled)
                                        resumeAfterRestart = enabled
                                        errorMessage = null
                                    } catch (exception: IOException) {
                                        errorMessage = "The resume reminder setting could not be saved."
                                    }
                                },
                            )
                        }
                    }
                }
            }
            statusMessage?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

private fun retentionSummary(days: String): String =
    days.toIntOrNull()?.let { "Automatically remove recordings after $it days." }
        ?: "Keep all recordings unless you delete them."

@Composable
private fun SettingsGroupToggle(
    groupName: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val action = if (expanded) "Hide" else "Show"
    TextButton(
        onClick = onToggle,
        modifier = Modifier.semantics {
            contentDescription = "$action $groupName settings"
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        },
    ) {
        Text(action)
    }
}

internal fun scheduledRemindersSummary(
    scheduledPromptEnabled: Boolean,
    minuteOfDay: Int,
    resumeAfterRestart: Boolean,
): String {
    val prompt = if (scheduledPromptEnabled) "Daily prompt · ${formatMinuteOfDay(minuteOfDay)}" else "Daily prompt off"
    val resume = if (resumeAfterRestart) "Resume reminder on" else "Resume reminder off"
    return "$prompt · $resume"
}

private fun exportFolderLabel(uri: String?): String =
    uri?.let { "Selected folder: ${Uri.parse(it).lastPathSegment ?: "chosen folder"}" }
        ?: "No folder selected."

private fun formatMinuteOfDay(minuteOfDay: Int): String =
    String.format(java.util.Locale.getDefault(), "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

private fun formatStorageBytes(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble().coerceAtLeast(0.0)
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit += 1
    }
    return String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit])
}
