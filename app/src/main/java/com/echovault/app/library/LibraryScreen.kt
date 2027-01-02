package com.echovault.app.library

import android.net.Uri
import android.util.Log
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.recordAppDiagnostic
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.crypto.LocalKeyManager
import com.echovault.app.export.ExportManager
import com.echovault.app.export.ExportSourceTranscript
import com.echovault.app.export.ExportSourceGap
import com.echovault.app.export.ExportSourceSegment
import com.echovault.app.export.ExportTranscriptSpan
import com.echovault.app.export.SafExportTarget
import com.echovault.app.export.SingleFileArchiveExporter
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.RecordingBookmarkEntity
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.RecordingGapEntity
import com.echovault.app.storage.RecordingSessionEntity
import com.echovault.app.storage.SegmentKey
import com.echovault.app.storage.SegmentFileState
import com.echovault.app.settings.EchoVaultPreferences
import com.echovault.app.Waveform
import com.echovault.app.WaveformGap
import com.echovault.app.transcription.InstalledModelRecord
import com.echovault.app.transcription.ModelImportStager
import com.echovault.app.transcription.AutoTranscribeMode
import com.echovault.app.transcription.preferredTranscriptionModel
import com.echovault.app.transcription.DEFAULT_PIPELINE_PARAMETERS
import com.echovault.app.transcription.RETRYABLE_JOB_STATES
import com.echovault.app.transcription.TranscriptionJob
import com.echovault.app.transcription.TranscriptionJobSpec
import com.echovault.app.transcription.TranscriptionJobState
import com.echovault.app.transcription.TranscriptionQueue
import com.echovault.app.transcription.TranscriptionWorkScheduler
import com.echovault.app.transcription.transcriptionErrorMessage
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LibrarySession(
    val session: RecordingSessionEntity,
    val segments: List<AudioSegmentEntity>,
    val gaps: List<RecordingGapEntity>,
    val bookmarks: List<RecordingBookmarkEntity>,
)

private data class LibrarySnapshot(
    val entries: List<LibrarySession>,
    val jobs: List<TranscriptionJob>,
    val models: List<InstalledModelRecord>,
    val transcriptKeys: Set<SegmentKey>,
)

internal data class LibraryPlaybackTarget(
    val sessionId: String,
    val segmentIndex: Int,
    val positionMillis: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
internal fun LibraryScreen(
    crypto: SessionCrypto,
    isCaptureActive: Boolean,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    playbackTarget: LibraryPlaybackTarget?,
    onPlaybackTargetConsumed: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context, crypto) {
        RecordingCatalogRepository(context, crypto)
    }
    val transcriptionQueue = remember(repository) { TranscriptionQueue(repository) }
    val transcriptionWorkScheduler = remember(context) { TranscriptionWorkScheduler(context) }
    val modelStager = remember(context) { ModelImportStager(File(context.filesDir, "models")) }
    val preferences = remember(context) { EchoVaultPreferences(context) }
    val player = remember(context) { ExoPlayer.Builder(context).build() }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<LibrarySession>>(emptyList()) }
    var transcriptionJobs by remember { mutableStateOf<List<TranscriptionJob>>(emptyList()) }
    var installedModels by remember { mutableStateOf<List<InstalledModelRecord>>(emptyList()) }
    var transcribedSegments by remember { mutableStateOf<Set<SegmentKey>>(emptySet()) }
    var archivedDays by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedSessionId by remember { mutableStateOf<String?>(null) }
    var selectedSegments by remember { mutableStateOf<Set<SegmentKey>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<List<SegmentKey>?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var loadedSessionId by remember { mutableStateOf<String?>(null) }
    var waveformPeaks by remember { mutableStateOf<Map<SegmentKey, ByteArray>>(emptyMap()) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPositionMillis by remember { mutableStateOf(0L) }
    var currentSegmentIndex by remember { mutableStateOf(0) }
    var playbackSpeed by remember { mutableStateOf(1f) }
    var seekPositionMillis by remember { mutableStateOf(0f) }
    var seekInProgress by remember { mutableStateOf(false) }
    var showDateRangePicker by remember { mutableStateOf(false) }
    var encryptedExport by remember { mutableStateOf(false) }
    var includeM4aCopy by remember { mutableStateOf(false) }
    var includeTranscripts by remember { mutableStateOf(false) }
    var pendingExportSegments by remember { mutableStateOf<List<ExportSourceSegment>?>(null) }
    var pendingExportGaps by remember { mutableStateOf<List<ExportSourceGap>>(emptyList()) }
    var pendingExportTranscripts by remember {
        mutableStateOf<List<ExportSourceTranscript>>(emptyList())
    }
    var pendingExportTranscriptsRequested by remember { mutableStateOf(false) }
    var pendingExportM4a by remember { mutableStateOf(false) }
    var pendingArchiveDate by remember { mutableStateOf<String?>(null) }
    var isPreparingExport by remember { mutableStateOf(false) }
    val dateRangePickerState = rememberDateRangePickerState()
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val segments = pendingExportSegments
        isPreparingExport = false
        if (treeUri != null && segments != null) {
            val encrypted = encryptedExport
            val gaps = pendingExportGaps
            val transcripts = pendingExportTranscripts
            val transcriptsRequested = pendingExportTranscriptsRequested
            val includeM4a = pendingExportM4a
            val archiveDate = pendingArchiveDate
            scope.launch {
                try {
                    val completion = withContext(Dispatchers.IO) {
                        val envelope = if (encrypted) {
                            LocalKeyManager(File(context.filesDir, "keys/recording-keyset.json"))
                                .exportWrappedKeyEnvelope()
                        } else {
                            ByteArray(0)
                        }
                        if (archiveDate != null) {
                            val result = SingleFileArchiveExporter(
                                context = context,
                                crypto = crypto,
                                keyEnvelope = envelope,
                                nowWallTimeMillis = System.currentTimeMillis(),
                            ).export(
                                treeUri = treeUri,
                                archiveName = "EchoVault-$archiveDate-${System.currentTimeMillis()}.zip",
                                sourceSegments = segments,
                                sourceGaps = gaps,
                                encryptedBundle = encrypted,
                                includeM4aCopy = includeM4a,
                                sourceTranscripts = transcripts,
                            )
                            preferences.markDayArchived(archiveDate)
                            ("Verified ${result.segmentCount}-segment day archive saved as " +
                                "${result.fileName} · SHA-256 ${result.sha256}.") to archiveDate
                        } else {
                            val result = ExportManager(
                                target = SafExportTarget(context, treeUri),
                                crypto = crypto,
                                keyEnvelope = envelope,
                                nowWallTimeMillis = System.currentTimeMillis(),
                            ).export(segments, gaps, encrypted, includeM4a, transcripts)
                            val m4aStatus = if (result.m4aCopyCount > 0) {
                                " with ${result.m4aCopyCount} M4A copy/copies"
                            } else {
                                ""
                            }
                            val transcriptStatus = if (result.transcriptCount > 0) {
                                " with ${result.transcriptCount} transcript(s) in TXT, SRT, and JSON"
                            } else if (transcriptsRequested) {
                                " (no transcripts were available for the selected recordings)"
                            } else {
                                ""
                            }
                            ("Verified ${result.segmentCount}-segment export$m4aStatus$transcriptStatus saved in " +
                                "${result.folderName} · manifest SHA-256 ${result.manifestSha256}.") to null
                        }
                    }
                    error = null
                    statusMessage = completion.first
                    completion.second?.let { archivedDays = archivedDays + it }
                    pendingArchiveDate = null
                    pendingExportSegments = null
                    pendingExportGaps = emptyList()
                    pendingExportTranscripts = emptyList()
                    pendingExportTranscriptsRequested = false
                    pendingExportM4a = false
                    pendingArchiveDate = null
                } catch (exception: Exception) {
                    statusMessage = null
                    error = exception.message ?: "Export failed before verification completed."
                    pendingArchiveDate = null
                }
            }
        } else {
            pendingExportSegments = null
            pendingExportGaps = emptyList()
            pendingExportTranscripts = emptyList()
            pendingExportTranscriptsRequested = false
            pendingExportM4a = false
            pendingArchiveDate = null
        }
    }

    fun refresh() {
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    if (!isCaptureActive) repository.initialize()
                    val loadedEntries = repository.sessions().map { session ->
                        LibrarySession(
                            session = session,
                            segments = repository.segments(session.sessionId),
                            gaps = repository.gaps(session.sessionId),
                            bookmarks = repository.bookmarks(session.sessionId),
                        )
                    }
                    LibrarySnapshot(
                        entries = loadedEntries,
                        jobs = transcriptionQueue.all(),
                        models = modelStager.installedModels(),
                        transcriptKeys = repository.transcripts().map {
                            SegmentKey(it.sessionId, it.segmentIndex)
                        }.toSet(),
                    )
                }
                entries = loaded.entries
                transcriptionJobs = loaded.jobs
                installedModels = loaded.models
                transcribedSegments = loaded.transcriptKeys
                archivedDays = loaded.entries.map { dayLabel(it.session) }
                    .filter(preferences::isDayArchived)
                    .toSet()
                if (selectedSessionId !in loaded.entries.map { it.session.sessionId }) {
                    selectedSessionId = loaded.entries.firstOrNull()?.session?.sessionId
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                recordAppDiagnostic(
                    context,
                    DiagnosticComponent.UI,
                    DiagnosticEvent.LIBRARY_CATALOG_LOAD_FAILED,
                    failure = exception,
                )
                Log.e("EchoVaultLibrary", "Catalog load failed: ${exception.javaClass.simpleName}")
                error = "The recording library could not be loaded. Your recordings were not changed."
            }
        }
    }

    LaunchedEffect(repository) {
        refresh()
    }

    LaunchedEffect(transcriptionQueue) {
        while (true) {
            delay(3_000)
            try {
                transcriptionJobs = withContext(Dispatchers.IO) { transcriptionQueue.all() }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                recordAppDiagnostic(
                    context,
                    DiagnosticComponent.UI,
                    DiagnosticEvent.LIBRARY_QUEUE_REFRESH_FAILED,
                    failure = exception,
                )
                Log.e("EchoVaultLibrary", "Transcription queue refresh failed: ${exception.javaClass.simpleName}")
                error = "Transcription status could not be refreshed."
            }
        }
    }

    LaunchedEffect(selectedSessionId, entries, repository) {
        val selectedEntry = entries.firstOrNull { it.session.sessionId == selectedSessionId }
        if (selectedEntry == null) {
            waveformPeaks = emptyMap()
        } else {
            try {
                waveformPeaks = withContext(Dispatchers.IO) {
                    selectedEntry.segments.mapNotNull { segment ->
                        val key = SegmentKey(selectedEntry.session.sessionId, segment.segmentIndex)
                        repository.waveformPeaks(segment)?.let { key to it }
                    }.toMap()
                }
            } catch (exception: Exception) {
                error = exception.message ?: "Waveform metadata could not be read."
            }
        }
    }

    LaunchedEffect(player) {
        while (true) {
            isPlaying = player.isPlaying
            val position = player.currentPosition.coerceAtLeast(0)
            currentPositionMillis = position
            currentSegmentIndex = player.currentMediaItemIndex.coerceAtLeast(0)
            if (!seekInProgress) seekPositionMillis = position.toFloat()
            delay(500)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) isPlaying = false
            }

            override fun onPlayerError(playbackException: PlaybackException) {
                error = playbackException.message ?: "Audio playback failed."
                isPlaying = false
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    val selected = entries.firstOrNull { it.session.sessionId == selectedSessionId }
    val sessionsDirectory = remember(context) { File(context.filesDir, "sessions") }
    fun play(entry: LibrarySession, segmentIndex: Int, positionMillis: Long = 0L) {
        try {
            if (entry.segments.isEmpty()) throw IllegalStateException("This session has no saved audio.")
            val dataSourceFactory = DecryptingDataSource.Factory(sessionsDirectory, crypto)
            val mediaSources = entry.segments.map { segment ->
                val audioFile = File(sessionsDirectory, segment.audioFileRelativePath)
                val item = MediaItem.Builder()
                    .setUri(Uri.fromFile(audioFile))
                    .setMimeType(MimeTypes.AUDIO_AAC)
                    .build()
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(item)
            }
            loadedSessionId = entry.session.sessionId
            player.setMediaSources(mediaSources)
            player.prepare()
            player.seekTo(segmentIndex.coerceIn(entry.segments.indices), positionMillis.coerceAtLeast(0))
            player.playbackParameters = androidx.media3.common.PlaybackParameters(playbackSpeed)
            player.play()
            error = null
        } catch (exception: Exception) {
            error = exception.message ?: "Audio playback could not start."
        }
    }

    LaunchedEffect(playbackTarget, entries) {
        val target = playbackTarget ?: return@LaunchedEffect
        val entry = entries.firstOrNull { it.session.sessionId == target.sessionId }
            ?: return@LaunchedEffect
        val segmentIndex = entry.segments.indexOfFirst { it.segmentIndex == target.segmentIndex }
        if (segmentIndex >= 0) {
            selectedSessionId = target.sessionId
            selectedSegments = emptySet()
            play(entry, segmentIndex, target.positionMillis)
            onPlaybackTargetConsumed()
        }
    }

    fun delete(keys: List<SegmentKey>) {
        pendingDelete = null
        player.pause()
        scope.launch {
            try {
                withContext(Dispatchers.IO) { repository.deleteSegments(keys.toSet()) }
                selectedSegments = emptySet()
                if (keys.any { it.sessionId == loadedSessionId }) {
                    player.stop()
                    loadedSessionId = null
                }
                refresh()
            } catch (exception: Exception) {
                error = exception.message ?: "Selected audio could not be deleted."
            }
        }
    }

    fun requestExport(keys: List<SegmentKey>) {
        if (isPreparingExport) return
        val selectedKeys = keys.toSet()
        val selectedEntries = entries.mapNotNull { entry ->
            val segments = entry.segments.filter {
                SegmentKey(entry.session.sessionId, it.segmentIndex) in selectedKeys
            }
            if (segments.isEmpty()) null else entry to segments
        }
        if (selectedEntries.isEmpty()) {
            pendingArchiveDate = null
            error = "No audio segments were selected for export."
            return
        }
        val exportSegments = selectedEntries.flatMap { (entry, segments) ->
            segments.map { segment ->
                ExportSourceSegment(
                    sessionId = entry.session.sessionId,
                    segmentIndex = segment.segmentIndex,
                    sourceFile = File(sessionsDirectory, segment.audioFileRelativePath),
                    sessionStartedWallTimeMillis = entry.session.startedWallTimeMillis,
                    sessionStartedElapsedRealtimeNanos = entry.session.startedElapsedRealtimeNanos,
                    startWallTimeMillis = segment.startWallTimeMillis,
                    startElapsedRealtimeNanos = segment.startElapsedRealtimeNanos,
                    timeZoneId = segment.timeZoneId,
                    sampleCount = segment.sampleCount,
                    sampleRateHz = segment.sampleRateHz,
                    durationMillis = segment.durationMillis,
                    expectedSourceSha256 = segment.sha256,
                )
            }
        }
        val selectedGaps = selectedEntries.flatMap { (entry, segments) ->
            val first = segments.minOf(AudioSegmentEntity::startElapsedRealtimeNanos)
            val last = segments.maxOf {
                it.startElapsedRealtimeNanos + it.durationMillis * NANOS_PER_MILLISECOND
            }
            entry.gaps.filter { gap ->
                gap.startElapsedRealtimeNanos <= last &&
                    (gap.endElapsedRealtimeNanos ?: gap.startElapsedRealtimeNanos) >= first
            }.map { gap ->
                val wallOffset = gap.startElapsedRealtimeNanos -
                    entry.session.startedElapsedRealtimeNanos
                val endWallTime = gap.endElapsedRealtimeNanos?.let {
                    entry.session.startedWallTimeMillis +
                        (it - entry.session.startedElapsedRealtimeNanos) / NANOS_PER_MILLISECOND
                }
                ExportSourceGap(
                    sessionId = gap.sessionId,
                    startElapsedRealtimeNanos = gap.startElapsedRealtimeNanos,
                    startWallTimeMillis = entry.session.startedWallTimeMillis +
                        wallOffset / NANOS_PER_MILLISECOND,
                    endElapsedRealtimeNanos = gap.endElapsedRealtimeNanos,
                    endWallTimeMillis = endWallTime,
                    reason = gap.reason.name,
                    detectedBy = gap.detectedBy,
                    recovered = gap.recovered,
                )
            }
        }
        pendingExportSegments = exportSegments
        pendingExportGaps = selectedGaps
        pendingExportM4a = includeM4aCopy && !encryptedExport
        val transcriptExportRequested = includeTranscripts && !encryptedExport
        pendingExportTranscriptsRequested = transcriptExportRequested
        isPreparingExport = true
        scope.launch {
            var pickerLaunched = false
            try {
                pendingExportTranscripts = if (transcriptExportRequested) {
                    withContext(Dispatchers.IO) {
                        val segmentsByKey = entries.flatMap { entry ->
                            entry.segments.map {
                                SegmentKey(entry.session.sessionId, it.segmentIndex) to it
                            }
                        }.toMap()
                        val sessionsById = entries.associateBy { it.session.sessionId }
                        repository.transcripts()
                            .filter { SegmentKey(it.sessionId, it.segmentIndex) in selectedKeys }
                            .map { transcript ->
                                val segmentKey = SegmentKey(transcript.sessionId, transcript.segmentIndex)
                                val segment = segmentsByKey[segmentKey]
                                    ?: throw IOException("Transcript segment is unavailable for export.")
                                val session = sessionsById[transcript.sessionId]?.session
                                    ?: throw IOException("Transcript session is unavailable for export.")
                                val segmentOffsetMillis =
                                    ((segment.startElapsedRealtimeNanos -
                                        session.startedElapsedRealtimeNanos) / NANOS_PER_MILLISECOND)
                                        .coerceAtLeast(0)
                                val spans = repository.transcriptSegments(transcript.transcriptId)
                                val languageTags = buildSet {
                                    transcript.languageTag?.let(::add)
                                    spans.mapNotNullTo(this) { it.languageTag }
                                }.sorted().ifEmpty { listOf("und") }
                                val revisionCount =
                                    repository.transcriptRevisions(transcript.transcriptId).size
                                val qualityFlags = buildSet {
                                    if (languageTags == listOf("und")) add("language_unidentified")
                                    if (spans.isNotEmpty() && spans.any { it.confidence == null }) {
                                        add("confidence_unavailable")
                                    }
                                    if (languageTags.size > 1) add("multiple_languages")
                                    if (revisionCount > 1) add("revision_history_present")
                                    if (spans.isEmpty()) add("no_speech_spans")
                                }.sorted()
                                ExportSourceTranscript(
                                    sessionId = transcript.sessionId,
                                    segmentIndex = transcript.segmentIndex,
                                    languageTags = languageTags,
                                    modelId = transcript.modelId,
                                    modelRevision = transcript.modelRevision,
                                    revisionCount = revisionCount,
                                    qualityFlags = qualityFlags,
                                    text = transcript.text,
                                    spans = spans.mapNotNull {
                                        val startMillis =
                                            (it.startTimeMillis - segmentOffsetMillis).coerceAtLeast(0)
                                        val endMillis =
                                            (it.endTimeMillis - segmentOffsetMillis)
                                                .coerceAtMost(segment.durationMillis)
                                        if (endMillis <= startMillis) return@mapNotNull null
                                        ExportTranscriptSpan(
                                            startTimeMillis = startMillis,
                                            endTimeMillis = endMillis,
                                            text = it.text,
                                            languageTag = it.languageTag,
                                            confidence = it.confidence,
                                        )
                                    },
                                )
                            }
                    }
                } else {
                    emptyList()
                }
                folderPicker.launch(null)
                pickerLaunched = true
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                error = exception.message ?: "Transcript export data could not be loaded."
            } finally {
                if (!pickerLaunched) isPreparingExport = false
            }
        }
    }

    fun requestDayArchive(day: String, keys: List<SegmentKey>) {
        pendingArchiveDate = day
        requestExport(keys)
    }

    fun requestTranscription(keys: List<SegmentKey>) {
        val model = installedModels.preferredTranscriptionModel()
        if (model == null) {
            statusMessage = null
            error = "Import a speech model first to enable transcription."
            onOpenModels()
            return
        }
        val segmentsByKey = entries.flatMap { entry ->
            entry.segments.map { segment ->
                SegmentKey(entry.session.sessionId, segment.segmentIndex) to segment
            }
        }.toMap()
        val selectedAudio = keys.distinct().mapNotNull { key ->
        segmentsByKey[key]?.takeIf { it.state != SegmentFileState.CORRUPT }
                ?.let { key to it }
        }
        if (selectedAudio.isEmpty()) {
            statusMessage = null
            error = "No finalized recordings are available to transcribe."
            return
        }
        scope.launch {
            try {
                val activeCount = withContext(Dispatchers.IO) {
                    var count = 0
                    selectedAudio.forEach { (key, segment) ->
                        val job = transcriptionQueue.enqueue(
                            TranscriptionJobSpec(
                                sessionId = key.sessionId,
                                segmentIndex = segment.segmentIndex,
                                segmentSha256 = segment.sha256,
                                modelId = model.modelId,
                                modelRevision = model.modelRevision,
                                pipelineParameters = DEFAULT_PIPELINE_PARAMETERS,
                            ),
                            System.currentTimeMillis(),
                        )
                        var scheduledJob = job
                        if (job.state in RETRYABLE_JOB_STATES) {
                            transcriptionQueue.retry(job.spec.jobId, System.currentTimeMillis())
                            scheduledJob = transcriptionQueue.get(job.spec.jobId) ?: job
                        }
                        if (scheduledJob.state == TranscriptionJobState.QUEUED) {
                            transcriptionWorkScheduler.schedule(
                                scheduledJob.spec.jobId,
                                AutoTranscribeMode.ANYTIME,
                                userInitiated = true,
                            )
                            count += 1
                        } else if (scheduledJob.state == TranscriptionJobState.RUNNING) {
                            count += 1
                        }
                    }
                    count
                }
                error = null
                statusMessage = if (activeCount == 0) {
                    "The selected recordings already have completed transcriptions."
                } else {
                    "Queued or already processing $activeCount recording(s) for on-device transcription."
                }
                refresh()
            } catch (exception: Exception) {
                statusMessage = null
                error = exception.message ?: "Transcription jobs could not be queued."
            }
        }

    }

    fun cancelTranscription(jobId: String) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    transcriptionQueue.cancel(jobId, System.currentTimeMillis())
                    transcriptionWorkScheduler.cancel(jobId)
                }
                refresh()
            } catch (exception: Exception) {
                error = exception.message ?: "Transcription could not be cancelled."
            }
        }
    }

    val latestJobsBySegment = remember(transcriptionJobs) {
        transcriptionJobs.groupBy {
            SegmentKey(it.spec.sessionId, it.spec.segmentIndex)
        }.mapValues { (_, jobs) -> jobs.maxBy(TranscriptionJob::updatedAtMillis) }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (selectedSegments.size > 1 && selected != null) {
                MultiSelectionActionBar(
                    selectedCount = selectedSegments.size,
                    onTranscribeSelected = { requestTranscription(selectedSegments.toList()) },
                    onTranscribeSession = {
                        requestTranscription(
                            selected.segments.map {
                                SegmentKey(selected.session.sessionId, it.segmentIndex)
                            },
                        )
                    },
                    onExportSelected = { requestExport(selectedSegments.toList()) },
                    onDeleteSelected = { pendingDelete = selectedSegments.toList() },
                    onClearSelection = { selectedSegments = emptySet() },
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    Text("Audio library", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Your encrypted local archive",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { refresh() }, modifier = Modifier.semantics {
                    contentDescription = "Refresh library"
                }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null)
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        "Exports are user-initiated and verified before they are reported as complete. Transcript files are plaintext and are included only when selected in a decrypted export.",
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (entries.isEmpty() && error == null) {
                EmptyLibraryCard(onBack = onBack)
            } else if (entries.isNotEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Export format", style = MaterialTheme.typography.titleSmall)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !encryptedExport,
                                onClick = { encryptedExport = false },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text("Decrypted AAC") },
                            )
                            FilterChip(
                                selected = encryptedExport,
                                onClick = {
                                    encryptedExport = true
                                    includeM4aCopy = false
                                    includeTranscripts = false
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text("Encrypted bundle") },
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = includeM4aCopy,
                                    enabled = !encryptedExport,
                                    role = Role.Checkbox,
                                    onValueChange = { includeM4aCopy = it },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = includeM4aCopy,
                                enabled = !encryptedExport,
                                onCheckedChange = null,
                            )
                            Text(
                                "Also include plaintext .m4a copies (decrypted exports only)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = includeTranscripts,
                                    enabled = !encryptedExport,
                                    role = Role.Checkbox,
                                    onValueChange = { includeTranscripts = it },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = includeTranscripts,
                                enabled = !encryptedExport,
                                onCheckedChange = null,
                            )
                            Text(
                                "Include plaintext TXT, SRT, and JSON transcripts (decrypted exports only)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            error?.let {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            it,
                            modifier = Modifier.weight(1f).semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            onClick = {
                                error = null
                                statusMessage = null
                            },
                        ) { Text("Dismiss") }
                    }
                }
            }
            if (error == null) {
                statusMessage?.let {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                it,
                                modifier = Modifier.weight(1f).semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { statusMessage = null }) { Text("Dismiss") }
                        }
                    }
                }
            }
            if (installedModels.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Import a speech model first to enable transcription.",
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = onOpenModels,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Subtitles, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text("Open Models")
                        }
                    }
                }
            }

            if (selected != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Selected session · ${formatDateTime(selected.session.startedWallTimeMillis, selected.session.timeZoneId)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text("${selected.segments.size} segment(s) · ${selected.gaps.size} gap(s)")
                        val selectedSessionLoaded =
                            loadedSessionId == selected.session.sessionId &&
                                player.currentMediaItemIndex in selected.segments.indices
                        val selectedSessionPlaying = selectedSessionLoaded && isPlaying
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = selected.segments.isNotEmpty(),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                                    contentDescription = "Play selected session"
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                onClick = { play(selected, 0) },
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                Spacer(Modifier.size(8.dp))
                                Text("Play session")
                            }
                            Button(
                                enabled = selectedSessionLoaded,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                                    contentDescription = if (selectedSessionPlaying) {
                                        "Pause selected session"
                                    } else {
                                        "Resume selected session"
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                                onClick = {
                                    if (selectedSessionPlaying) player.pause() else player.play()
                                },
                            ) {
                                Icon(
                                    if (selectedSessionPlaying) {
                                        Icons.Outlined.Pause
                                    } else {
                                        Icons.Outlined.PlayArrow
                                    },
                                    contentDescription = null,
                                )
                                Spacer(Modifier.size(8.dp))
                                Text(if (selectedSessionPlaying) "Pause" else "Resume")
                            }
                        }
                        if (selectedSegments.isEmpty()) {
                            FilledTonalButton(
                                enabled = selected.segments.any { it.state != SegmentFileState.CORRUPT },
                                onClick = {
                                    requestTranscription(
                                        selected.segments.map {
                                            SegmentKey(selected.session.sessionId, it.segmentIndex)
                                        },
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Outlined.Subtitles, contentDescription = null)
                                Spacer(Modifier.size(8.dp))
                                Text("Transcribe session")
                            }
                            TextButton(
                                enabled = selected.segments.isNotEmpty(),
                                onClick = {
                                    requestExport(
                                        selected.segments.map {
                                            SegmentKey(selected.session.sessionId, it.segmentIndex)
                                        },
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Export this session") }
                        }
                        if (loadedSessionId == selected.session.sessionId && selected.segments.isNotEmpty()) {
                            val activeSegment = selected.segments.getOrNull(currentSegmentIndex)
                            val duration = activeSegment?.durationMillis?.coerceAtLeast(1L) ?: 1L
                            val activeKey = activeSegment?.let {
                                SegmentKey(selected.session.sessionId, it.segmentIndex)
                            }
                            val activePeaks = activeKey?.let(waveformPeaks::get) ?: byteArrayOf()
                            val amplitudes = activePeaks.map { it.toInt() and 0xff }
                            Text(
                                "Playing ${activeSegment?.let { formatDateTime(it.startWallTimeMillis, it.timeZoneId) } ?: "audio"} · " +
                                    "${formatPosition(currentPositionMillis)} / ${formatPosition(duration)}",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Waveform(
                                amplitudes = amplitudes,
                                progress = (seekPositionMillis / duration).coerceIn(0f, 1f),
                                gaps = activeSegment?.let { waveformGaps(it, selected.gaps) }.orEmpty(),
                                placeholder = amplitudes.isEmpty(),
                                accessibilityLabel =
                                    "Playback waveform for the selected session. Seekable; known gaps are indicated.",
                                accessibilityStateDescription =
                                    "Playback position ${formatPosition(currentPositionMillis)} of ${formatPosition(duration)}",
                                onSeek = if (activeSegment != null && amplitudes.isNotEmpty()) {
                                    { fraction ->
                                        val seekMillis = (fraction * duration).toLong()
                                        seekPositionMillis = seekMillis.toFloat()
                                        player.seekTo(currentSegmentIndex, seekMillis)
                                    }
                                } else {
                                    null
                                },
                            )
                            if (amplitudes.isEmpty()) {
                                Text(
                                    "No waveform was saved for this older recording. Use the seek control below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            key(selected.session.sessionId, activeSegment?.segmentIndex, duration) {
                                val sliderState = rememberSliderState(
                                    value = seekPositionMillis.coerceIn(0f, duration.toFloat()),
                                    trackRange = 0f..duration.toFloat(),
                                )
                                LaunchedEffect(sliderState, seekPositionMillis, seekInProgress) {
                                    if (!seekInProgress) {
                                        sliderState.value = seekPositionMillis.coerceIn(0f, duration.toFloat())
                                    }
                                }
                                Slider(
                                    state = sliderState,
                                    onValueChange = {
                                        seekInProgress = true
                                        seekPositionMillis = it
                                        sliderState.value = it
                                    },
                                    onValueChangeFinished = {
                                        player.seekTo(currentSegmentIndex, sliderState.value.toLong())
                                        seekInProgress = false
                                    },
                                )
                            }
                            TextButton(
                                onClick = {
                                    playbackSpeed = if (playbackSpeed == 1f) 1.5f else 1f
                                    player.playbackParameters =
                                        androidx.media3.common.PlaybackParameters(playbackSpeed)
                                },
                            ) { Text("Speed ${playbackSpeed}x") }
                            Button(
                                onClick = {
                                    val index = player.currentMediaItemIndex
                                    if (index in selected.segments.indices) {
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    repository.addBookmark(
                                                        selected.session.sessionId,
                                                        selected.segments[index].segmentIndex,
                                                        currentPositionMillis.coerceAtMost(
                                                            selected.segments[index].durationMillis,
                                                        ),
                                                        System.currentTimeMillis(),
                                                    )
                                                }
                                                refresh()
                                            } catch (exception: Exception) {
                                                error = exception.message ?: "Bookmark could not be saved."
                                            }
                                        }
                                    }
                                },
                            ) { Text("Bookmark this position") }
                        }

                        if (selected.segments.isEmpty()) {
                            Text("No saved audio segments.")
                        }
                        selected.segments.groupBy { hourLabel(it.startWallTimeMillis, it.timeZoneId) }
                            .toSortedMap()
                            .forEach { (hour, segments) ->
                                Text(hour, style = MaterialTheme.typography.titleSmall)
                                segments.forEach { segment ->
                                    key(segment.segmentIndex) {
                                        val segmentKey = SegmentKey(selected.session.sessionId, segment.segmentIndex)
                                        val dismissState = rememberSwipeToDismissBoxState()
                                        LaunchedEffect(dismissState.currentValue) {
                                            if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
                                                pendingDelete = listOf(segmentKey)
                                                dismissState.reset()
                                            }
                                        }
                                        SwipeToDismissBox(
                                            state = dismissState,
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                            enableDismissFromStartToEnd = false,
                                            enableDismissFromEndToStart = true,
                                            backgroundContent = {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(
                                                            MaterialTheme.colorScheme.errorContainer,
                                                            RoundedCornerShape(20.dp),
                                                        )
                                                        .padding(horizontal = 18.dp),
                                                    contentAlignment = Alignment.CenterEnd,
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Icon(Icons.Outlined.Delete, contentDescription = null)
                                                        Text("Review delete", modifier = Modifier.padding(start = 8.dp))
                                                    }
                                                }
                                            },
                                        ) {
                                            Card(
                                                modifier = Modifier.fillMaxWidth(),
                                                colors = CardDefaults.cardColors(
                                                    containerColor = MaterialTheme.colorScheme.surface,
                                                ),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Checkbox(
                                                        checked = segmentKey in selectedSegments,
                                                        modifier = Modifier.semantics {
                                                            contentDescription =
                                                                "Select recording segment ${segment.segmentIndex}, " +
                                                                    formatDateTime(
                                                                        segment.startWallTimeMillis,
                                                                        segment.timeZoneId,
                                                                    )
                                                        },
                                                        onCheckedChange = { checked ->
                                                            selectedSegments = if (checked) {
                                                                selectedSegments + segmentKey
                                                            } else {
                                                                selectedSegments - segmentKey
                                                            }
                                                        },
                                                    )
                                                    Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                                                        Text(
                                                            formatDateTime(segment.startWallTimeMillis, segment.timeZoneId),
                                                            style = MaterialTheme.typography.titleSmall,
                                                        )
                                                        Text(
                                                            "${formatPosition(segment.durationMillis)} · " +
                                                                "${segment.state.name.lowercase()} · ${segment.byteCount} bytes",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        val segmentJob = latestJobsBySegment[segmentKey]
                                                        val status = when (segmentJob?.state) {
                                                            TranscriptionJobState.QUEUED -> "Queued"
                                                            TranscriptionJobState.RUNNING -> "Running"
                                                            TranscriptionJobState.COMPLETED -> "Done"
                                                            TranscriptionJobState.FAILED -> "Failed"
                                                            TranscriptionJobState.CANCELLED ->
                                                                if (segmentKey in transcribedSegments) "Done"
                                                                else "Not transcribed"
                                                            null -> if (segmentKey in transcribedSegments) {
                                                                "Done"
                                                            } else {
                                                                "Not transcribed"
                                                            }
                                                        }
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Text(
                                                                "Transcription · $status",
                                                                modifier = Modifier.weight(1f),
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            )
                                                            if (segmentJob?.state == TranscriptionJobState.FAILED) {
                                                                TextButton(
                                                                    onClick = {
                                                                        requestTranscription(listOf(segmentKey))
                                                                    },
                                                                ) { Text("Retry") }
                                                            } else if (segmentJob?.state == TranscriptionJobState.QUEUED ||
                                                                segmentJob?.state == TranscriptionJobState.RUNNING
                                                            ) {
                                                                TextButton(
                                                                    onClick = {
                                                                        cancelTranscription(segmentJob.spec.jobId)
                                                                    },
                                                                ) { Text("Cancel") }
                                                            }
                                                        }
                                                        if (segmentJob?.state == TranscriptionJobState.FAILED) {
                                                            Text(
                                                                transcriptionErrorMessage(
                                                                    segmentJob.errorCode.orEmpty(),
                                                                ),
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.error,
                                                            )
                                                        } else if (segmentJob?.state == TranscriptionJobState.QUEUED) {
                                                            Text(
                                                                "Waiting for battery and storage conditions; automatic jobs may also wait for charging.",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            )
                                                        }
                                                        val preview = waveformPeaks[segmentKey]
                                                        Waveform(
                                                            amplitudes = preview?.map { it.toInt() and 0xff }.orEmpty(),
                                                            placeholder = preview == null,
                                                            accessibilityLabel =
                                                                "Waveform preview for recording segment ${segment.segmentIndex}.",
                                                            height = 34.dp,
                                                            modifier = Modifier.padding(top = 4.dp),
                                                        )
                                                    }
                                                    val playbackIndex = selected.segments.indexOf(segment)
                                                    val isCurrentPlaybackSegment =
                                                        loadedSessionId == selected.session.sessionId &&
                                                            currentSegmentIndex == playbackIndex
                                                    IconButton(
                                                        onClick = {
                                                            if (isCurrentPlaybackSegment && isPlaying) {
                                                                player.pause()
                                                            } else {
                                                                play(selected, playbackIndex)
                                                            }
                                                        },
                                                        modifier = Modifier.semantics {
                                                            contentDescription = when {
                                                                isCurrentPlaybackSegment && isPlaying ->
                                                                    "Pause playback for segment ${segment.segmentIndex}"
                                                                isCurrentPlaybackSegment ->
                                                                    "Resume playback for segment ${segment.segmentIndex}"
                                                                else -> "Play segment ${segment.segmentIndex}"
                                                            }
                                                        },
                                                    ) {
                                                        Icon(
                                                            if (isCurrentPlaybackSegment && isPlaying) {
                                                                Icons.Outlined.Pause
                                                            } else {
                                                                Icons.Outlined.PlayArrow
                                                            },
                                                            contentDescription = null,
                                                        )
                                                    }
                                                    IconButton(
                                                        onClick = { pendingDelete = listOf(segmentKey) },
                                                        modifier = Modifier.semantics {
                                                            contentDescription = "Review deletion of segment ${segment.segmentIndex}"
                                                        },
                                                    ) {
                                                        Icon(
                                                            Icons.Outlined.Delete,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.error,
                                                        )
                                                    }
                                                }
                                                if (selectedSegments.size == 1 && segmentKey in selectedSegments) {
                                                    SingleRecordingActionBar(
                                                        onTranscribeSelected = {
                                                            requestTranscription(listOf(segmentKey))
                                                        },
                                                        onTranscribeSession = {
                                                            requestTranscription(
                                                                selected.segments.map {
                                                                    SegmentKey(selected.session.sessionId, it.segmentIndex)
                                                                },
                                                            )
                                                        },
                                                        onExportSelected = { requestExport(listOf(segmentKey)) },
                                                        onDeleteSelected = { pendingDelete = listOf(segmentKey) },
                                                        onClearSelection = { selectedSegments = emptySet() },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        if (selected.gaps.isNotEmpty()) {
                            Text("Coverage interruptions", style = MaterialTheme.typography.titleSmall)
                            selected.gaps.forEach { gap ->
                                val wallTime = selected.session.startedWallTimeMillis +
                                    (gap.startElapsedRealtimeNanos -
                                        selected.session.startedElapsedRealtimeNanos) / NANOS_PER_MILLISECOND
                                val duration = gap.endElapsedRealtimeNanos?.let {
                                    formatPosition(
                                        (it - gap.startElapsedRealtimeNanos)
                                            .coerceAtLeast(0) / NANOS_PER_MILLISECOND,
                                    )
                                } ?: "ongoing"
                                Text(
                                    "${formatDateTime(wallTime, selected.session.timeZoneId)} · " +
                                        "${gap.reason.name.lowercase()} · $duration",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (selected.bookmarks.isNotEmpty()) {
                            Text("Bookmarks", style = MaterialTheme.typography.titleSmall)
                            selected.bookmarks.forEach { bookmark ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            val index = selected.segments.indexOfFirst {
                                                it.segmentIndex == bookmark.segmentIndex
                                            }
                                            if (index >= 0) play(selected, index, bookmark.positionMillis)
                                        },
                                    ) {
                                        Text(
                                            bookmark.label ?: "${formatPosition(bookmark.positionMillis)} · " +
                                                formatDateTime(bookmark.createdWallTimeMillis, selected.session.timeZoneId),
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        repository.deleteBookmark(bookmark)
                                                    }
                                                    refresh()
                                                } catch (exception: Exception) {
                                                    error = exception.message ?: "Bookmark could not be deleted."
                                                }
                                            }
                                        },
                                    ) { Text("Remove") }
                                }
                            }
                        }
                    }
                }
            }

            if (entries.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Days", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { showDateRangePicker = true }) {
                        Text("Delete date range")
                    }
                }
                val dayGroups = entries.groupBy { dayLabel(it.session) }.toSortedMap(compareByDescending { it })
                dayGroups.forEach { (day, daySessions) ->
                    val dayKeys = daySessions.flatMap { entry ->
                        entry.segments.map { SegmentKey(entry.session.sessionId, it.segmentIndex) }
                    }
                    val dayDurationMillis = daySessions.sumOf { entry ->
                        entry.segments.sumOf(AudioSegmentEntity::durationMillis)
                    }
                    val dayTranscriptCount = dayKeys.count { it in transcribedSegments }
                    val isArchived = day in archivedDays
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    day,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    "${daySessions.size} session(s) · ${formatHours(dayDurationMillis)} · " +
                                        "$dayTranscriptCount/${dayKeys.size} transcribed · " +
                                        if (isArchived) "Archived" else "Not archived",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    TextButton(
                                        enabled = dayKeys.isNotEmpty(),
                                        onClick = { requestExport(dayKeys) },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("Export") }
                                    TextButton(
                                        enabled = dayKeys.isNotEmpty(),
                                        onClick = { pendingDelete = dayKeys },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("Delete") }
                                    TextButton(
                                        enabled = dayKeys.any { key ->
                                            entries.firstOrNull { it.session.sessionId == key.sessionId }
                                                ?.segments?.firstOrNull { it.segmentIndex == key.segmentIndex }
                                                ?.state != SegmentFileState.CORRUPT
                                        },
                                        onClick = { requestTranscription(dayKeys) },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("Transcribe") }
                                }
                                OutlinedButton(
                                    enabled = dayKeys.isNotEmpty(),
                                    onClick = { requestDayArchive(day, dayKeys) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = null)
                                    Spacer(Modifier.size(8.dp))
                                    Text("Export day as one ZIP archive")
                                }
                            }
                            daySessions.forEach { entry ->
                                TextButton(
                                    onClick = {
                                        selectedSessionId = entry.session.sessionId
                                        selectedSegments = emptySet()
                                    },
                                ) {
                                    Text(
                                        "${formatDateTime(entry.session.startedWallTimeMillis, entry.session.timeZoneId)} · " +
                                            "${entry.segments.size} segment(s) · ${entry.session.state.name.lowercase()}",
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    pendingDelete?.let { keys ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete ${keys.size} audio segment(s)?") },
            text = {
                Text(
                    "This permanently removes the selected local audio, its metadata, and its bookmarks. " +
                        "These recordings have not been exported by EchoVault.",
                )
            },
            confirmButton = {
                TextButton(onClick = { delete(keys) }) { Text("Delete permanently") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }
    if (showDateRangePicker) {
        DatePickerDialog(
            onDismissRequest = { showDateRangePicker = false },
            confirmButton = {
                Row {
                    TextButton(
                        enabled = dateRangePickerState.selectedStartDateMillis != null &&
                            dateRangePickerState.selectedEndDateMillis != null,
                        onClick = {
                            val startDate = dateRangePickerState.selectedStartDateMillis
                                ?.let(::utcDateFromMillis)
                            val endDate = dateRangePickerState.selectedEndDateMillis
                                ?.let(::utcDateFromMillis)
                            if (startDate != null && endDate != null) {
                                val first = minOf(startDate, endDate)
                                val last = maxOf(startDate, endDate)
                                val keys = entries.flatMap { entry ->
                                    entry.segments.filter { segment ->
                                        val localDate = Instant.ofEpochMilli(segment.startWallTimeMillis)
                                            .atZone(ZoneId.of(segment.timeZoneId))
                                            .toLocalDate()
                                        !localDate.isBefore(first) && !localDate.isAfter(last)
                                    }.map { SegmentKey(entry.session.sessionId, it.segmentIndex) }
                                }
                                showDateRangePicker = false
                                requestExport(keys)
                            }
                        },
                    ) { Text("Export range") }
                    TextButton(
                        enabled = dateRangePickerState.selectedStartDateMillis != null &&
                            dateRangePickerState.selectedEndDateMillis != null,
                        onClick = {
                        val startDate = dateRangePickerState.selectedStartDateMillis
                            ?.let(::utcDateFromMillis)
                        val endDate = dateRangePickerState.selectedEndDateMillis
                            ?.let(::utcDateFromMillis)
                        if (startDate != null && endDate != null) {
                            val first = minOf(startDate, endDate)
                            val last = maxOf(startDate, endDate)
                            val keys = entries.flatMap { entry ->
                                entry.segments.filter { segment ->
                                    val localDate = Instant.ofEpochMilli(segment.startWallTimeMillis)
                                        .atZone(ZoneId.of(segment.timeZoneId))
                                        .toLocalDate()
                                    !localDate.isBefore(first) && !localDate.isAfter(last)
                                }.map { SegmentKey(entry.session.sessionId, it.segmentIndex) }
                            }
                            showDateRangePicker = false
                            if (keys.isEmpty()) {
                                error = "No audio segments were recorded in that date range."
                            } else {
                                pendingDelete = keys
                            }
                        }
                        },
                    ) { Text("Review deletion") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDateRangePicker = false }) { Text("Cancel") }
            },
        ) {
            DateRangePicker(state = dateRangePickerState)
        }
    }
}
}

@Composable
private fun MultiSelectionActionBar(
    selectedCount: Int,
    onTranscribeSelected: () -> Unit,
    onTranscribeSession: () -> Unit,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onClearSelection: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "$selectedCount recordings selected",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilledTonalButton(
                    onClick = onTranscribeSelected,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Transcribe selected") }
                OutlinedButton(
                    onClick = onTranscribeSession,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Transcribe session") }
                OutlinedButton(
                    onClick = onExportSelected,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Export selected") }
                TextButton(
                    onClick = onDeleteSelected,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("Delete selected") }
                TextButton(
                    onClick = onClearSelection,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Clear selection") }
            }
        }
    }
}

@Composable
private fun SingleRecordingActionBar(
    onTranscribeSelected: () -> Unit,
    onTranscribeSession: () -> Unit,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onClearSelection: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "1 recording selected",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            FilledTonalButton(
                onClick = onTranscribeSelected,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Transcribe selected") }
            OutlinedButton(
                onClick = onTranscribeSession,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Transcribe session") }
            OutlinedButton(
                onClick = onExportSelected,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Export selected") }
            OutlinedButton(
                onClick = onDeleteSelected,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text("Delete selected") }
            TextButton(
                onClick = onClearSelection,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Clear selection") }
        }
    }
}

@Composable
private fun EmptyLibraryCard(onBack: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(72.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Icon(
                    Icons.Outlined.LibraryMusic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(18.dp),
                )
            }
            Text("Your archive starts here", style = MaterialTheme.typography.titleLarge)
            Text(
                "Choose Start on the recorder when you are ready. Recordings stay on this device until you export them.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            FilledTonalButton(onClick = onBack) {
                Icon(Icons.Outlined.GraphicEq, contentDescription = null)
                Text("Go to recorder", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

private fun dayLabel(session: RecordingSessionEntity): String =
    Instant.ofEpochMilli(session.startedWallTimeMillis)
        .atZone(ZoneId.of(session.timeZoneId))
        .toLocalDate()
        .toString()

private fun hourLabel(wallTimeMillis: Long, timeZoneId: String): String =
    formatDateTime(wallTimeMillis, timeZoneId, DateTimeFormatter.ofPattern("HH:00"))

private fun formatDateTime(
    wallTimeMillis: Long,
    timeZoneId: String,
    formatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
): String = runCatching {
    Instant.ofEpochMilli(wallTimeMillis).atZone(ZoneId.of(timeZoneId)).format(formatter)
}.getOrElse { "Unknown time" }

private fun formatPosition(positionMillis: Long): String {
    val totalSeconds = positionMillis.coerceAtLeast(0) / 1_000
    return "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private fun formatHours(durationMillis: Long): String {
    val safeDurationMillis = durationMillis.coerceAtLeast(0)
    if (safeDurationMillis < 3_600_000L) {
        val minutes = safeDurationMillis / 60_000L +
            if (safeDurationMillis % 60_000L == 0L) 0 else 1
        return "$minutes min"
    }
    return String.format(Locale.ROOT, "%.1f hr", safeDurationMillis / 3_600_000.0)
}

private fun utcDateFromMillis(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneId.of("UTC")).toLocalDate()

private fun waveformGaps(
    segment: AudioSegmentEntity,
    gaps: List<RecordingGapEntity>,
): List<WaveformGap> {
    val segmentStart = segment.startElapsedRealtimeNanos
    val segmentDurationNanos = segment.durationMillis * NANOS_PER_MILLISECOND
    if (segmentDurationNanos <= 0L) return emptyList()
    val segmentEnd = segmentStart + segmentDurationNanos
    return gaps.mapNotNull { gap ->
        val gapStart = maxOf(gap.startElapsedRealtimeNanos, segmentStart)
        val gapEnd = minOf(gap.endElapsedRealtimeNanos ?: segmentEnd, segmentEnd)
        if (gapEnd <= gapStart) {
            null
        } else {
            WaveformGap(
                startFraction = (gapStart - segmentStart).toFloat() / segmentDurationNanos,
                endFraction = (gapEnd - segmentStart).toFloat() / segmentDurationNanos,
            )
        }
    }
}

private const val NANOS_PER_MILLISECOND = 1_000_000L
