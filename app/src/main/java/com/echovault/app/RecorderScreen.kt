package com.echovault.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echovault.app.capture.CaptureConfig
import com.echovault.app.capture.CaptureSnapshot
import com.echovault.app.capture.CaptureState
import com.echovault.app.capture.estimateRecordingCapacity
import kotlinx.coroutines.delay

@Composable
internal fun RecorderScreen(
    snapshot: CaptureSnapshot,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    keysetExists: Boolean,
    keyReady: Boolean,
    recoveryPassphrase: String,
    recoveryPassphraseConfirmation: String,
    keyError: String?,
    onPassphraseChanged: (String) -> Unit,
    onPassphraseConfirmationChanged: (String) -> Unit,
    onKeyAction: () -> Unit,
) {
    val context = LocalContext.current
    var availableStorageBytes by remember { mutableStateOf<Long?>(null) }
    var batteryOptimizationRestricted by remember { mutableStateOf<Boolean?>(null) }
    var batterySettingsError by remember { mutableStateOf<String?>(null) }
    val vivoDevice = Build.MANUFACTURER.equals("vivo", ignoreCase = true) ||
        Build.BRAND.equals("iQOO", ignoreCase = true)
    LaunchedEffect(context) {
        while (true) {
            try {
                availableStorageBytes = android.os.StatFs(context.filesDir.absolutePath).availableBytes
                val powerManager = context.getSystemService(PowerManager::class.java)
                batteryOptimizationRestricted =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !powerManager.isIgnoringBatteryOptimizations(context.packageName)
            } catch (_: Exception) {
                availableStorageBytes = null
                batteryOptimizationRestricted = null
            }
            delay(STORAGE_REFRESH_INTERVAL_MILLIS)
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        modifier = Modifier.size(44.dp),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Icon(
                            Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                    Column {
                        Text("EchoVault", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Your private audio memory", style = MaterialTheme.typography.bodySmall)
                    }
                }
                IconButton(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier.semantics { contentDescription = "Open diagnostics" },
                ) {
                    Icon(Icons.Outlined.Info, contentDescription = null)
                }
            }

            RecordingHero(snapshot)
            RecordingCapacityCard(availableStorageBytes)
            ReliabilityCard(
                restricted = batteryOptimizationRestricted,
                error = batterySettingsError,
                vivoDevice = vivoDevice,
                onOpenSettings = {
                    try {
                        val settingsIntent = if (vivoDevice) {
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        } else {
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        }
                        context.startActivity(settingsIntent)
                        batterySettingsError = null
                    } catch (_: ActivityNotFoundException) {
                        batterySettingsError = "The relevant battery settings could not be opened."
                    } catch (_: SecurityException) {
                        batterySettingsError = "Android denied access to the battery settings."
                    }
                },
            )

            if (!keyReady) {
                RecoveryKeyCard(
                    keysetExists = keysetExists,
                    recoveryPassphrase = recoveryPassphrase,
                    recoveryPassphraseConfirmation = recoveryPassphraseConfirmation,
                    keyError = keyError,
                    onPassphraseChanged = onPassphraseChanged,
                    onPassphraseConfirmationChanged = onPassphraseConfirmationChanged,
                    onKeyAction = onKeyAction,
                )
            }

            snapshot.storageWarning?.let { warning ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Text(
                            warning,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            snapshot.detail?.let { detail ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        detail,
                        modifier = Modifier.padding(16.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            if (snapshot.gaps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Coverage", style = MaterialTheme.typography.titleMedium)
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            snapshot.coveragePercent?.let { percent ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("Estimated audio coverage")
                                    Text("$percent%", fontWeight = FontWeight.SemiBold)
                                }
                            }
                            snapshot.gaps.takeLast(4).asReversed().forEach { gap ->
                                val duration = gap.endElapsedRealtimeNanos?.let { end ->
                                    "%.1f s".format(
                                        (end - gap.startElapsedRealtimeNanos).coerceAtLeast(0) / NANOS_PER_SECOND,
                                    )
                                } ?: "ongoing"
                                Text(
                                    "${gap.reason.name.lowercase().replace('_', ' ')} · $duration",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            } else {
                snapshot.coveragePercent?.let { percent ->
                    AssistChip(
                        onClick = {},
                        label = { Text("Estimated coverage · $percent%") },
                        leadingIcon = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                    )
                }
            }

            RecorderControls(
                state = snapshot.state,
                onStart = onStart,
                onPause = onPause,
                onResume = onResume,
                onStop = onStop,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Text(
                "Capture begins only when you tap Start. Audio stays in encrypted app-private storage; " +
                    "no internet or AI service is required. Silence is preserved.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Engineering settings: 16 kHz mono AAC-LC, 32 kbps, five-minute ADTS segment target. " +
                    "Speech quality and long-session behavior still need device validation.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun RecordingCapacityCard(availableBytes: Long?) {
    val context = LocalContext.current
    val capacity = availableBytes?.let(::estimateRecordingCapacity)
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Storage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Recording storage",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (capacity == null) {
                        "Available space could not be checked."
                    } else {
                        val estimate = if (capacity.estimatedHoursRemaining == 0L) {
                            "less than 1 hour"
                        } else {
                            "about ${capacity.estimatedHoursRemaining} hours"
                        }
                        "${Formatter.formatShortFileSize(context, capacity.availableBytes)} free · " +
                            "$estimate at current audio settings"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReliabilityCard(
    restricted: Boolean?,
    error: String?,
    vivoDevice: Boolean,
    onOpenSettings: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.BatteryChargingFull,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column {
                    Text(
                        "Recording reliability",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        when (restricted) {
                            true -> "Battery optimization may restrict background capture."
                            false -> "Battery optimization is not restricting EchoVault."
                            null -> "Battery optimization status is unavailable."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (vivoDevice) {
                        Text(
                            "On vivo/iQOO, also allow background activity or high background power " +
                                "consumption for EchoVault under Settings > Apps > EchoVault > Battery. " +
                                "Menu names vary by OS version.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(if (vivoDevice) "Open EchoVault app settings" else "Open battery settings")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(
                "Android still controls background limits. EchoVault does not request a battery exemption.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecordingHero(snapshot: CaptureSnapshot) {
    val state = snapshot.state
    val active = state == CaptureState.RECORDING
    val color = when {
        state == CaptureState.FAILED || state == CaptureState.INTERRUPTED -> MaterialTheme.colorScheme.error
        active -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val capturedSeconds = snapshot.capturedFrames / CaptureConfig.SAMPLE_RATE_HZ
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (active) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        ),
    ) {
        Column(
            modifier = Modifier.padding(start = 20.dp, top = 18.dp, end = 20.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Mic, contentDescription = null, tint = color)
                    Text(
                        captureStateLabel(state),
                        modifier = Modifier.semantics {
                            contentDescription = "Recording status: ${captureStateLabel(state)}"
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                    )
                }
                Text(
                    when (state) {
                        CaptureState.RECORDING -> "LIVE"
                        CaptureState.PAUSED -> "PAUSED"
                        CaptureState.STOPPING -> "SAVING"
                        CaptureState.FAILED, CaptureState.INTERRUPTED -> "CHECK"
                        else -> "LOCAL"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = color,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                )
            }

            Text(
                formatElapsed(capturedSeconds),
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-1).sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics {
                    contentDescription =
                        "Elapsed recording time ${formatElapsedForAccessibility(capturedSeconds)}"
                },
            )
            Waveform(
                amplitudes = snapshot.liveWaveform,
                placeholder = snapshot.liveWaveform.isEmpty(),
                accessibilityLabel = if (active) {
                    "Live microphone waveform; silence is retained."
                } else {
                    "Recording waveform preview appears after capture starts."
                },
            )
            Text(
                when {
                    snapshot.liveWaveform.isNotEmpty() -> "Live input amplitude · silence is retained"
                    active -> "Waiting for microphone samples"
                    else -> "Live waveform appears while recording"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Metric(value = "${snapshot.segmentCount}", label = "segments")
                Metric(value = "${snapshot.encodedFrames}", label = "AAC frames")
                Metric(value = "${snapshot.capturedFrames}", label = "PCM frames")
            }
        }
    }
}

@Composable
private fun Metric(value: String, label: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RecorderControls(
    state: CaptureState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
) {
    when (state) {
        CaptureState.RECORDING -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(
                onClick = onPause,
                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            ) {
                Icon(Icons.Outlined.Pause, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text("Pause")
            }
            Button(
                onClick = onStop,
                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Icon(Icons.Outlined.Stop, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text("Stop")
            }
        }
        CaptureState.PAUSED -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onResume, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text("Resume")
            }
            FilledTonalButton(onClick = onStop, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Icon(Icons.Outlined.Stop, contentDescription = null)
                Spacer(Modifier.size(10.dp))
                Text("Stop")
            }
        }
        CaptureState.IDLE,
        CaptureState.STOPPED,
        CaptureState.FAILED,
        CaptureState.INTERRUPTED,
        -> Button(
            onClick = onStart,
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        ) {
            Icon(Icons.Outlined.Mic, contentDescription = null)
            Spacer(Modifier.size(12.dp))
            Text("Start recording", style = MaterialTheme.typography.titleMedium)
        }
        CaptureState.STARTING,
        CaptureState.PAUSING,
        CaptureState.STOPPING,
        -> FilledTonalButton(
            onClick = {},
            enabled = false,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text("Please wait…")
        }
    }
}

@Composable
private fun RecoveryKeyCard(
    keysetExists: Boolean,
    recoveryPassphrase: String,
    recoveryPassphraseConfirmation: String,
    keyError: String?,
    onPassphraseChanged: (String) -> Unit,
    onPassphraseConfirmationChanged: (String) -> Unit,
    onKeyAction: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    if (keysetExists) "Unlock your recovery key" else "Set up your recovery key",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                "The passphrase protects the portable recovery key. EchoVault does not store it; keep it somewhere safe.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = recoveryPassphrase,
                onValueChange = onPassphraseChanged,
                label = { Text("Recovery passphrase") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!keysetExists) {
                OutlinedTextField(
                    value = recoveryPassphraseConfirmation,
                    onValueChange = onPassphraseConfirmationChanged,
                    label = { Text("Confirm passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            keyError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = onKeyAction,
                enabled = recoveryPassphrase.isNotEmpty() &&
                    (keysetExists || recoveryPassphraseConfirmation.isNotEmpty()),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Text(if (keysetExists) "Unlock key" else "Create recovery key")
            }
        }
    }
}

private fun captureStateLabel(state: CaptureState): String = when (state) {
    CaptureState.IDLE -> "Ready to capture"
    CaptureState.STARTING -> "Starting microphone"
    CaptureState.RECORDING -> "Recording"
    CaptureState.PAUSING -> "Pausing"
    CaptureState.PAUSED -> "Paused · microphone stopped"
    CaptureState.STOPPING -> "Finalizing segment"
    CaptureState.STOPPED -> "Stopped"
    CaptureState.INTERRUPTED -> "Capture interrupted"
    CaptureState.FAILED -> "Capture failed"
}

private fun formatElapsedForAccessibility(totalSeconds: Long): String {
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return buildList {
        if (hours > 0) add("$hours hours")
        if (minutes > 0) add("$minutes minutes")
        if (seconds > 0 || isEmpty()) add("$seconds seconds")
    }.joinToString(", ")
}

private fun formatElapsed(totalSeconds: Long): String {
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds % 3_600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%02d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

private const val NANOS_PER_SECOND = 1_000_000_000.0
private const val STORAGE_REFRESH_INTERVAL_MILLIS = 30_000L
