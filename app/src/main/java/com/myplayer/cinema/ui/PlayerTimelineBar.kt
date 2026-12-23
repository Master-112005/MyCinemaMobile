package com.myplayer.cinema.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.myplayer.cinema.util.timeText

/**
 * Scrub bar with a buffered rail. Dragging previews the target in the pill
 * above and only seeks when the finger lifts.
 */
@Composable
fun TimelineBar(
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    scrubMs: Long?,
    onScrubStart: () -> Unit,
    onScrubPreview: (Long) -> Unit,
    onScrubEnd: (Long?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration by rememberUpdatedState(durationMs)
    val endCallback by rememberUpdatedState(onScrubEnd)
    val startCallback by rememberUpdatedState(onScrubStart)
    val previewCallback by rememberUpdatedState(onScrubPreview)
    val shownMs = (scrubMs ?: positionMs).coerceAtLeast(0L)
    val progress = if (durationMs > 0) (shownMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val buffered = if (durationMs > 0) (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Column(modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val dur = duration
                        if (dur > 0 && size.width > 0) {
                            val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            startCallback()
                            endCallback((fraction * dur).toLong().coerceIn(0L, dur))
                        }
                    }
                }
                .pointerInput(Unit) {
                    var startPosition = 0L
                    var current = 0L
                    var accumulated = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val dur = duration
                            if (dur > 0 && size.width > 0) {
                                val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                startPosition = (fraction * dur).toLong().coerceIn(0L, dur)
                                current = startPosition
                                accumulated = 0f
                                startCallback()
                                previewCallback(current)
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            val dur = duration
                            if (dur > 0 && size.width > 0) {
                                change.consume()
                                accumulated += dragAmount
                                current = (startPosition + (accumulated / size.width.toFloat() * dur).toLong())
                                    .coerceIn(0L, dur)
                                previewCallback(current)
                            }
                        },
                        onDragEnd = {
                            if (duration > 0) endCallback(current)
                        },
                        onDragCancel = {
                            endCallback(null)
                        },
                    )
                },
        ) {
            val centerY = size.height / 2f
            val trackHeight = 4.dp.toPx()
            val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)
            val railLeft = 0f
            val railWidth = size.width
            drawRoundRect(
                color = Color.White.copy(alpha = 0.2f),
                topLeft = Offset(railLeft, centerY - trackHeight / 2f),
                size = Size(railWidth, trackHeight),
                cornerRadius = corner,
            )
            if (buffered > 0f) {
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.38f),
                    topLeft = Offset(railLeft, centerY - trackHeight / 2f),
                    size = Size(railWidth * buffered, trackHeight),
                    cornerRadius = corner,
                )
            }
            if (progress > 0f) {
                drawRoundRect(
                    color = CinemaColors.Accent,
                    topLeft = Offset(railLeft, centerY - trackHeight / 2f),
                    size = Size(railWidth * progress, trackHeight),
                    cornerRadius = corner,
                )
            }
            drawCircle(
                color = Color.White,
                radius = (if (scrubMs != null) 8.dp.toPx() else 6.dp.toPx()),
                center = Offset((railWidth * progress).coerceIn(0f, railWidth), centerY),
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = timeText(shownMs / 1000.0),
                color = CinemaColors.InkDim,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "  /  ${timeText(durationMs / 1000.0)}",
                color = CinemaColors.Muted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
