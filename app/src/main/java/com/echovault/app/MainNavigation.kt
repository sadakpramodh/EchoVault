package com.echovault.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.echovault.app.capture.CaptureSnapshot
import com.echovault.app.capture.CaptureState
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.library.LibraryScreen
import com.echovault.app.library.LibraryPlaybackTarget
import com.echovault.app.insights.InsightsScreen
import com.echovault.app.settings.StorageSettingsScreen
import com.echovault.app.transcription.ModelManagementScreen
import com.echovault.app.transcription.TranscriptionScreen
import kotlinx.coroutines.launch

@UnstableApi
@Composable
internal fun EchoVaultNavigation(
    snapshot: CaptureSnapshot,
    crypto: SessionCrypto?,
    keysetExists: Boolean,
    keyReady: Boolean,
    recoveryPassphrase: String,
    recoveryPassphraseConfirmation: String,
    keyError: String?,
    pinSetupError: String?,
    appLockEnabled: Boolean,
    pinExists: Boolean,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onPassphraseChanged: (String) -> Unit,
    onPassphraseConfirmationChanged: (String) -> Unit,
    onKeyAction: () -> Unit,
    onSavePin: (CharArray, CharArray) -> Boolean,
    onClearPinError: () -> Unit,
    onDisableLock: () -> Unit,
    onLibraryBlocked: () -> Unit,
) {
    val navController = rememberNavController()
    val motionEnabled = rememberSystemMotionEnabled()
    val transitionMillis = if (motionEnabled) NAV_TRANSITION_MILLIS else 0
    NavHost(
        navController = navController,
        startDestination = HOME_ROUTE,
        enterTransition = {
            fadeIn(tween(transitionMillis)) +
                slideInHorizontally(tween(transitionMillis)) { it / 12 }
        },
        exitTransition = {
            fadeOut(tween(transitionMillis)) +
                slideOutHorizontally(tween(transitionMillis)) { -it / 12 }
        },
        popEnterTransition = {
            fadeIn(tween(transitionMillis)) +
                slideInHorizontally(tween(transitionMillis)) { -it / 12 }
        },
        popExitTransition = {
            fadeOut(tween(transitionMillis)) +
                slideOutHorizontally(tween(transitionMillis)) { it / 12 }
        },
    ) {
        composable(HOME_ROUTE) {
            MainShell(
                snapshot = snapshot,
                crypto = crypto,
                motionEnabled = motionEnabled,
                keysetExists = keysetExists,
                keyReady = keyReady,
                recoveryPassphrase = recoveryPassphrase,
                recoveryPassphraseConfirmation = recoveryPassphraseConfirmation,
                keyError = keyError,
                onStart = onStart,
                onPause = onPause,
                onResume = onResume,
                onStop = onStop,
                onPassphraseChanged = onPassphraseChanged,
                onPassphraseConfirmationChanged = onPassphraseConfirmationChanged,
                onKeyAction = onKeyAction,
                onOpenDiagnostics = { navController.navigate(DIAGNOSTICS_ROUTE) },
                onOpenStorageSettings = { navController.navigate(STORAGE_SETTINGS_ROUTE) },
                onLibraryBlocked = onLibraryBlocked,
                onOpenModels = { navController.navigate(MODELS_ROUTE) },
            )
        }
        composable(MODELS_ROUTE) {
            ModelManagementScreen(onBack = { navController.popBackStack() })
        }
        composable(DIAGNOSTICS_ROUTE) {
            DiagnosticsScreen(
                snapshot = snapshot,
                keysetExists = keysetExists,
                appLockEnabled = appLockEnabled,
                onBack = { navController.popBackStack() },
                onOpenBatteryGuide = { navController.navigate(BATTERY_ROUTE) },
                onOpenStorageSettings = { navController.navigate(STORAGE_SETTINGS_ROUTE) },
                onConfigurePin = {
                    onClearPinError()
                    navController.navigate(PIN_ROUTE)
                },
                onDisableLock = onDisableLock,
                onOpenTranscriptionBenchmark = if (BuildConfig.DEBUG) {
                    { navController.navigate(TRANSCRIPTION_BENCHMARK_ROUTE) }
                } else {
                    null
                },
            )
        }
        if (BuildConfig.DEBUG) {
            composable(TRANSCRIPTION_BENCHMARK_ROUTE) {
                TranscriptionBenchmarkScreen(onBack = { navController.popBackStack() })
            }
        }
        composable(BATTERY_ROUTE) {
            BatteryGuideScreen(onBack = { navController.popBackStack() })
        }
        composable(STORAGE_SETTINGS_ROUTE) {
            StorageSettingsScreen(onBack = { navController.popBackStack() })
        }
        composable(PIN_ROUTE) {
            PinSetupScreen(
                existingPin = pinExists,
                error = pinSetupError,
                onSave = { pin, confirmation ->
                    val saved = onSavePin(pin, confirmation)
                    if (saved) navController.popBackStack()
                    saved
                },
                onCancel = {
                    onClearPinError()
                    navController.popBackStack()
                },
            )
        }
    }
}

@UnstableApi
@Composable
private fun MainShell(
    snapshot: CaptureSnapshot,
    crypto: SessionCrypto?,
    motionEnabled: Boolean,
    keysetExists: Boolean,
    keyReady: Boolean,
    recoveryPassphrase: String,
    recoveryPassphraseConfirmation: String,
    keyError: String?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onPassphraseChanged: (String) -> Unit,
    onPassphraseConfirmationChanged: (String) -> Unit,
    onKeyAction: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenStorageSettings: () -> Unit,
    onLibraryBlocked: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { TOP_LEVEL_PAGES })
    val scope = rememberCoroutineScope()
    var playbackTarget by remember { mutableStateOf<LibraryPlaybackTarget?>(null) }
    val activePage = pagerState.currentPage
    fun moveToPage(page: Int) {
        scope.launch {
            if (motionEnabled) pagerState.animateScrollToPage(page) else pagerState.scrollToPage(page)
        }
    }
    BackHandler(enabled = activePage != RECORD_PAGE) {
        moveToPage(RECORD_PAGE)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activePage == RECORD_PAGE,
                    onClick = { moveToPage(RECORD_PAGE) },
                    icon = { androidx.compose.material3.Icon(Icons.Outlined.GraphicEq, contentDescription = null) },
                    label = { Text("Record") },
                )
                NavigationBarItem(
                    selected = activePage == LIBRARY_PAGE,
                    onClick = {
                        if (keyReady) {
                            moveToPage(LIBRARY_PAGE)
                        } else {
                            onLibraryBlocked()
                        }
                    },
                    icon = { androidx.compose.material3.Icon(Icons.Outlined.LibraryMusic, contentDescription = null) },
                    label = { Text("Library") },
                )
                NavigationBarItem(
                    selected = activePage == TRANSCRIPTS_PAGE,
                    onClick = {
                        if (keyReady) {
                            moveToPage(TRANSCRIPTS_PAGE)
                        } else {
                            onLibraryBlocked()
                        }
                    },
                    icon = {
                        androidx.compose.material3.Icon(
                            Icons.Outlined.Subtitles,
                            contentDescription = null,
                        )
                    },
                    label = { Text("Transcripts") },
                )
                NavigationBarItem(
                    selected = activePage == INSIGHTS_PAGE,
                    onClick = {
                        if (keyReady) moveToPage(INSIGHTS_PAGE) else onLibraryBlocked()
                    },
                    icon = {
                        androidx.compose.material3.Icon(
                            Icons.Outlined.Insights,
                            contentDescription = null,
                        )
                    },
                    label = { Text("Insights") },
                )
            }
        },
    ) { contentPadding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            key = { it },
        ) { page ->
            when (page) {
                RECORD_PAGE -> RecorderScreen(
                    snapshot = snapshot,
                    onStart = onStart,
                    onPause = onPause,
                    onResume = onResume,
                    onStop = onStop,
                    onOpenDiagnostics = onOpenDiagnostics,
                    keysetExists = keysetExists,
                    keyReady = keyReady,
                    recoveryPassphrase = recoveryPassphrase,
                    recoveryPassphraseConfirmation = recoveryPassphraseConfirmation,
                    keyError = keyError,
                    onPassphraseChanged = onPassphraseChanged,
                    onPassphraseConfirmationChanged = onPassphraseConfirmationChanged,
                    onKeyAction = onKeyAction,
                )
                LIBRARY_PAGE -> if (keyReady && crypto != null) {
                    LibraryScreen(
                        crypto = crypto,
                        isCaptureActive = snapshot.state == com.echovault.app.capture.CaptureState.RECORDING,
                        onBack = { moveToPage(RECORD_PAGE) },
                        onOpenModels = onOpenModels,
                        playbackTarget = playbackTarget,
                        onPlaybackTargetConsumed = { playbackTarget = null },
                    )
                } else {
                    LockedLibraryPrompt()
                }
                TRANSCRIPTS_PAGE -> if (keyReady && crypto != null) {
                    TranscriptionScreen(
                        crypto = crypto,
                        isCaptureActive = snapshot.state in ACTIVE_CAPTURE_STATES,
                        onBack = { moveToPage(RECORD_PAGE) },
                        onOpenModels = onOpenModels,
                    )
                } else {
                    LockedLibraryPrompt()
                }
                INSIGHTS_PAGE -> if (keyReady && crypto != null) {
                    InsightsScreen(
                        crypto = crypto,
                        isCaptureActive = snapshot.state in ACTIVE_CAPTURE_STATES,
                        onBack = { moveToPage(RECORD_PAGE) },
                        onOpenStorageSettings = onOpenStorageSettings,
                        onPlayMoment = { target ->
                            playbackTarget = target
                            moveToPage(LIBRARY_PAGE)
                        },
                    )
                } else {
                    LockedLibraryPrompt()
                }
            }
        }
    }
}

@Composable
private fun LockedLibraryPrompt() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Unlock the recovery key to open your library.", style = MaterialTheme.typography.titleMedium)
    }
}

private const val HOME_ROUTE = "home"
private const val DIAGNOSTICS_ROUTE = "diagnostics"
private const val BATTERY_ROUTE = "battery"
private const val STORAGE_SETTINGS_ROUTE = "storage-settings"
private const val PIN_ROUTE = "pin"
private const val MODELS_ROUTE = "models"
private const val TRANSCRIPTION_BENCHMARK_ROUTE = "transcription-benchmark"
private const val TOP_LEVEL_PAGES = 4
private const val RECORD_PAGE = 0
private const val LIBRARY_PAGE = 1
private const val TRANSCRIPTS_PAGE = 2
private const val INSIGHTS_PAGE = 3
private const val NAV_TRANSITION_MILLIS = 220

private val ACTIVE_CAPTURE_STATES = setOf(
    CaptureState.STARTING,
    CaptureState.RECORDING,
    CaptureState.PAUSING,
    CaptureState.PAUSED,
    CaptureState.STOPPING,
)
