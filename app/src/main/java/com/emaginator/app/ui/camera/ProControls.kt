package com.emaginator.app.ui.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emaginator.app.ui.glass.ValueSlider
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import kotlin.math.abs

/** Brightness histogram with clipping warnings at either end. */
@Composable
internal fun Histogram(bins: FloatArray?, modifier: Modifier = Modifier) {
    Box(modifier.glass(RoundedCornerShape(10.dp)).padding(6.dp)) {
        Canvas(Modifier.size(width = 112.dp, height = 46.dp)) {
            val b = bins ?: return@Canvas
            val w = size.width; val h = size.height
            // Square-root scale keeps small but important tails (shadows, highlights) visible.
            val peak = kotlin.math.sqrt(b.maxOrNull()?.takeIf { it > 0f } ?: 1f)
            val step = w / b.size
            val path = Path().apply {
                moveTo(0f, h)
                b.forEachIndexed { i, v -> lineTo(i * step + step / 2, h - h * (kotlin.math.sqrt(v) / peak)) }
                lineTo(w, h); close()
            }
            drawPath(path, Color.White.copy(alpha = 0.55f))
            // More than 2 % of the frame crushed to black or blown to white: mark that end.
            if (b[0] > 0.02f) drawRect(Color(0xFF5AC8FA), Offset(0f, 0f), Size(3.dp.toPx(), h))
            if (b[b.size - 1] > 0.02f) drawRect(Color(0xFFFF3B30), Offset(w - 3.dp.toPx(), 0f), Size(3.dp.toPx(), h))
        }
    }
}

/** "ISO 320 · 1/120" — what the camera is using now; orange when set by hand. */
@Composable
internal fun ExposureReadout(ctrl: CameraController, modifier: Modifier = Modifier) {
    val iso = ctrl.proIso ?: ctrl.liveIso
    val t = ctrl.proShutterNs ?: ctrl.liveExposureNs
    if (iso == null && t == null) return
    Row(modifier.glass(RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp)) {
        if (iso != null) Text("ISO $iso", style = labelStyle(), color = if (ctrl.proIso != null) Palette.Accent else Palette.Text)
        if (iso != null && t != null) Text("  ·  ", style = labelStyle(), color = Palette.TextDim)
        if (t != null) Text(ctrl.shutterText(t), style = labelStyle(), color = if (ctrl.proShutterNs != null) Palette.Accent else Palette.Text)
        if (ctrl.proWb != CameraController.WhiteBalance.Auto || ctrl.proKelvin != null) {
            Text("  ·  ", style = labelStyle(), color = Palette.TextDim)
            Text(ctrl.proKelvin?.let { "${it}K" } ?: ctrl.proWb.label, style = labelStyle(), color = Palette.Accent)
        }
    }
}

@Composable
private fun labelStyle() = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp)

private enum class ProTab(val label: String) { Iso("ISO"), Shutter("SHUTTER"), Wb("WB"), Focus("FOCUS") }

/**
 * Pro controls: pick a setting, then pick its value from the stops this camera really supports.
 * "AUTO" hands it back to the camera. Settings the camera doesn't allow apps to set are left out.
 */
@Composable
internal fun ProPanel(ctrl: CameraController) {
    val caps = ctrl.proCaps
    val tabs = buildList {
        if (caps.manualExposure) { add(ProTab.Iso); add(ProTab.Shutter) }
        if (ctrl.wbOptions.size > 1 || caps.kelvin != null) add(ProTab.Wb)
        if (ctrl.supportsManualFocus) add(ProTab.Focus)
    }
    if (tabs.isEmpty()) {
        Text(
            "This camera doesn't let apps set exposure or focus by hand",
            Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelSmall, color = Palette.TextDim,
        )
        return
    }
    var tabName by rememberSaveable { mutableStateOf(tabs.first().name) }
    val tab = tabs.firstOrNull { it.name == tabName } ?: tabs.first()

    Column(
        Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 12.dp)
            .glass(RoundedCornerShape(22.dp)).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { t ->
                val manual = when (t) {
                    ProTab.Iso -> ctrl.proIso != null
                    ProTab.Shutter -> ctrl.proShutterNs != null
                    ProTab.Wb -> ctrl.proWb != CameraController.WhiteBalance.Auto || ctrl.proKelvin != null
                    ProTab.Focus -> ctrl.manualFocus != null
                }
                Text(
                    t.label + if (manual) " •" else "",
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (t == tab) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                        .pressable({ tabName = t.name })
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    style = labelStyle(),
                    color = if (manual) Palette.Accent else if (t == tab) Palette.Text else Palette.TextDim,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        when (tab) {
            ProTab.Iso -> StopRow(
                labels = ctrl.isoStops.map { "$it" }, selected = ctrl.isoStops.indexOf(ctrl.proIso),
                near = nearestIndex(ctrl.isoStops.map { it.toDouble() }, ctrl.liveIso?.toDouble()),
                onAuto = { ctrl.pickIso(null) }, onPick = { ctrl.pickIso(ctrl.isoStops[it]) },
            )
            ProTab.Shutter -> StopRow(
                labels = ctrl.shutterStops.map { ctrl.shutterText(it) }, selected = ctrl.shutterStops.indexOf(ctrl.proShutterNs),
                near = nearestIndex(ctrl.shutterStops.map { kotlin.math.ln(it.toDouble()) }, ctrl.liveExposureNs?.let { kotlin.math.ln(it.toDouble()) }),
                onAuto = { ctrl.pickShutter(null) }, onPick = { ctrl.pickShutter(ctrl.shutterStops[it]) },
            )
            ProTab.Wb -> {
                val presets = ctrl.wbOptions
                val kelvins = caps.kelvin?.let { r -> (2500..10000 step 500).filter { it in r.lower..r.upper } }.orEmpty()
                val labels = presets.drop(1).map { it.label } + kelvins.map { "${it}K" }
                val sel = ctrl.proKelvin?.let { k -> presets.size - 1 + kelvins.indexOf(k) }
                    ?: presets.indexOf(ctrl.proWb).let { if (it <= 0) -1 else it - 1 }
                StopRow(
                    labels = labels, selected = sel, near = -1,
                    onAuto = { ctrl.pickWhiteBalance(CameraController.WhiteBalance.Auto) },
                    onPick = { i ->
                        if (i < presets.size - 1) ctrl.pickWhiteBalance(presets[i + 1])
                        else ctrl.pickKelvin(kelvins[i - (presets.size - 1)])
                    },
                )
            }
            ProTab.Focus -> Row(verticalAlignment = Alignment.CenterVertically) {
                AutoButton(ctrl.manualFocus == null) { ctrl.clearManualFocus() }
                Spacer(Modifier.width(8.dp))
                Text("∞", style = labelStyle(), color = Palette.TextDim)
                ValueSlider(
                    value = ctrl.manualFocus ?: 0f,
                    onValueChange = { ctrl.setManualFocus(it) },
                    onValueChangeFinished = {},
                    bipolar = false,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(ctrl.focusDistanceCm?.let { if (it >= 100f) "%.1f m".format(it / 100f) else "${it.toInt()} cm" } ?: "near",
                    style = labelStyle(), color = Palette.TextDim)
            }
        }
    }
}

private fun nearestIndex(values: List<Double>, v: Double?): Int {
    if (v == null || values.isEmpty()) return -1
    return values.indices.minByOrNull { abs(values[it] - v) } ?: -1
}

@Composable
private fun AutoButton(on: Boolean, onClick: () -> Unit) {
    Text(
        "AUTO",
        Modifier.clip(RoundedCornerShape(50))
            .background(if (on) Palette.Accent else Color.White.copy(alpha = 0.1f))
            .pressable(onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        style = labelStyle(),
        color = if (on) Palette.Ink else Palette.Text,
    )
}

/**
 * AUTO plus a scrolling row of values. While on auto, the value the camera is using is outlined and
 * scrolled into view, so switching to manual starts from where you are.
 */
@Composable
private fun StopRow(labels: List<String>, selected: Int, near: Int, onAuto: () -> Unit, onPick: (Int) -> Unit) {
    val list = rememberLazyListState()
    val focus = if (selected >= 0) selected else near
    LaunchedEffect(focus >= 0) { if (focus >= 0) list.scrollToItem((focus - 2).coerceAtLeast(0)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AutoButton(selected < 0, onAuto)
        Spacer(Modifier.width(6.dp))
        LazyRow(state = list, contentPadding = PaddingValues(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(labels) { i, l ->
                val sel = i == selected
                val hint = selected < 0 && i == near
                Text(
                    l,
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (sel) Color.White.copy(alpha = 0.9f) else if (hint) Color.White.copy(alpha = 0.12f) else Color.Transparent)
                        .pressable({ onPick(i) })
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    style = labelStyle(),
                    color = if (sel) Palette.Ink else Palette.Text,
                )
            }
        }
    }
}

/**
 * Which engine does Night / Portrait: the phone's own (its multi-frame night mode or depth-based blur,
 * when it offers them to apps) or Emaginator's. Tap to switch; the choice is remembered.
 */
@Composable
internal fun EngineSwitch(mode: CameraMode, phone: Boolean, onToggle: () -> Unit) {
    val what = if (mode == CameraMode.Night) "night mode" else "portrait blur"
    Row(
        Modifier.glass(RoundedCornerShape(50)).pressable(onToggle).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(if (phone) Palette.Accent else Palette.TextDim))
        Spacer(Modifier.width(7.dp))
        Text(
            if (phone) "Phone's $what" else "Emaginator $what",
            style = labelStyle(), color = Palette.Text,
        )
        Spacer(Modifier.width(7.dp))
        Text("Switch", style = labelStyle(), color = Palette.Accent)
    }
}
