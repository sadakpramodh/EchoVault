package com.echovault.app.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.echovault.app.crypto.SessionCrypto
import com.echovault.app.library.LibraryPlaybackTarget
import com.echovault.app.settings.EchoVaultPreferences
import com.echovault.app.storage.RecordingCatalogRepository
import com.echovault.app.storage.RecordingSessionEntity
import com.echovault.app.storage.AudioSegmentEntity
import com.echovault.app.storage.TranscriptEntity
import com.echovault.app.storage.TranscriptSegmentEntity
import com.echovault.app.transcription.TeluguRomanizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class InsightTranscriptEntry(
    val transcript: TranscriptEntity,
    val session: RecordingSessionEntity,
    val segment: AudioSegmentEntity,
    val spans: List<TranscriptSegmentEntity>,
)

private data class InsightSnapshot(
    val recordings: List<InsightRecording>,
    val transcripts: List<InsightTranscript>,
    val transcriptEntries: List<InsightTranscriptEntry>,
)

@Composable
internal fun InsightsScreen(
    crypto: SessionCrypto,
    isCaptureActive: Boolean,
    onBack: () -> Unit,
    onOpenStorageSettings: () -> Unit,
    onPlayMoment: (LibraryPlaybackTarget) -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context, crypto) { RecordingCatalogRepository(context, crypto) }
    val preferences = remember(context) { EchoVaultPreferences(context) }
    var snapshot by remember { mutableStateOf<InsightSnapshot?>(null) }
    var loadError by rememberSaveable { mutableStateOf<String?>(null) }
    var period by rememberSaveable { mutableStateOf(InsightPeriod.WEEK) }
    var search by rememberSaveable { mutableStateOf("") }
    var diaryEnabled by rememberSaveable { mutableStateOf(preferences.aiDiaryEnabled()) }

    LaunchedEffect(repository, isCaptureActive) {
        try {
            snapshot = withContext(Dispatchers.IO) {
                if (!isCaptureActive) repository.initialize()
                val sessions = repository.sessions().associateBy(RecordingSessionEntity::sessionId)
                val segmentsBySession = sessions.keys.associateWith(repository::segments)
                val recordings = segmentsBySession.values.flatten().map { segment ->
                    InsightRecording(
                        sessionId = segment.sessionId,
                        segmentIndex = segment.segmentIndex,
                        startWallTimeMillis = segment.startWallTimeMillis,
                        timeZoneId = segment.timeZoneId,
                        durationMillis = segment.durationMillis,
                    )
                }
                val entries = repository.transcripts().mapNotNull { transcript ->
                    val session = sessions[transcript.sessionId] ?: return@mapNotNull null
                    val segment = segmentsBySession[transcript.sessionId].orEmpty()
                        .firstOrNull { it.segmentIndex == transcript.segmentIndex }
                        ?: return@mapNotNull null
                    InsightTranscriptEntry(
                        transcript = transcript,
                        session = session,
                        segment = segment,
                        spans = repository.transcriptSegments(transcript.transcriptId),
                    )
                }
                InsightSnapshot(
                    recordings = recordings,
                    transcripts = entries.map { entry ->
                        InsightTranscript(
                            sessionId = entry.transcript.sessionId,
                            segmentIndex = entry.transcript.segmentIndex,
                            createdWallTimeMillis = entry.transcript.createdWallTimeMillis,
                            text = entry.transcript.text,
                            speechDurationMillis = entry.spans.sumOf {
                                (it.endTimeMillis - it.startTimeMillis).coerceAtLeast(0)
                            },
                        )
                    },
                    transcriptEntries = entries,
                )
            }
            loadError = null
        } catch (exception: Exception) {
            loadError = "Local insights could not be loaded. Your recordings were not changed."
        }
    }

    val data = snapshot
    val today = LocalDate.now()
    val activity = remember(data) {
        data?.let { aggregateLocalActivity(it.recordings, it.transcripts) }.orEmpty()
    }
    val summary = remember(activity, period, today) {
        summarizePeriod(activity, period, today)
    }
    val diaryDate = remember(data) {
        data?.transcriptEntries
            ?.maxOfOrNull { entry ->
                Instant.ofEpochMilli(entry.segment.startWallTimeMillis)
                    .atZone(ZoneId.of(entry.segment.timeZoneId))
                    .toLocalDate()
            } ?: today
    }
    val diaryLines = remember(data, diaryDate) {
        data?.let { extractiveDiarySummary(diaryDate, it.recordings, it.transcripts) }.orEmpty()
    }
    val searchResults = remember(data, search) {
        val query = search.trim()
        if (query.isBlank()) emptyList() else data?.transcriptEntries.orEmpty()
            .filter { entry ->
                val romanized = TeluguRomanizer.transliterate(entry.transcript.text)
                entry.transcript.text.normalizedForSearch().contains(query.normalizedForSearch()) ||
                    romanized.normalizedForSearch().contains(query.normalizedForSearch())
            }
            .take(50)
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to recorder")
                }
                Column {
                    Text("Life dashboard", style = MaterialTheme.typography.headlineSmall)
                    Text("Private, on-device activity insights", style = MaterialTheme.typography.bodySmall)
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InsightPeriod.entries.forEach { option ->
                    FilterChip(
                        selected = period == option,
                        onClick = { period = option },
                        label = { Text(option.label) },
                    )
                }
            }
            if (data == null && loadError == null) {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            loadError?.let {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(it, modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("${summary.recordedMillis.formatDuration()} recorded", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "${summary.activeDays} active day(s) · ${summary.speechMillis.formatDuration()} transcribed speech · " +
                            "${summary.wordCount} words",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        periodComparison(summary.recordedMillis, summary.previousRecordedMillis),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Day × hour activity", style = MaterialTheme.typography.titleMedium)
                    Text("Recorded time by local weekday and starting hour.", style = MaterialTheme.typography.bodySmall)
                    ActivityHeatmap(summary.heatmap)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Shape of the week", style = MaterialTheme.typography.titleMedium)
                    WeekdayBars(summary.weekdayRecordedMillis)
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("AI Diary", style = MaterialTheme.typography.titleMedium)
                    if (diaryEnabled) {
                        Text(
                            "Extractive summary made on this device from your transcripts. No AI service is contacted.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(diaryDate.toString(), style = MaterialTheme.typography.labelLarge)
                        if (diaryLines.isEmpty()) {
                            Text("No completed transcript is available for this day.")
                        } else {
                            diaryLines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        }
                    } else {
                        Text("Opt in to show an on-device extractive daily summary.")
                        OutlinedButton(onClick = onOpenStorageSettings) {
                            Text("Open storage and privacy settings")
                        }
                    }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Ask your day", style = MaterialTheme.typography.titleMedium)
                    SearchField(search = search, onSearchChange = { search = it })
                    if (search.isNotBlank()) {
                        if (searchResults.isEmpty()) Text("No matching transcript was found.")
                        searchResults.forEach { entry ->
                            val match = entry.spans.firstOrNull { span ->
                                span.text.normalizedForSearch().contains(search.normalizedForSearch()) ||
                                    TeluguRomanizer.transliterate(span.text)
                                        .normalizedForSearch()
                                        .contains(search.normalizedForSearch())
                            }
                            val segmentOffsetMillis =
                                ((entry.segment.startElapsedRealtimeNanos -
                                    entry.session.startedElapsedRealtimeNanos) / NANOS_PER_MILLISECOND)
                                    .coerceAtLeast(0)
                            val playbackPosition = match?.let {
                                (it.startTimeMillis - segmentOffsetMillis)
                                    .coerceIn(0, entry.segment.durationMillis)
                            } ?: 0L
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    transcriptPreview(match?.text ?: entry.transcript.text.take(160)),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    "${entry.segment.startWallTimeMillis.toLocalLabel(entry.segment.timeZoneId)} · " +
                                        "segment ${entry.segment.segmentIndex}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = {
                                        onPlayMoment(
                                            LibraryPlaybackTarget(
                                                sessionId = entry.session.sessionId,
                                                segmentIndex = entry.segment.segmentIndex,
                                                positionMillis = playbackPosition,
                                            ),
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Play this moment") }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun ActivityHeatmap(values: Map<Pair<Int, Int>, Long>) {
    val maxValue = values.values.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.width(24.dp).height(112.dp),
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                listOf("S", "M", "T", "W", "T", "F", "S").forEach {
                    Text(it, style = MaterialTheme.typography.labelSmall)
                }
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(112.dp)
                    .semantics {
                        contentDescription =
                            "Activity heatmap, Sunday through Saturday and midnight through 11 PM. Darker cells mean more recorded time."
                    },
            ) {
                val horizontalGap = 2.dp.toPx()
                val verticalGap = 3.dp.toPx()
                val cellWidth = (size.width - 23 * horizontalGap) / 24
                val cellHeight = (size.height - 6 * verticalGap) / 7
                for (day in 0..6) {
                    for (hour in 0..23) {
                        val amount = values[day to hour] ?: 0L
                        val intensity = (amount.toFloat() / maxValue).coerceIn(0f, 1f)
                        drawRoundRect(
                            color = if (amount == 0L) inactive else active.copy(alpha = 0.2f + intensity * 0.8f),
                            topLeft = androidx.compose.ui.geometry.Offset(
                                hour * (cellWidth + horizontalGap),
                                day * (cellHeight + verticalGap),
                            ),
                            size = androidx.compose.ui.geometry.Size(cellWidth, cellHeight),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf("00:00", "06:00", "12:00", "18:00", "23:00").forEach {
                Text(it, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun WeekdayBars(values: Map<java.time.DayOfWeek, Long>) {
    val max = values.values.maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val barColor = MaterialTheme.colorScheme.primary
    val labels = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    Row(
        modifier = Modifier.fillMaxWidth().height(116.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        labels.forEachIndexed { index, label ->
            val day = if (index == 0) java.time.DayOfWeek.SUNDAY else java.time.DayOfWeek.of(index)
            val value = values[day] ?: 0L
            val height = (value.toFloat() / max * 76).coerceAtLeast(if (value > 0) 4f else 2f)
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height.dp)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRoundRect(color = barColor)
                    }
                }
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SearchField(search: String, onSearchChange: (String) -> Unit) {
    OutlinedTextField(
        value = search,
        onValueChange = onSearchChange,
        modifier = Modifier.fillMaxWidth(),
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        label = { Text("Search transcript text") },
        placeholder = { Text("Search your transcripts") },
        singleLine = true,
    )
}

private fun Long.formatDuration(): String {
    val totalMinutes = coerceAtLeast(0) / 60_000
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
}

private fun periodComparison(current: Long, previous: Long): String {
    if (previous <= 0) return if (current <= 0) "No recorded activity in this period." else "No activity in the previous period."
    val change = ((current - previous).toDouble() / previous * 100).toInt()
    val direction = if (change >= 0) "up" else "down"
    return "$direction ${kotlin.math.abs(change)}% from the previous period."
}

private fun Long.toLocalLabel(timeZoneId: String): String =
    DateTimeFormatter.ofPattern("MMM d, HH:mm")
        .withZone(ZoneId.of(timeZoneId))
        .format(Instant.ofEpochMilli(this))

private fun String.normalizedForSearch(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .lowercase(Locale.ROOT)

private fun transcriptPreview(text: String): String {
    val romanized = TeluguRomanizer.transliterate(text)
    return if (romanized == text) text else "$text\n$romanized"
}

private const val NANOS_PER_MILLISECOND = 1_000_000L
