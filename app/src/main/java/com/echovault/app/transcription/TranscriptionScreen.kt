package com.echovault.app.transcription

import android.net.Uri
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

@OptIn(ExperimentalMaterial3Api::class)
@UnstableApi
@Composable
internal fun TranscriptionScreen(
    crypto: SessionCrypto,
    isCaptureActive: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context, crypto) { RecordingCatalogRepository(context, crypto) }
    val queue = remember(repository) { TranscriptionQueue(repository) }
    val player = remember(context) { ExoPlayer.Builder(context).build() }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<TranscriptEntry>>(emptyList()) }
    var jobs by remember { mutableStateOf<List<TranscriptionJob>>(emptyList()) }
    var selectedTranscriptId by remember { mutableStateOf<Long?>(null) }
    var revisions by remember { mutableStateOf<List<TranscriptRevisionEntity>>(emptyList()) }
    var waveformPeaks by remember { mutableStateOf<ByteArray?>(null) }
    var editedText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var catalogInitialized by remember { mutableStateOf(false) }
    var refreshVersion by remember { mutableStateOf(0) }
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
                    else -> repository.searchTranscripts(searchQuery)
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
            error = null
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e("EchoVaultTranscripts", "Catalog load failed: ${exception.javaClass.simpleName}")
            error = "Transcripts could not be loaded. Your recordings were not changed."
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
                        "Manual model import is being built. This screen does not run transcription yet; recordings remain local.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search transcripts") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
            )

            error?.let { message ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Text(
                        message,
                        modifier = Modifier.padding(14.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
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
                                    (job.errorCode?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                "Queued work is persisted, but scheduling and model execution are not connected yet.",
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
                        "Model catalog and file validation are in place, but file picking and adapter test-loading are not wired into the app yet.",
                        style = MaterialTheme.typography.bodySmall,
                    )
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
                            .clickable { selectedTranscriptId = entry.transcript.transcriptId },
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
                                entry.transcript.text.ifBlank { "No recognized words in this segment." },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 4,
                            )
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
                        Waveform(
                            amplitudes = amplitudes,
                            progress = (playbackPositionMillis.toFloat() / durationMillis).coerceIn(0f, 1f),
                            gaps = waveformGaps(entry),
                            placeholder = waveformPeaks == null || amplitudes.isEmpty(),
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
                            Text(
                                "Now playing · ${it.text}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Text("Tap a phrase to seek", style = MaterialTheme.typography.labelLarge)
                        if (entry.spans.isEmpty()) {
                            Text(entry.transcript.text, style = MaterialTheme.typography.bodyMedium)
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
                                        .clickable {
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
                                        Text(span.text, style = MaterialTheme.typography.bodyMedium)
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

private const val NANOS_PER_MILLISECOND = 1_000_000L
