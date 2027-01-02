package com.echovault.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.MaterialTheme
import kotlin.math.ceil
import kotlin.math.min

internal data class WaveformGap(
    val startFraction: Float,
    val endFraction: Float,
)

@Composable
internal fun Waveform(
    amplitudes: List<Int>,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    gaps: List<WaveformGap> = emptyList(),
    placeholder: Boolean = false,
    onSeek: ((Float) -> Unit)? = null,
    accessibilityLabel: String? = null,
    accessibilityStateDescription: String? = null,
    height: Dp = 88.dp,
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val barCorner = with(density) { 2.dp.toPx() }
    var dragProgress by remember { mutableStateOf<Float?>(null) }
    val shownProgress = dragProgress ?: progress
    val displayedAmplitudes = remember(amplitudes) { downsample(amplitudes, MAX_DRAW_BARS) }
    val description = accessibilityLabel ?: when {
        placeholder -> "Waveform is unavailable for this recording."
        progress != null -> "Playback waveform with position and known recording gaps."
        else -> "Live recording waveform."
    }

    val seekModifier = if (onSeek == null || placeholder || amplitudes.isEmpty()) {
        Modifier
    } else {
        Modifier
            .pointerInput(onSeek) {
                detectTapGestures { offset ->
                    val fraction = (offset.x / size.width).coerceIn(0f, 1f)
                    dragProgress = null
                    onSeek(fraction)
                }
            }
            .pointerInput(onSeek) {
                detectDragGestures(
                    onDragStart = { offset ->
                        dragProgress = (offset.x / size.width).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        dragProgress?.let(onSeek)
                        dragProgress = null
                    },
                    onDragCancel = { dragProgress = null },
                ) { change, _ ->
                    dragProgress = (change.position.x / size.width).coerceIn(0f, 1f)
                    change.consume()
                }
            }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(seekModifier)
            .semantics {
                contentDescription = description
                accessibilityStateDescription?.let { stateDescription = it }
                if (progress != null && onSeek != null && amplitudes.isNotEmpty()) {
                    progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(
                        current = shownProgress ?: progress,
                        range = 0f..1f,
                    )
                    setProgress { requested ->
                        onSeek(requested.coerceIn(0f, 1f))
                        true
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val centerY = size.height / 2f
            val barCount = displayedAmplitudes.size
            val gapPx = 3.dp.toPx()
            val barWidth = if (barCount > 0) {
                ((size.width - gapPx * (barCount - 1)) / barCount).coerceAtLeast(1.dp.toPx())
            } else {
                0f
            }
            val halfHeight = size.height * 0.42f

            if (placeholder || barCount == 0) {
                drawLine(
                    color = colors.outlineVariant,
                    start = Offset(0f, centerY),
                    end = Offset(size.width, centerY),
                    strokeWidth = 2.dp.toPx(),
                )
            } else {
                gaps.forEach { gap ->
                    val start = gap.startFraction.coerceIn(0f, 1f) * size.width
                    val end = gap.endFraction.coerceIn(0f, 1f) * size.width
                    if (end > start) {
                        drawRoundRect(
                            color = colors.error.copy(alpha = 0.16f),
                            topLeft = Offset(start, 0f),
                            size = Size(end - start, size.height),
                            cornerRadius = CornerRadius(10.dp.toPx()),
                        )
                    }
                }
                displayedAmplitudes.forEachIndexed { index, amplitude ->
                    val normalized = amplitude.coerceIn(0, 255) / 255f
                    val barHeight = (size.height * (0.12f + normalized * 0.78f))
                        .coerceAtLeast(3.dp.toPx())
                    val left = index * (barWidth + gapPx)
                    val fraction = (index + 0.5f) / barCount
                    val color = when {
                        shownProgress != null && fraction <= shownProgress -> colors.primary
                        normalized < 0.04f -> colors.outlineVariant
                        else -> colors.secondary
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(left, centerY - min(barHeight, halfHeight) / 2f),
                        size = Size(barWidth, min(barHeight, halfHeight)),
                        cornerRadius = CornerRadius(barCorner),
                    )
                }
            }

            shownProgress?.let { value ->
                val x = value.coerceIn(0f, 1f) * size.width
                drawLine(
                    color = colors.tertiary,
                    start = Offset(x, 2.dp.toPx()),
                    end = Offset(x, size.height - 2.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
    }
}

private fun downsample(values: List<Int>, maxBars: Int): List<Int> {
    if (values.size <= maxBars) return values
    val bucketSize = ceil(values.size.toFloat() / maxBars).toInt()
    return values.chunked(bucketSize).map { bucket -> bucket.maxOrNull() ?: 0 }
}

private const val MAX_DRAW_BARS = 112
