package com.echovault.app.transcription

import android.net.Uri
import android.util.Log
import com.echovault.app.DiagnosticComponent
import com.echovault.app.DiagnosticEvent
import com.echovault.app.recordAppDiagnostic
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.echovault.app.Waveform
import com.echovault.app.WaveformGap
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.library.DecryptingDataSource
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.RecordingGapEntity
import com.echovault.app.storage.RecordingSessionEntity
import com.echovault.app.storage.SegmentFileState
import com.echovault.app.storage.TranscriptEntity
import com.echovault.app.storage.TranscriptRevisionEntity
import com.echovault.app.storage.TranscriptSegmentEntity
import java.io.File
import java.util.Date
import java.text.DateFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class TranscriptEntry(
    val transcript: TranscriptEntity,
    val session: RecordingSessionEntity,
    val segment: AudioSegmentEntity,
    val spans: List<TranscriptSegmentEntity>,
    val gaps: List<RecordingGapEntity>,
)

internal fun completedTranscriptJobVersions(jobs: List<TranscriptionJob>): Map<String, Long> =
    jobs.asSequence()
        .filter { it.state == TranscriptionJobState.COMPLETED }
        .associate { it.spec.jobId to it.updatedAtMillis }

internal fun hasNewlyCompletedTranscription(
    previousVersions: Map<String, Long>,
    currentJobs: List<TranscriptionJob>,
): Boolean = currentJobs.any {
    it.state == TranscriptionJobState.COMPLETED &&
        previousVersions[it.spec.jobId] != it.updatedAtMillis
}

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
internal fun TranscriptionScreen(
    crypto: SessionCrypto,
    isCaptureActive: Boolean,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context, crypto) { RecordingCatalogRepository(context, crypto) }
    val queue = remember(repository) { TranscriptionQueue(repository) }
    val workScheduler = remember(context) { TranscriptionWorkScheduler(context) }
    val modelStager = remember(context) { ModelImportStager(File(context.filesDir, "models")) }
    val transcriptionPreferences = remember(context) { TranscriptionPreferences(context) }
    val player = remember(context) { ExoPlayer.Builder(context).build() }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var showTranscriptionTools by rememberSaveable { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<TranscriptEntry>>(emptyList()) }
    var jobs by remember { mutableStateOf<List<TranscriptionJob>>(emptyList()) }
    var selectedTranscriptId by remember { mutableStateOf<Long?>(null) }
    var revisions by remember { mutableStateOf<List<TranscriptRevisionEntity>>(emptyList()) }
    var waveformPeaks by remember { mutableStateOf<ByteArray?>(null) }
    var editedText by remember { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var statusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var catalogInitialized by remember { mutableStateOf(false) }
    var installedModels by remember { mutableStateOf<List<InstalledModelRecord>>(emptyList()) }
    var autoTranscribeMode by remember {
        mutableStateOf(transcriptionPreferences.autoTranscribeMode())
    }
    var offerBackfill by remember { mutableStateOf(false) }
    var refreshVersion by remember { mutableStateOf(0) }
    var completedJobVersions by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var isPlaying by remember { mutableStateOf(false) }
    var playbackPositionMillis by remember { mutableStateOf(0L) }

    LaunchedEffect(repository, isCaptureActive, query, refreshVersion) {
        try {
            if (isCaptureActive) {
                catalogInitialized = false
            } else if (!catalogInitialized) {
                withContext(Dispatchers.IO) { repository.initialize() }
                catalogInitialized = true
            }
            delay(180)
            val searchQuery = toFtsQuery(query)
            val loaded = withContext(Dispatchers.IO) {
                val sessions = repository.sessions().associateBy(RecordingSessionEntity::sessionId)
                val transcripts = when {
                    query.isBlank() -> repository.transcripts()
                    searchQuery.isBlank() -> emptyList()
                    else -> {
                        val exactMatches = repository.searchTranscripts(searchQuery)
                        val romanizedMatches = repository.transcripts().filter {
                            TeluguRomanizer.matchesSearch(it.text, query)
                        }
                        (exactMatches + romanizedMatches)
                            .distinctBy { it.transcriptId }
                            .sortedByDescending { it.updatedWallTimeMillis }
                    }
                }
                transcripts.mapNotNull { transcript ->
                    val session = sessions[transcript.sessionId] ?: return@mapNotNull null
                    val segment = repository.segments(transcript.sessionId)
                        .firstOrNull { it.segmentIndex == transcript.segmentIndex }
                        ?: return@mapNotNull null
                    TranscriptEntry(
                        transcript = transcript,
                        session = session,
                        segment = segment,
                        spans = repository.transcriptSegments(transcript.transcriptId),
                        gaps = repository.gaps(transcript.sessionId),
                    )
                } to queue.all()
            }
            entries = loaded.first
            jobs = loaded.second
            completedJobVersions = completedTranscriptJobVersions(loaded.second)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            recordAppDiagnostic(
                context,
                DiagnosticComponent.UI,
                DiagnosticEvent.TRANSCRIPT_CATALOG_LOAD_FAILED,
                failure = exception,
            )
            Log.e("EchoVaultTranscripts", "Catalog load failed: ${exception.javaClass.simpleName}")
            error = "Transcripts could not be loaded. Your recordings were not changed."
        }
    }

    LaunchedEffect(queue) {
        while (true) {
            delay(3_000)
            try {
                val latestJobs = withContext(Dispatchers.IO) { queue.all() }
                val transcriptChanged = hasNewlyCompletedTranscription(
                    completedJobVersions,
                    latestJobs,
                )
                completedJobVersions = completedTranscriptJobVersions(latestJobs)
                jobs = latestJobs
                if (transcriptChanged) refreshVersion += 1
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                recordAppDiagnostic(
                    context,
                    DiagnosticComponent.UI,
                    DiagnosticEvent.TRANSCRIPT_QUEUE_REFRESH_FAILED,
                    failure = exception,
                )
                Log.e("EchoVaultTranscripts", "Transcription queue refresh failed: ${exception.javaClass.simpleName}")
                error = "Transcription status could not be refreshed."
            }
        }
    }

    LaunchedEffect(modelStager, refreshVersion) {
        try {
            installedModels = withContext(Dispatchers.IO) { modelStager.installedModels() }
        } catch (exception: Exception) {
            recordAppDiagnostic(
                context,
                DiagnosticComponent.UI,
                DiagnosticEvent.TRANSCRIPT_MODEL_LOAD_FAILED,
                failure = exception,
            )
            Log.e("EchoVaultTranscripts", "Installed model load failed: ${exception.javaClass.simpleName}")
            error = "Installed models could not be loaded."
        }
    }

    fun requestBackfill() {
        val model = installedModels.preferredTranscriptionModel()
        if (model == null) {
            error = "Import a speech model first to enable transcription."
            onOpenModels()
            return
        }
        scope.launch {
            try {
                val activeCount = withContext(Dispatchers.IO) {
                    val segments = repository.sessions().flatMap { session ->
                        repository.segments(session.sessionId)
                    }.filter { it.state != SegmentFileState.CORRUPT }
                    var count = 0
                    segments.forEach { segment ->
                        val job = queue.enqueue(
                            TranscriptionJobSpec(
                                sessionId = segment.sessionId,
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
                            queue.retry(job.spec.jobId, System.currentTimeMillis())
                            scheduledJob = queue.get(job.spec.jobId) ?: job
                        }
                        if (scheduledJob.state == TranscriptionJobState.QUEUED) {
                            workScheduler.schedule(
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
                    "No existing recordings need transcription."
                } else {
                    "Queued or already processing $activeCount existing recording(s)."
                }
                refreshVersion += 1
            } catch (exception: Exception) {
                error = exception.message ?: "Existing recordings could not be queued."
            }
        }
    }

    fun updateAutoTranscribeMode(mode: AutoTranscribeMode) {
        val previousMode = autoTranscribeMode
        try {
            transcriptionPreferences.setAutoTranscribeMode(mode)
            autoTranscribeMode = mode
            error = null
            statusMessage = "Auto-transcription set to ${autoTranscribeModeName(mode)}."
            if (previousMode == AutoTranscribeMode.OFF && mode != AutoTranscribeMode.OFF) {
                offerBackfill = true
            }
        } catch (exception: Exception) {
            error = exception.message ?: "Auto-transcription setting could not be saved."
        }
    }

    val selected = entries.firstOrNull {
        it.transcript.transcriptId == selectedTranscriptId
    }
    LaunchedEffect(selected?.transcript?.transcriptId, refreshVersion) {
        if (selected == null) {
            revisions = emptyList()
            waveformPeaks = null
            editedText = ""
        } else {
            editedText = selected.transcript.text
            try {
                val loaded = withContext(Dispatchers.IO) {
                    repository.transcriptRevisions(selected.transcript.transcriptId) to
                        repository.waveformPeaks(selected.segment)
                }
                revisions = loaded.first
                waveformPeaks = loaded.second
            } catch (exception: Exception) {
                error = exception.message ?: "Transcript details could not be loaded."
            }
        }
    }

    LaunchedEffect(player) {
        while (true) {
            isPlaying = player.isPlaying
            playbackPositionMillis = player.currentPosition.coerceAtLeast(0)
            delay(250)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(playbackException: PlaybackException) {
                error = playbackException.message ?: "Recording playback failed."
                isPlaying = false
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    fun play(entry: TranscriptEntry, positionMillis: Long) {
        try {
            val file = File(File(context.filesDir, "sessions"), entry.segment.audioFileRelativePath)
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMimeType(MimeTypes.AUDIO_AAC)
                .build()
            val source = ProgressiveMediaSource.Factory(
                DecryptingDataSource.Factory(File(context.filesDir, "sessions"), crypto),
            ).createMediaSource(item)
            player.setMediaSource(source)
            player.prepare()
            player.seekTo(positionMillis.coerceIn(0, entry.segment.durationMillis))
            playbackPositionMillis = positionMillis.coerceAtLeast(0)
            player.play()
            error = null
        } catch (exception: Exception) {
            error = exception.message ?: "Recording playback could not start."
        }
    }

    val segmentTimelineStartMillis = selected?.let { entry ->
        ((entry.segment.startElapsedRealtimeNanos - entry.session.startedElapsedRealtimeNanos) /
            NANOS_PER_MILLISECOND).coerceAtLeast(0)
    } ?: 0L
    val activeSpan = selected?.let {
        activeTranscriptSpan(
            it.spans.map { span -> span.toTranscriptSpan() },
            segmentTimelineStartMillis,
            playbackPositionMillis,
        )
    }
    val amplitudes = waveformPeaks?.map { it.toInt() and 0xff }.orEmpty()
    val durationMillis = selected?.segment?.durationMillis?.coerceAtLeast(1) ?: 1L
    val activeJobCount = jobs.count {
        it.state == TranscriptionJobState.QUEUED || it.state == TranscriptionJobState.RUNNING
    }
    val failedJobCount = jobs.count { it.state == TranscriptionJobState.FAILED }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.semantics { contentDescription = "Back to recorder" },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Transcripts", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Search and review encrypted local text",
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
                    Icon(Icons.Outlined.Security, contentDescription = null)
                    Text(
                        "Speech models run on-device. Imported model files are stored privately and checked against recorded SHA-256 hashes before use.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            OutlinedButton(
                onClick = onOpenModels,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Inventory2, contentDescription = null)
                Text("Manage speech models", modifier = Modifier.padding(start = 8.dp))
            }
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "${entries.size} saved transcript(s)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            "$activeJobCount processing or queued · $failedJobCount need retry · " +
                                "${installedModels.size} imported model(s)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search transcripts") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.isNotBlank()) {
                    {
                        TextButton(onClick = { query = "" }) { Text("Clear") }
                    }
                } else {
                    null
                },
                singleLine = true,
            )
            error?.let { message ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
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
            if (error == null) statusMessage?.let { message ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            message,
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

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) {
                        showTranscriptionTools = !showTranscriptionTools
                    }
                    .semantics {
                        stateDescription = if (showTranscriptionTools) "Expanded" else "Collapsed"
                    },
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Transcription settings & jobs", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "$activeJobCount active · $failedJobCount failed · ${installedModels.size} models",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        if (showTranscriptionTools) {
                            Icons.Outlined.ExpandLess
                        } else {
                            Icons.Outlined.ExpandMore
                        },
                        contentDescription = null,
                    )
                }
            }
            if (showTranscriptionTools) {
                SectionTitle("AI settings")
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Auto-transcribe new recordings",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterChip(
                                selected = autoTranscribeMode == AutoTranscribeMode.OFF,
                                onClick = { updateAutoTranscribeMode(AutoTranscribeMode.OFF) },
                                label = { Text("Off") },
                            )
                            FilterChip(
                                selected = autoTranscribeMode == AutoTranscribeMode.WHILE_CHARGING,
                                onClick = {
                                    updateAutoTranscribeMode(AutoTranscribeMode.WHILE_CHARGING)
                                },
                                label = { Text("While charging") },
                            )
                            FilterChip(
                                selected = autoTranscribeMode == AutoTranscribeMode.ANYTIME,
                                onClick = { updateAutoTranscribeMode(AutoTranscribeMode.ANYTIME) },
                                label = { Text("Anytime") },
                            )
                        }
                        Text(
                            "While charging is the default. Transcription is local and never runs in the recording path.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (installedModels.isEmpty()) {
                            Text(
                                "Import a speech model first to enable transcription.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onOpenModels) { Text("Open Models") }
                        }
                    }
                }
                if (offerBackfill) {
                    AlertDialog(
                        onDismissRequest = { offerBackfill = false },
                        title = { Text("Backfill existing recordings?") },
                        text = {
                            Text(
                                "Queue finalized recordings already in your library using the selected on-device model.",
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    offerBackfill = false
                                    requestBackfill()
                                },
                            ) { Text("Backfill") }
                        },
                        dismissButton = {
                            TextButton(onClick = { offerBackfill = false }) { Text("Not now") }
                        },
                    )
                }

                SectionTitle("Processing queue")
                if (jobs.isEmpty()) {
                    Text(
                        "No queued transcription jobs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    jobs.forEach { job ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    "${job.spec.modelId} · ${job.state.name.lowercase()}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "Segment ${job.spec.segmentIndex} · attempt ${job.attemptCount}" +
                                        (job.errorCode?.let { " · ${transcriptionErrorMessage(it)}" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (job.state == TranscriptionJobState.FAILED) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                if (job.state == TranscriptionJobState.QUEUED) {
                                    Text(
                                        "Waiting for battery and storage conditions; automatic jobs may also wait for charging.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (job.state == TranscriptionJobState.FAILED) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        if (queue.retry(job.spec.jobId, System.currentTimeMillis())) {
                                                            workScheduler.schedule(
                                                                job.spec.jobId,
                                                                AutoTranscribeMode.ANYTIME,
                                                                userInitiated = true,
                                                            )
                                                        }
                                                    }
                                                    refreshVersion += 1
                                                } catch (exception: Exception) {
                                                    statusMessage = null
                                                    error = exception.message ?: "Transcription retry failed."
                                                }
                                            }
                                        },
                                    ) { Text("Retry") }
                                } else if (job.state == TranscriptionJobState.QUEUED ||
                                    job.state == TranscriptionJobState.RUNNING
                                ) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        queue.cancel(job.spec.jobId, System.currentTimeMillis())
                                                        workScheduler.cancel(job.spec.jobId)
                                                    }
                                                    refreshVersion += 1
                                                } catch (exception: Exception) {
                                                    statusMessage = null
                                                    error = exception.message ?: "Transcription could not be cancelled."
                                                }
                                            }
                                        },
                                    ) { Text("Cancel") }
                                }
                            }
                        }
                    }
                }
                Text(
                    "Transcription runs on-device and remains isolated from recording. Automatic jobs wait for their configured power condition.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SectionTitle("On-device settings")
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Imported speech models stay in app-private storage. Model files are trusted as supplied by you; EchoVault records their file hashes and checks them before use.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            SectionTitle(if (query.isBlank()) "Saved transcripts" else "Search results")
            if (entries.isEmpty()) {
                Text(
                    if (query.isBlank()) {
                        "No transcripts yet. Audio remains unchanged and available in Library."
                    } else {
                        "No transcript matches this search."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.forEach { entry ->
                    val selectedEntry = selected?.transcript?.transcriptId == entry.transcript.transcriptId
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) {
                                selectedTranscriptId = entry.transcript.transcriptId
                            }
                            .semantics {
                                stateDescription = if (selectedEntry) "Selected" else "Not selected"
                            },
                        colors = CardDefaults.cardColors(
                            containerColor = if (selectedEntry) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                    .format(Date(entry.session.startedWallTimeMillis)),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                "Segment ${entry.segment.segmentIndex} · ${entry.transcript.languageTag ?: "language unknown"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "${entry.transcript.modelId} · revision ${entry.transcript.modelRevision.take(12)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                entry.transcript.text.ifBlank { "No recognized words in this segment." },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 4,
                            )
                            val romanizedText = TeluguRomanizer.transliterate(entry.transcript.text)
                            if (romanizedText != entry.transcript.text) {
                                Text(
                                    "Romanized · $romanizedText",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { selectedTranscriptId = entry.transcript.transcriptId },
                                ) { Text("Review") }
                                TextButton(
                                    onClick = {
                                        val seek = entry.spans.firstOrNull()
                                            ?.toTranscriptSpan()
                                            ?.seekPositionMillis(
                                                entry.timelineStartMillis(),
                                                entry.segment.durationMillis,
                                            ) ?: 0L
                                        selectedTranscriptId = entry.transcript.transcriptId
                                        play(entry, seek)
                                    },
                                    enabled = entry.segment.state == SegmentFileState.FINALIZED,
                                ) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                                    Text("Jump to audio")
                                }
                            }
                        }
                    }
                }
            }

            selected?.let { entry ->
                SectionTitle("Transcript detail")
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "Playback · ${formatPosition(playbackPositionMillis)} / " +
                                formatPosition(entry.segment.durationMillis),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "${entry.transcript.modelId} · revision ${entry.transcript.modelRevision.take(12)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Waveform(
                            amplitudes = amplitudes,
                            progress = (playbackPositionMillis.toFloat() / durationMillis).coerceIn(0f, 1f),
                            gaps = waveformGaps(entry),
                            placeholder = waveformPeaks == null || amplitudes.isEmpty(),
                            accessibilityLabel =
                                "Playback waveform for transcript segment ${entry.segment.segmentIndex}. " +
                                    "Seekable; known gaps are indicated.",
                            accessibilityStateDescription =
                                "Playback position ${formatPosition(playbackPositionMillis)} of " +
                                    formatPosition(entry.segment.durationMillis),
                            onSeek = { fraction ->
                                val target = (fraction * entry.segment.durationMillis).toLong()
                                playbackPositionMillis = target
                                play(entry, target)
                            },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(formatPosition(playbackPositionMillis), style = MaterialTheme.typography.labelMedium)
                            FilledTonalButton(
                                onClick = {
                                    if (isPlaying) player.pause() else play(entry, playbackPositionMillis)
                                },
                            ) {
                                Icon(
                                    if (isPlaying) Icons.Outlined.GraphicEq else Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(if (isPlaying) "Pause" else "Play")
                            }
                            Text(formatPosition(entry.segment.durationMillis), style = MaterialTheme.typography.labelMedium)
                        }
                        activeSpan?.let {
                            val romanizedText = TeluguRomanizer.transliterate(it.text)
                            Text(
                                if (romanizedText == it.text) {
                                    "Now playing · ${it.text}"
                                } else {
                                    "Now playing · ${it.text}\nRomanized · $romanizedText"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Text("Tap a phrase to seek", style = MaterialTheme.typography.labelLarge)
                        if (entry.spans.isEmpty()) {
                            Text(entry.transcript.text, style = MaterialTheme.typography.bodyMedium)
                            val romanizedText = TeluguRomanizer.transliterate(entry.transcript.text)
                            if (romanizedText != entry.transcript.text) {
                                Text("Romanized · $romanizedText", style = MaterialTheme.typography.bodySmall)
                            }
                        } else {
                            entry.spans.forEach { span ->
                                val displaySpan = span.toTranscriptSpan()
                                val relativeStart = displaySpan.seekPositionMillis(
                                    entry.timelineStartMillis(),
                                    entry.segment.durationMillis,
                                )
                                val highlighted = activeSpan == displaySpan
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) {
                                            relativeStart?.let { play(entry, it) }
                                        },
                                    color = if (highlighted) {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                    shape = MaterialTheme.shapes.medium,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            formatPosition(relativeStart ?: 0),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(span.text, style = MaterialTheme.typography.bodyMedium)
                                            val romanizedText = TeluguRomanizer.transliterate(span.text)
                                            if (romanizedText != span.text) {
                                                Text(
                                                    romanizedText,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = editedText,
                            onValueChange = { editedText = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Edit transcript") },
                            minLines = 3,
                        )
                        val editedRomanizedText = TeluguRomanizer.transliterate(editedText)
                        if (editedRomanizedText != editedText) {
                            Text(
                                "Romanized preview · $editedRomanizedText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            enabled = editedText.isNotBlank() &&
                                editedText != entry.transcript.text,
                            onClick = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            repository.saveTranscript(
                                                sessionId = entry.transcript.sessionId,
                                                segmentIndex = entry.transcript.segmentIndex,
                                                languageTag = entry.transcript.languageTag,
                                                modelId = "user-edit",
                                                modelRevision = "manual",
                                                text = editedText,
                                                createdWallTimeMillis = System.currentTimeMillis(),
                                            )
                                        }
                                        refreshVersion += 1
                                    } catch (exception: Exception) {
                                        error = exception.message ?: "Transcript edit could not be saved."
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Save, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text("Save edit")
                        }

                        SectionTitle("Revision history")
                        if (revisions.isEmpty()) {
                            Text("No saved revisions.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            revisions.asReversed().forEach { revision ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "Revision ${revision.revisionNumber} · ${revision.modelId}",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    Text(revision.text, style = MaterialTheme.typography.bodySmall)
                                    val romanizedText = TeluguRomanizer.transliterate(revision.text)
                                    if (romanizedText != revision.text) {
                                        Text(
                                            "Romanized · $romanizedText",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(
                                        enabled = revision.text != entry.transcript.text,
                                        onClick = {
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        repository.saveTranscript(
                                                            sessionId = entry.transcript.sessionId,
                                                            segmentIndex = entry.transcript.segmentIndex,
                                                            languageTag = revision.languageTag,
                                                            modelId = "user-edit",
                                                            modelRevision = "manual",
                                                            text = revision.text,
                                                            createdWallTimeMillis = System.currentTimeMillis(),
                                                        )
                                                    }
                                                    refreshVersion += 1
                                                } catch (exception: Exception) {
                                                    error = exception.message ?: "Transcript revision could not be restored."
                                                }
                                            }
                                        },
                                    ) { Text("Restore as new revision") }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

private fun TranscriptEntry.timelineStartMillis(): Long =
    ((segment.startElapsedRealtimeNanos - session.startedElapsedRealtimeNanos) /
        NANOS_PER_MILLISECOND).coerceAtLeast(0)

private fun TranscriptSegmentEntity.toTranscriptSpan() = TranscriptSpan(
    startTimeMillis = startTimeMillis,
    endTimeMillis = endTimeMillis,
    text = text,
    languageTag = languageTag,
    confidence = confidence,
)

private fun waveformGaps(entry: TranscriptEntry): List<WaveformGap> {
    val segmentStart = entry.segment.startElapsedRealtimeNanos
    val durationNanos = entry.segment.durationMillis * NANOS_PER_MILLISECOND
    if (durationNanos <= 0) return emptyList()
    return entry.gaps.mapNotNull { gap ->
        val rawStart = gap.startElapsedRealtimeNanos - segmentStart
        val rawEnd = (gap.endElapsedRealtimeNanos ?: gap.startElapsedRealtimeNanos) - segmentStart
        val start = rawStart.coerceIn(0, durationNanos)
        val end = rawEnd.coerceIn(0, durationNanos)
        if (end <= start) null else WaveformGap(
            startFraction = start.toFloat() / durationNanos,
            endFraction = end.toFloat() / durationNanos,
        )
    }
}

private fun toFtsQuery(text: String): String =
    Regex("[\\p{L}\\p{M}\\p{N}_]+")
        .findAll(text)
        .joinToString(" ") { "\"${it.value}\"" }

private fun formatPosition(positionMillis: Long): String {
    val totalSeconds = (positionMillis.coerceAtLeast(0) / 1_000)
    val hours = totalSeconds / 3_600
    val minutes = totalSeconds % 3_600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%02d:%02d".format(minutes, seconds)
    }
}

private fun autoTranscribeModeName(mode: AutoTranscribeMode): String = when (mode) {
    AutoTranscribeMode.OFF -> "Off"
    AutoTranscribeMode.WHILE_CHARGING -> "While charging"
    AutoTranscribeMode.ANYTIME -> "Anytime"
}

private const val NANOS_PER_MILLISECOND = 1_000_000L
