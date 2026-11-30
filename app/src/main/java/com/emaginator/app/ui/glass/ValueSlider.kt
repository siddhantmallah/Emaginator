package com.emaginator.app.ui.glass

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.emaginator.app.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.sign

/**
 * Thin, precise slider. Drag is relative (no jumps), it detents at zero with a haptic tick,
 * and a double-tap resets it.
 */
@Composable
fun ValueSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    bipolar: Boolean,
    modifier: Modifier = Modifier,
) {
    val min = if (bipolar) -1f else 0f
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val haptic = LocalHapticFeedback.current
    val raw = remember { mutableFloatStateOf(0f) }

    Box(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .pointerInput(bipolar) {
                detectTapGestures(onDoubleTap = {
                    change(0f); finished()
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                })
            }
            .pointerInput(bipolar) {
                detectHorizontalDragGestures(
                    onDragStart = { raw.floatValue = current },
                    onDragEnd = { finished() },
                    onDragCancel = { finished() },
                ) { ch, dx ->
                    ch.consume()
                    val span = (1f - min)
                    val before = raw.floatValue
                    raw.floatValue = (raw.floatValue + dx / size.width * span * 0.9f).coerceIn(min, 1f)
                    // Magnetic detent around zero.
                    var v = raw.floatValue
                    if (abs(v) < 0.025f) v = 0f
                    if (bipolar && before.sign != raw.floatValue.sign && before != 0f) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    change(v)
                }
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val cy = size.height / 2f
            val w = size.width
            val pad = 12.dp.toPx()
            val usable = w - pad * 2
            fun xOf(v: Float) = pad + (v - min) / (1f - min) * usable

            // Ruler ticks.
            val ticks = 40
            for (i in 0..ticks) {
                val x = pad + usable * i / ticks
                val major = i % 10 == 0
                drawLine(
                    color = Color.White.copy(alpha = if (major) 0.45f else 0.18f),
                    start = Offset(x, cy - if (major) 7.dp.toPx() else 4.dp.toPx()),
                    end = Offset(x, cy + if (major) 7.dp.toPx() else 4.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            val origin = xOf(if (bipolar) 0f else min)
            val x = xOf(value)
            drawLine(
                Palette.Accent, Offset(origin, cy), Offset(x, cy),
                strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round,
            )
            drawCircle(Color.Black.copy(alpha = 0.25f), radius = 11.dp.toPx(), center = Offset(x, cy + 1.dp.toPx()))
            drawCircle(Palette.Text, radius = 10.dp.toPx(), center = Offset(x, cy))
            drawCircle(Palette.Accent, radius = 3.dp.toPx(), center = Offset(x, cy))
        }
    }
}
