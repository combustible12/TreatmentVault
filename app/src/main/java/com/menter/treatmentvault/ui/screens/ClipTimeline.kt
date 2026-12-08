package com.menter.treatmentvault.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

// Two independent touch areas share one time scale. The playhead stays
// draggable even when it is exactly on top of a selection boundary.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClipTimeline(
    total: Long, range: ClipRange, playback: ClipPlayback,
    seekEnabled: Boolean, editEnabled: Boolean, change: (ClipRange) -> Unit,
) {
    val position = playback.position.coerceIn(0L, total)
    val scale = 0f..total.toFloat()
    val handle = Modifier.width(24.dp).height(40.dp)
    val track = Modifier.fillMaxWidth().height(4.dp)
    Box(Modifier.fillMaxWidth()) {
        Column {
            Slider(
                value = position.toFloat(), valueRange = scale, enabled = seekEnabled,
                onValueChange = { playback.drag(it.roundToLong().coerceIn(0L, total)) },
                onValueChangeFinished = playback::finishDrag,
                modifier = Modifier.fillMaxWidth().height(48.dp).semantics {
                    contentDescription = "播放位置"
                    stateDescription = clipTime(position)
                },
                thumb = { Spacer(handle) }, track = { Spacer(track) },
            )
            RangeSlider(
                value = range.start.toFloat()..range.end.toFloat(), valueRange = scale, enabled = editEnabled,
                onValueChange = {
                    // Leave the untouched endpoint exact, including a live mark between tenths.
                    val a = if (it.start == range.start.toFloat()) range.start else (it.start / 100f).roundToLong() * 100
                    val b = when (it.endInclusive) {
                        range.end.toFloat() -> range.end
                        total.toFloat() -> total
                        else -> ((it.endInclusive / 100f).roundToLong() * 100).coerceAtMost(total)
                    }
                    if (a < b) change(ClipRange(a, b))
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                startThumb = { Spacer(handle) }, endThumb = { Spacer(handle) }, track = { Spacer(track) },
            )
        }
        Canvas(Modifier.matchParentSize()) {
            val inset = 12.dp.toPx()
            fun x(ms: Long): Float {
                val fraction = ms.toFloat() / total
                return inset + (size.width - 2 * inset) *
                    (if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction)
            }
            val y = 39.dp.toPx()
            val selected = Color(0xFF8A8A8A)
            val pointer = Color(0xFF414141)
            drawLine(Color(0xFFD4D4D4), Offset(x(0), y), Offset(x(total), y), 8.dp.toPx(), StrokeCap.Round)
            drawLine(selected, Offset(x(range.start), y), Offset(x(range.end), y), 8.dp.toPx(), StrokeCap.Round)
            for (edge in listOf(range.start, range.end)) {
                val bottom = Offset(x(edge), 68.dp.toPx())
                drawLine(selected, Offset(x(edge), y), bottom, 4.dp.toPx(), StrokeCap.Round)
                drawCircle(selected, 7.dp.toPx(), bottom)
            }
            val head = Offset(x(position), 18.dp.toPx())
            drawLine(pointer, head, Offset(head.x, y + 7.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
            drawCircle(pointer, 9.dp.toPx(), head)
        }
    }
}
