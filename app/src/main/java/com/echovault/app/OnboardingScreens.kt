package com.echovault.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import com.echovault.app.capture.CaptureSnapshot
import com.echovault.app.capture.CaptureState
import com.echovault.app.capture.CaptureEventLog
import com.echovault.app.security.AppLockManager
import java.io.File
import java.util.Locale
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

@Composable
internal fun ConsentScreen(onAccept: () -> Unit) {
    var acknowledged by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Icon(
                Icons.Outlined.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 20.dp).height(44.dp),
            )
            Text("Your audio stays yours.", style = MaterialTheme.typography.headlineLarge)
            Text(
                "A few things to know before setting up EchoVault.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ConsentPrincipleCard(
                icon = { Icon(Icons.Outlined.Mic, contentDescription = null) },
                title = "You control recording",
                body = "EchoVault records only after you tap Start. Android shows a microphone indicator and an ongoing notification.",
            )
            ConsentPrincipleCard(
                icon = { Icon(Icons.Outlined.Security, contentDescription = null) },
                title = "Local and encrypted",
                body = "Audio stays in app-private files. Capture does not require internet, an AI service, or a subscription. Silence is preserved.",
            )
            ConsentPrincipleCard(
                icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                title = "Protect your recovery passphrase",
                body = "EchoVault does not store it. Losing it can make an encrypted export unrecoverable; keep another copy of important recordings.",
            )
            ConsentPrincipleCard(
                icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                title = "Recording others",
                body = "You are responsible for obtaining any consent required before recording other people and for following local law.",
            )
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .toggleable(
                            value = acknowledged,
                            role = Role.Checkbox,
                            onValueChange = { acknowledged = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = acknowledged, onCheckedChange = null)
                    Text("I understand how EchoVault records and protects audio.")
                }
            }
            Button(
                onClick = onAccept,
                enabled = acknowledged,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Continue") }
        }
    }
}

@Composable
private fun ConsentPrincipleCard(
    icon: @Composable () -> Unit,
    title: String,
    body: String,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.large,
            ) {
                androidx.compose.foundation.layout.Box(Modifier.padding(10.dp)) {
                    icon()
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AppLockScreen(
    error: String?,
    canUseDeviceAuthentication: Boolean,
    onUnlockWithPin: (CharArray) -> Unit,
    onDeviceAuthentication: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.height(48.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text("Welcome back", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Unlock EchoVault with your app PIN or this device's biometric/credential.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            if (canUseDeviceAuthentication) {
                OutlinedButton(
                    onClick = onDeviceAuthentication,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text("Use device authentication")
                }
            }
            OutlinedTextField(
                value = pin,
                onValueChange = { value ->
                    if (value.length <= 12 && value.all(Char::isDigit)) pin = value
                },
                label = { Text("App PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = pin.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                onClick = {
                    onUnlockWithPin(pin.toCharArray())
                    pin = ""
                },
            ) { Text("Unlock with PIN") }
        }
    }
}

@Composable
internal fun PinSetupScreen(
    existingPin: Boolean,
    error: String?,
    onSave: (CharArray, CharArray) -> Boolean,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                if (existingPin) "Change app PIN" else "Set up app lock",
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                "Choose 6–12 digits. The PIN is stored only as a salted, memory-hard verifier.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { if (it.length <= 12 && it.all(Char::isDigit)) pin = it },
                label = { Text("New app PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = confirmation,
                onValueChange = { if (it.length <= 12 && it.all(Char::isDigit)) confirmation = it },
                label = { Text("Confirm app PIN") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = pin.isNotEmpty() && confirmation.isNotEmpty(),
                    onClick = {
                        val saved = onSave(pin.toCharArray(), confirmation.toCharArray())
                        if (saved) {
                            pin = ""
                            confirmation = ""
                        }
                    },
                ) { Text("Save PIN") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

@Composable
internal fun DiagnosticsScreen(
    snapshot: CaptureSnapshot,
    keysetExists: Boolean,
    appLockEnabled: Boolean,
    onBack: () -> Unit,
    onOpenBatteryGuide: () -> Unit,
    onOpenStorageSettings: () -> Unit,
    onConfigurePin: () -> Unit,
    onDisableLock: () -> Unit,
    onOpenTranscriptionBenchmark: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    var confirmDisable by remember { mutableStateOf(false) }
    var exportStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var recentDiagnosticEvents by remember { mutableStateOf<List<AppDiagnosticRecord>>(emptyList()) }
    var diagnosticHistoryUnavailable by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        try {
            recentDiagnosticEvents = withContext(Dispatchers.IO) {
                AppDiagnosticLog(File(context.filesDir, APP_DIAGNOSTIC_LOG_FILE_NAME))
                    .readRecent()
                    .takeLast(12)
                    .asReversed()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            diagnosticHistoryUnavailable = true
        }
    }
    val diagnosticsExporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            try {
                val contents = buildDiagnosticsExportJson(
                    DiagnosticsExportData(
                        appVersion = BuildConfig.VERSION_NAME,
                        androidApi = Build.VERSION.SDK_INT,
                        androidRelease = Build.VERSION.RELEASE,
                        manufacturer = Build.MANUFACTURER,
                        deviceModel = Build.MODEL,
                        captureState = snapshot.state.name,
                        availableAppStorageBytes = context.filesDir.usableSpace,
                        microphonePermission = permissionState(context, Manifest.permission.RECORD_AUDIO),
                        notificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            permissionState(context, Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            "not-required"
                        },
                        recoveryKeyPresent = keysetExists,
                        appLockEnabled = appLockEnabled,
                        batteryOptimizationRestrictsApp =
                            !powerManager.isIgnoringBatteryOptimizations(context.packageName),
                        applicationEvents = AppDiagnosticLog(
                            File(context.filesDir, APP_DIAGNOSTIC_LOG_FILE_NAME),
                        ).readRecent(),
                        captureEvents = CaptureEventLog(
                            File(context.filesDir, "capture-events.jsonl"),
                        ).readRecent(),
                    ),
                )
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("The selected diagnostics destination is unavailable.")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(contents) }
                exportStatus = "Diagnostics exported without audio or transcript contents."
            } catch (exception: IOException) {
                exportStatus = "Diagnostics could not be exported."
            } catch (exception: SecurityException) {
                exportStatus = "Android denied access to the selected diagnostics destination."
            }
        }
    }
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.semantics {
                    contentDescription = "Back to recorder"
                }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Diagnostics", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Device and capture health, without recording content",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        Icons.Outlined.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        "Recent app and background-work events include times, error types and code locations. " +
                            "No audio, transcript text, exception messages, recording names, or recording IDs are included.",
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("System", style = MaterialTheme.typography.titleMedium)
                DiagnosticLine("App version", "0.1.0 · engineering build")
                DiagnosticLine("Android", "API ${Build.VERSION.SDK_INT} · ${Build.VERSION.RELEASE}")
                DiagnosticLine("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
                DiagnosticLine("Capture service", snapshot.state.name.lowercase().replace('_', ' '))
                DiagnosticLine("Available app storage", formatBytes(context.filesDir.usableSpace))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Permissions and protection", style = MaterialTheme.typography.titleMedium)
                DiagnosticLine("Microphone", permissionState(context, Manifest.permission.RECORD_AUDIO))
                DiagnosticLine(
                    "Notifications",
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permissionState(context, Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        "Not required on this Android version"
                    },
                )
                DiagnosticLine("Recovery key", if (keysetExists) "Present" else "Not set up")
                DiagnosticLine(
                    "App lock",
                    if (appLockEnabled) "Enabled · PIN and device authentication" else "Disabled",
                )
            }
            OutlinedButton(
                onClick = { diagnosticsExporter.launch("EchoVault-diagnostics.json") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Icon(Icons.Outlined.Info, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Export diagnostics")
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Recent app events", style = MaterialTheme.typography.titleMedium)
                when {
                    diagnosticHistoryUnavailable -> Text(
                        "Diagnostic history could not be read.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    recentDiagnosticEvents.isEmpty() -> Text(
                        "No app events have been recorded yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> recentDiagnosticEvents.forEach { event ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(event.wallTimeMillis))} · " +
                                    "${event.severity.name} · ${event.component.name.lowercase(Locale.ROOT)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                event.event.name.lowercase(Locale.ROOT).replace('_', ' '),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            event.exceptions.firstOrNull()?.let { failure ->
                                Text(
                                    "Error type: ${failure.type}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            exportStatus?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenStorageSettings,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Icon(Icons.Outlined.Storage, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("Storage and privacy settings")
                }
                Text("Background behavior", style = MaterialTheme.typography.titleMedium)
                DiagnosticLine(
                    "Battery optimization",
                    if (!powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                        "May restrict long-running capture"
                    } else {
                        "Not restricting EchoVault"
                    },
                )
                OutlinedButton(onClick = onOpenBatteryGuide, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Icon(Icons.Outlined.BatteryChargingFull, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("OEM battery checklist")
                }
                onOpenTranscriptionBenchmark?.let { openBenchmark ->
                    OutlinedButton(
                        onClick = openBenchmark,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) {
                        Icon(Icons.Outlined.GraphicEq, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Transcription benchmark (debug)")
                    }
                }
            }
            if (appLockEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = onConfigurePin) { Text("Change app PIN") }
                    TextButton(onClick = { confirmDisable = true }) { Text("Remove app lock") }
                }
            } else {
                TextButton(onClick = onConfigurePin) { Text("Set up app lock") }
            }
            if (snapshot.state == CaptureState.FAILED || snapshot.state == CaptureState.INTERRUPTED) {
                snapshot.detail?.let { Text("Capture detail: $it") }
            }
        }
    }
    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            title = { Text("Remove app lock?") },
            text = { Text("EchoVault will no longer require a PIN or device authentication when reopened.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDisable = false
                        onDisableLock()
                    },
                ) { Text("Remove lock") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisable = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun BatteryGuideScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var settingsError by rememberSaveable { mutableStateOf<String?>(null) }

    fun openSettings(intent: Intent) {
        try {
            context.startActivity(intent)
            settingsError = null
        } catch (exception: ActivityNotFoundException) {
            settingsError = "Android could not open that settings screen. Open Settings and find EchoVault under Apps."
        } catch (exception: SecurityException) {
            settingsError = "Android denied access to that settings screen."
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.semantics {
                    contentDescription = "Back to diagnostics"
                }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                }
                Column {
                    Text("Capture checklist", style = MaterialTheme.typography.headlineSmall)
                    Text("Before a long recording", style = MaterialTheme.typography.bodySmall)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Outlined.BatteryChargingFull, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                    Text(
                        "Battery settings vary by device. EchoVault never changes them automatically.",
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Text(
                "Android and device manufacturers can stop background work to save power. " +
                    "These checks can improve reliability, but cannot guarantee uninterrupted capture.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BatteryStep("01", "Allow microphone and notifications", "Use Android app settings to grant the permissions needed for visible capture.")
            BatteryStep("02", "Review battery limits", "If available, choose Unrestricted or Don't optimize for EchoVault.")
            OutlinedButton(
                onClick = { openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text("Open battery optimization settings") }
            OutlinedButton(
                onClick = {
                    openSettings(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) { Text("Open EchoVault app settings") }
            settingsError?.let { message ->
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            BatteryStep(
                "03",
                "Check device-specific controls",
                "On iQOO or Vivo, look under Settings > Apps > EchoVault > Battery for Allow background activity, High background power consumption, or Auto-start. Menu names vary; EchoVault cannot change these settings automatically.",
            )
            BatteryStep("04", "Keep the capture notice visible", "The ongoing Android notification indicates that recording is active.")
            BatteryStep("05", "Test before relying on it", "Make a short user-started recording with the screen off, then inspect Diagnostics for gaps.")
            Text(
                "Battery exemptions can increase power use. Android may still stop capture; review the recorder for interruptions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BatteryStep(number: String, title: String, body: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                number,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun permissionState(context: Context, permission: String): String =
    if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
        "Granted"
    } else {
        "Not granted"
    }

private fun formatBytes(bytes: Long): String {
    val gibibyte = 1024.0 * 1024 * 1024
    val mebibyte = 1024.0 * 1024
    return if (bytes >= gibibyte) {
        String.format(Locale.getDefault(), "%.1f GiB", bytes / gibibyte)
    } else {
        String.format(Locale.getDefault(), "%.0f MiB", bytes / mebibyte)
    }
}
