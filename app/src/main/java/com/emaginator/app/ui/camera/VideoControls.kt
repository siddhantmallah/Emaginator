package com.emaginator.app.ui.camera

import android.util.Size
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette

private val RecordRed = Color(0xFFFF3B30)

/** Video shutter: a red dot that turns into a rounded square while recording. */
@Composable
internal fun RecordButton(enabled: Boolean, recording: Boolean, onClick: () -> Unit) {
    val inner by animateDpAsState(if (recording) 30.dp else 62.dp, label = "rec")
    val corner by animateDpAsState(if (recording) 8.dp else 31.dp, label = "recCorner")
    Box(
        Modifier
            .size(80.dp)
            .border(4.dp, Color.White.copy(alpha = if (enabled) 0.95f else 0.4f), CircleShape)
            .clip(CircleShape)
            .pressable(onClick, enabled = enabled),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(inner).clip(RoundedCornerShape(corner))
                .background(RecordRed.copy(alpha = if (enabled) 1f else 0.4f))
        )
    }
}

/** "● 01:23  ⏸" shown over the viewfinder while recording. */
@Composable
internal fun RecordingChip(nanos: Long, paused: Boolean, onPause: () -> Unit, modifier: Modifier = Modifier) {
    val blink = rememberInfiniteTransition(label = "blink")
    val a by blink.animateFloat(1f, 0.2f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot")
    val total = nanos / 1_000_000_000L
    val text = String.format(java.util.Locale.US, "%02d:%02d", total / 60, total % 60).let { if (total >= 3600) "${total / 3600}:$it" else it }
    Row(
        modifier.glass(RoundedCornerShape(50), tint = RecordRed.copy(alpha = 0.18f)).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(9.dp).graphicsLayer { alpha = if (paused) 1f else a }.clip(CircleShape).background(if (paused) Palette.TextDim else RecordRed))
        Spacer(Modifier.width(8.dp))
        Text(
            text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp),
            color = Palette.Text,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(30.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f)).pressable(onPause),
            contentAlignment = Alignment.Center,
        ) { LucideIcon(if (paused) Ic.Play else Ic.Pause, if (paused) "Resume" else "Pause", size = 15.dp) }
    }
}

/** What is being recorded, e.g. "OPEN GATE · 3840×2880 · 30". */
@Composable
internal fun VideoFormatChip(openGate: Boolean, resolution: Size?, fps: Int, modifier: Modifier = Modifier) {
    val res = resolution?.let { "${maxOf(it.width, it.height)}×${minOf(it.width, it.height)}" } ?: "…"
    Text(
        (if (openGate) "OPEN GATE 4:3 · " else "16:9 · ") + "$res · $fps",
        modifier.glass(RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
        color = if (openGate) Palette.Accent else Palette.Text,
    )
}

/**
 * Video settings under the viewfinder: Open Gate on/off, frame rate, stabilisation, sound and torch.
 * Hidden while recording, since changing any of them restarts the camera.
 */
@Composable
internal fun VideoBar(
    openGate: Boolean, onOpenGate: () -> Unit,
    fps: Int, onFps: () -> Unit,
    stabilize: Boolean, onStabilize: () -> Unit,
    mic: Boolean, onMic: () -> Unit,
    torch: Boolean, hasTorch: Boolean, onTorch: () -> Unit,
) {
    Row(
        Modifier.glass(RoundedCornerShape(50)).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pill(if (openGate) "OPEN GATE" else "16:9", openGate, Ic.Proportions, onOpenGate)
        Pill("$fps fps", false, null, onFps)
        Pill("Stabilise", stabilize, null, onStabilize)
        IconPill(if (mic) Ic.Mic else Ic.MicOff, if (mic) "Sound on" else "Sound off", mic, onMic)
        if (hasTorch) IconPill(if (torch) Ic.Flashlight else Ic.FlashlightOff, "Torch", torch, onTorch)
    }
}

@Composable
private fun Pill(text: String, on: Boolean, icon: Int?, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (on) Palette.Accent.copy(alpha = 0.22f) else Color.Transparent)
            .pressable(onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            LucideIcon(icon, null, size = 14.dp, tint = if (on) Palette.Accent else Palette.Text)
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (on) Palette.Accent else Palette.Text,
        )
    }
}

@Composable
private fun IconPill(icon: Int, desc: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(CircleShape)
            .background(if (on) Palette.Accent.copy(alpha = 0.22f) else Color.Transparent)
            .pressable(onClick),
        contentAlignment = Alignment.Center,
    ) { LucideIcon(icon, desc, size = 16.dp, tint = if (on) Palette.Accent else Palette.Text) }
}

/**
 * Open Gate framing guides: the 16:9 and 9:16 frames you can cut from the 4:3 recording later,
 * so you can keep the subject inside both while shooting.
 */
@Composable
internal fun OpenGateGuides(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
        val stroke = Stroke(width = 1.5.dp.toPx(), pathEffect = dash)
        fun frame(ratio: Float): Rect {
            val cur = w / h
            return if (cur > ratio) { val nw = h * ratio; Rect((w - nw) / 2, 0f, (w + nw) / 2, h) }
            else { val nh = w / ratio; Rect(0f, (h - nh) / 2, w, (h + nh) / 2) }
        }
        val wide = frame(16f / 9f)
        val tall = frame(9f / 16f)
        drawRect(Color.White.copy(alpha = 0.55f), Offset(wide.left, wide.top), wide.size, style = stroke)
        drawRect(Palette.Accent.copy(alpha = 0.75f), Offset(tall.left, tall.top), tall.size, style = stroke)
    }
}

/** Small legend for the guides, so the two dashed frames are self-explanatory. */
@Composable
internal fun OpenGateLegend(modifier: Modifier = Modifier) {
    Row(
        modifier.glass(RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 12.dp, height = 7.dp).border(1.dp, Color.White.copy(alpha = 0.8f)))
        Text(" 16:9   ", style = MaterialTheme.typography.labelSmall, color = Palette.Text)
        Box(Modifier.size(width = 7.dp, height = 12.dp).border(1.dp, Palette.Accent))
        Text(" 9:16", style = MaterialTheme.typography.labelSmall, color = Palette.Text)
    }
}
