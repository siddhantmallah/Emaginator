package com.emaginator.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.Curves
import com.emaginator.app.imaging.HueBand
import com.emaginator.app.imaging.MaskShape
import com.emaginator.app.imaging.ToneCurve
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

// =============================================================================== curves

private enum class Channel(val label: String, val color: Color) {
    Rgb("RGB", Color.White), Red("R", Color(0xFFFF5A5A)), Green("G", Color(0xFF5AD27A)), Blue("B", Color(0xFF5A9BFF));

    fun of(c: Curves) = when (this) { Rgb -> c.master; Red -> c.red; Green -> c.green; Blue -> c.blue }
    fun set(c: Curves, t: ToneCurve) = when (this) {
        Rgb -> c.copy(master = t); Red -> c.copy(red = t); Green -> c.copy(green = t); Blue -> c.copy(blue = t)
    }
}

/**
 * Tone curve over the photo's histogram. Tap the curve to add a point, drag points to shape it,
 * double-tap a point to remove it. RGB works on brightness; R, G, B on one channel each.
 */
@Composable
internal fun CurvePanel(vm: EditorViewModel) {
    var channelName by rememberSaveable { mutableStateOf(Channel.Rgb.name) }
    val channel = Channel.valueOf(channelName)
    val curves = vm.state.grade.curves
    val curve = channel.of(curves)
    val curveNow by rememberUpdatedState(curve)
    val channelNow by rememberUpdatedState(channel)

    Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            Modifier.fillMaxHeight().aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.25f))
                .pointerInput(Unit) {
                    var lastTapAt = 0L
                    var lastTapIndex = -1
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        fun toCurve(o: Offset) = Offset((o.x / w).coerceIn(0f, 1f), (1f - o.y / h).coerceIn(0f, 1f))
                        val start = toCurve(down.position)
                        var c = curveNow
                        // Grab the nearest point within reach, or add one on the curve where you touched.
                        val reach = 26.dp.toPx()
                        var idx = c.points.indices.minByOrNull { i ->
                            hypot(c.points[i].x * w - down.position.x, (1f - c.points[i].y) * h - down.position.y)
                        } ?: -1
                        val near = idx >= 0 && hypot(c.points[idx].x * w - down.position.x, (1f - c.points[idx].y) * h - down.position.y) < reach
                        if (!near) {
                            c = c.withPointAt(start.x)
                            idx = c.points.indexOfFirst { abs(it.x - start.x.coerceIn(0.01f, 0.99f)) < 1e-4f }
                            // Too close to an existing point to add another: take hold of that one instead.
                            if (idx < 0) idx = c.points.indices.minByOrNull { abs(c.points[it].x - start.x) } ?: return@awaitEachGesture
                            vm.previewGrade { g -> g.copy(curves = channelNow.set(g.curves, c)) }
                        }
                        var moved = false
                        var pos = down.position
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: break
                            if (!ch.pressed) break
                            val d = ch.positionChange()
                            if (d != Offset.Zero) {
                                pos += d
                                if (hypot(pos.x - down.position.x, pos.y - down.position.y) > 4f) moved = true
                                val p = toCurve(pos)
                                c = c.moved(idx, p.x, p.y)
                                val cc = c
                                vm.previewGrade { g -> g.copy(curves = channelNow.set(g.curves, cc)) }
                                ch.consume()
                            }
                        }
                        if (!moved && near) {
                            val now = System.currentTimeMillis()
                            if (lastTapIndex == idx && now - lastTapAt < 350) {
                                val cc = c.without(idx)
                                vm.previewGrade { g -> g.copy(curves = channelNow.set(g.curves, cc)) }
                                lastTapIndex = -1
                            } else { lastTapIndex = idx; lastTapAt = now }
                        }
                        vm.commit()
                    }
                }
        ) {
            val w = size.width; val h = size.height
            // Histogram behind the curve.
            vm.histogram?.let { bins ->
                val peak = sqrt(bins.maxOrNull()?.takeIf { it > 0f } ?: 1f)
                val step = w / bins.size
                val p = Path().apply {
                    moveTo(0f, h)
                    bins.forEachIndexed { i, v -> lineTo(i * step + step / 2, h - h * 0.9f * (sqrt(v) / peak)) }
                    lineTo(w, h); close()
                }
                drawPath(p, Color.White.copy(alpha = 0.13f))
            }
            for (k in 1..3) {
                drawLine(Color.White.copy(alpha = 0.1f), Offset(w * k / 4, 0f), Offset(w * k / 4, h), 1f)
                drawLine(Color.White.copy(alpha = 0.1f), Offset(0f, h * k / 4), Offset(w, h * k / 4), 1f)
            }
            drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, h), Offset(w, 0f), 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            val path = Path()
            val n = 96
            for (i in 0..n) {
                val x = i / n.toFloat()
                val px = x * w; val py = (1f - curve.eval(x)) * h
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, channel.color, style = Stroke(2.dp.toPx()))
            curve.points.forEach { p ->
                val c = Offset(p.x * w, (1f - p.y) * h)
                drawCircle(Palette.Ink, 6.dp.toPx(), c)
                drawCircle(channel.color, 6.dp.toPx(), c, style = Stroke(2.dp.toPx()))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Channel.entries.forEach { c ->
                    val changed = !c.of(curves).isIdentity
                    Box(
                        Modifier.size(38.dp).clip(CircleShape)
                            .background(if (c == channel) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                            .border(1.5.dp, if (changed) Palette.Accent else Color.Transparent, CircleShape)
                            .pressable({ channelName = c.name }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(c.label, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = c.color)
                    }
                }
            }
            Text(
                "Tap the curve to add a point, drag to shape it, double-tap a point to remove it.",
                style = MaterialTheme.typography.labelSmall, color = Palette.TextDim,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallAction("Reset ${channel.label}", enabled = !curve.isIdentity) {
                    vm.edit { s -> s.copy(grade = s.grade.copy(curves = channel.set(s.grade.curves, ToneCurve()))) }
                }
                SmallAction("Reset all", enabled = !curves.isIdentity) {
                    vm.edit { s -> s.copy(grade = s.grade.copy(curves = Curves())) }
                }
            }
        }
    }
}

@Composable
private fun SmallAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = if (enabled) 0.1f else 0.04f))
            .pressable(onClick, enabled = enabled).padding(horizontal = 12.dp, vertical = 7.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (enabled) Palette.Text else Palette.TextFaint,
    )
}

// =============================================================================== HSL

private enum class HslPart(val label: String) { Hue("Hue"), Saturation("Saturation"), Luminance("Luminance") }

/** Per-colour hue, saturation and luminance for eight colour ranges. */
@Composable
internal fun ColorPanel(vm: EditorViewModel) {
    var bandName by rememberSaveable { mutableStateOf(HueBand.Orange.name) }
    var partName by rememberSaveable { mutableStateOf(HslPart.Saturation.name) }
    val band = HueBand.valueOf(bandName)
    val part = HslPart.valueOf(partName)
    val hsl = vm.state.grade.hsl
    val shift = hsl[band]
    val v = when (part) { HslPart.Hue -> shift.hue; HslPart.Saturation -> shift.saturation; HslPart.Luminance -> shift.luminance }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            HueBand.entries.forEach { b ->
                val sel = b == band
                val changed = !hsl[b].isIdentity
                Box(
                    Modifier.size(if (sel) 32.dp else 26.dp).clip(CircleShape)
                        .background(Color(b.swatch))
                        .border(if (sel) 3.dp else 1.5.dp, if (sel) Color.White else if (changed) Palette.Accent else Color.Transparent, CircleShape)
                        .pressable({ bandName = b.name }),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            HslPart.entries.forEach { p ->
                Text(
                    p.label,
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (p == part) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                        .pressable({ partName = p.name }).padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (p == part) Palette.Text else Palette.TextDim,
                )
            }
            Spacer(Modifier.weight(1f))
            SmallAction("Reset", enabled = !hsl.isIdentity) { vm.edit { s -> s.copy(grade = s.grade.copy(hsl = com.emaginator.app.imaging.Hsl())) } }
        }
        Spacer(Modifier.height(4.dp))
        LabeledSlider(
            label = "${band.label} ${part.label.lowercase()}",
            valueText = signed(v),
            value = v, bipolar = true,
            onChange = { nv ->
                vm.previewGrade { g ->
                    val cur = g.hsl[band]
                    val ns = when (part) {
                        HslPart.Hue -> cur.copy(hue = nv)
                        HslPart.Saturation -> cur.copy(saturation = nv)
                        HslPart.Luminance -> cur.copy(luminance = nv)
                    }
                    g.copy(hsl = g.hsl.with(band, ns))
                }
            },
            onEnd = vm::commit,
        )
    }
}

private fun signed(v: Float): String {
    val n = (v * 100).roundToInt()
    return if (n > 0) "+$n" else "$n"
}

// =============================================================================== local edits

private enum class LocalParam(val label: String) {
    Exposure("Exposure"), Contrast("Contrast"), Highlights("Highlights"), Shadows("Shadows"),
    Saturation("Saturation"), Warmth("Warmth"), Tint("Tint"), Clarity("Clarity");

    fun get(a: Adjustments) = when (this) {
        Exposure -> a.exposure; Contrast -> a.contrast; Highlights -> a.highlights; Shadows -> a.shadows
        Saturation -> a.saturation; Warmth -> a.warmth; Tint -> a.tint; Clarity -> a.clarity
    }

    fun set(a: Adjustments, v: Float) = when (this) {
        Exposure -> a.copy(exposure = v); Contrast -> a.copy(contrast = v); Highlights -> a.copy(highlights = v)
        Shadows -> a.copy(shadows = v); Saturation -> a.copy(saturation = v); Warmth -> a.copy(warmth = v)
        Tint -> a.copy(tint = v); Clarity -> a.copy(clarity = v)
    }
}

internal fun shapeName(s: MaskShape) = when (s) {
    is MaskShape.Radial -> if (s.invert) "Outside circle" else "Radial"
    is MaskShape.Linear -> "Gradient"
    is MaskShape.Subject -> if (s.invert) "Background" else "Subject"
}

/**
 * Local edits: add a radial, graduated, subject or background mask, place it on the photo, and set
 * exposure, contrast, colour and clarity just there.
 */
@Composable
internal fun LocalPanel(vm: EditorViewModel) {
    val locals = vm.state.locals
    val sel = locals.firstOrNull { it.id == vm.selectedLocal }
    var adding by remember { mutableStateOf(false) }
    var paramName by rememberSaveable { mutableStateOf(LocalParam.Exposure.name) }
    val param = LocalParam.valueOf(paramName)

    Column(Modifier.fillMaxSize()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(locals, key = { it.id }) { l ->
                Chip(shapeName(l.shape), l.id == vm.selectedLocal) { vm.selectedLocal = l.id; adding = false }
            }
            item {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(if (adding || sel == null) Palette.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                        .pressable({ adding = !adding }).padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LucideIcon(Ic.Plus, null, size = 14.dp, tint = Palette.Accent)
                    Spacer(Modifier.width(4.dp))
                    Text("Add mask", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = Palette.Text)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (adding || sel == null) {
            LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { AddCard(Ic.CircleDashed, "Radial") { vm.addLocal(MaskShape.Radial()); adding = false } }
                item { AddCard(Ic.Blend, "Gradient") { vm.addLocal(MaskShape.Linear()); adding = false } }
                item { AddCard(Ic.User, "Subject") { vm.addLocal(MaskShape.Subject(invert = false)); adding = false } }
                item { AddCard(Ic.Mountain, "Background") { vm.addLocal(MaskShape.Subject(invert = true)); adding = false } }
            }
            return@Column
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items(LocalParam.entries) { p ->
                val changed = abs(p.get(sel.adj)) > 0.004f
                Text(
                    p.label + if (changed) " •" else "",
                    Modifier.clip(RoundedCornerShape(50))
                        .background(if (p == param) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                        .pressable({ paramName = p.name }).padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (changed) Palette.Accent else if (p == param) Palette.Text else Palette.TextDim,
                )
            }
        }
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.Bottom) {
            Box(Modifier.weight(1f)) {
                val v = param.get(sel.adj)
                LabeledSlider(
                    label = if (sel.shape is MaskShape.Subject && vm.subjectMissing) "No subject found in this photo" else param.label,
                    valueText = signed(v), value = v, bipolar = true,
                    onChange = { nv -> vm.previewLocal(sel.id) { it.copy(adj = param.set(it.adj, nv)) } },
                    onEnd = vm::commit,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (sel.shape !is MaskShape.Subject) {
                IconAction(Ic.Flip, "Invert") {
                    vm.previewLocal(sel.id) { l ->
                        l.copy(shape = when (val s = l.shape) {
                            is MaskShape.Radial -> s.copy(invert = !s.invert)
                            is MaskShape.Linear -> s.copy(x0 = s.x1, y0 = s.y1, x1 = s.x0, y1 = s.y0)
                            is MaskShape.Subject -> s.copy(invert = !s.invert)
                        })
                    }
                    vm.commit()
                }
            }
            IconAction(Ic.Trash, "Delete mask") { vm.removeLocal(sel.id) }
        }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(50)).background(if (selected) Palette.Text else Color.White.copy(alpha = 0.08f))
            .pressable(onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (selected) Palette.Ink else Palette.Text,
    )
}

@Composable
private fun AddCard(icon: Int, label: String, onClick: () -> Unit) {
    Column(
        Modifier.width(78.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.07f))
            .pressable(onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LucideIcon(icon, null, size = 22.dp)
        Spacer(Modifier.height(5.dp))
        Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), color = Palette.Text)
    }
}

@Composable
private fun IconAction(icon: Int, desc: String, onClick: () -> Unit) {
    Box(
        Modifier.padding(bottom = 4.dp).size(38.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).pressable(onClick),
        contentAlignment = Alignment.Center,
    ) { LucideIcon(icon, desc, size = 17.dp) }
}

/**
 * Handles for the selected mask, drawn over the picture ([image] is where the picture sits on screen).
 * Radial: drag the centre to move, the right / bottom dots to resize, the inner dot to set the feather.
 * Gradient: drag either end (the solid end is full strength). While dragging, the masked area is tinted.
 */
@Composable
internal fun LocalHandles(vm: EditorViewModel, image: Rect) {
    val edit = vm.state.locals.firstOrNull { it.id == vm.selectedLocal } ?: return
    val shape = edit.shape
    if (shape is MaskShape.Subject || image.width <= 0f) return
    val editNow by rememberUpdatedState(edit)
    // The picture's on-screen rect shifts by a fraction of a pixel when the quick drag render swaps for the
    // full one; reading it through state (instead of keying the gesture on it) keeps a drag from being cut off.
    val imageNow by rememberUpdatedState(image)
    var dragging by remember { mutableStateOf(false) }

    Canvas(
        Modifier.fillMaxSize().pointerInput(edit.id) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val l0 = editNow
                val image = imageNow
                val handles = handlesOf(l0.shape, image)
                val reach = 30.dp.toPx()
                val hit = handles.withIndex().minByOrNull { (_, p) -> (p - down.position).getDistance() }
                    ?.takeIf { (_, p) -> (p - down.position).getDistance() < reach }?.index ?: return@awaitEachGesture
                down.consume()
                dragging = true
                var pos = down.position
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull() ?: break
                    if (!ch.pressed) break
                    pos += ch.positionChange()
                    ch.consume()
                    val nx = ((pos.x - image.left) / image.width).coerceIn(-0.2f, 1.2f)
                    val ny = ((pos.y - image.top) / image.height).coerceIn(-0.2f, 1.2f)
                    vm.previewLocal(l0.id) { l -> l.copy(shape = dragHandle(l.shape, hit, nx, ny)) }
                }
                dragging = false
                vm.commit()
            }
        }
    ) {
        val accent = Palette.Accent
        val white = Color.White.copy(alpha = 0.9f)
        if (dragging) {
            // Tint where the edit applies, on a coarse grid (cheap enough to redraw while dragging).
            val cols = 48
            val rows = (cols * image.height / image.width).roundToInt().coerceAtLeast(1)
            val cw = image.width / cols; val chh = image.height / rows
            for (j in 0 until rows) for (i in 0 until cols) {
                val m = MaskShape.weight(shape, (i + 0.5f) / cols, (j + 0.5f) / rows, image.width / image.height)
                if (m > 0.02f) drawRect(accent.copy(alpha = 0.38f * m), Offset(image.left + i * cw, image.top + j * chh), Size(cw + 0.5f, chh + 0.5f))
            }
        }
        when (shape) {
            is MaskShape.Radial -> {
                val c = Offset(image.left + shape.cx * image.width, image.top + shape.cy * image.height)
                val rx = shape.rx * image.width; val ry = shape.ry * image.height
                drawOval(white, Offset(c.x - rx, c.y - ry), Size(rx * 2, ry * 2), style = Stroke(1.5.dp.toPx()))
                val inner = 1f - shape.feather
                drawOval(white.copy(alpha = 0.5f), Offset(c.x - rx * inner, c.y - ry * inner), Size(rx * 2 * inner, ry * 2 * inner),
                    style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))))
            }
            is MaskShape.Linear -> {
                val a = Offset(image.left + shape.x0 * image.width, image.top + shape.y0 * image.height)
                val b = Offset(image.left + shape.x1 * image.width, image.top + shape.y1 * image.height)
                drawLine(white, a, b, 1.5.dp.toPx())
                // Lines across the gradient at both ends, like a graduated filter.
                val dir = b - a
                val len = dir.getDistance().coerceAtLeast(1f)
                val perp = Offset(-dir.y / len, dir.x / len) * (image.width + image.height)
                drawLine(white, a - perp, a + perp, 1.5.dp.toPx())
                drawLine(white.copy(alpha = 0.5f), b - perp, b + perp, 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
            }
            is MaskShape.Subject -> Unit
        }
        handlesOf(shape, image).forEachIndexed { i, p ->
            val solid = i == 0
            drawCircle(Palette.Ink.copy(alpha = 0.6f), 9.dp.toPx(), p)
            drawCircle(if (solid) accent else white, 7.dp.toPx(), p, style = if (solid) androidx.compose.ui.graphics.drawscope.Fill else Stroke(2.dp.toPx()))
        }
    }
}

/** Screen positions of a shape's handles; index 0 is the main one (centre / full-strength end). */
private fun handlesOf(s: MaskShape, r: Rect): List<Offset> = when (s) {
    is MaskShape.Radial -> {
        val c = Offset(r.left + s.cx * r.width, r.top + s.cy * r.height)
        listOf(
            c,
            Offset(c.x + s.rx * r.width, c.y),
            Offset(c.x, c.y + s.ry * r.height),
            Offset(c.x - s.rx * r.width * (1f - s.feather), c.y),
        )
    }
    is MaskShape.Linear -> listOf(
        Offset(r.left + s.x0 * r.width, r.top + s.y0 * r.height),
        Offset(r.left + s.x1 * r.width, r.top + s.y1 * r.height),
    )
    is MaskShape.Subject -> emptyList()
}

private fun dragHandle(s: MaskShape, handle: Int, nx: Float, ny: Float): MaskShape = when (s) {
    is MaskShape.Radial -> when (handle) {
        0 -> s.copy(cx = nx.coerceIn(0f, 1f), cy = ny.coerceIn(0f, 1f))
        1 -> s.copy(rx = (nx - s.cx).coerceIn(0.02f, 1.5f))
        2 -> s.copy(ry = (ny - s.cy).coerceIn(0.02f, 1.5f))
        else -> s.copy(feather = (1f - ((s.cx - nx) / s.rx)).coerceIn(0.05f, 1f))
    }
    is MaskShape.Linear -> if (handle == 0) s.copy(x0 = nx, y0 = ny) else s.copy(x1 = nx, y1 = ny)
    is MaskShape.Subject -> s
}

// =============================================================================== LUTs

/**
 * LUTs: built-in cinema looks and your imported .cube files, with strength and the log format the LUT
 * expects (ARRI LogC3/LogC4, RED Log3G10, Sony S-Log3 or plain Rec.709). Import adds a .cube to the
 * library; Export saves the current colour grade as a .cube for other apps.
 */
@Composable
internal fun LutPanel(vm: EditorViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importLut(uri) }
    val exporter = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) vm.exportLut(uri) }
    androidx.compose.runtime.LaunchedEffect(vm.lutMessage) {
        vm.lutMessage?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show(); vm.lutMessage = null }
    }
    val current = vm.state.grade.lut
    var showSources by remember { mutableStateOf(false) }
    if (showSources) LutSourcesDialog(onDismiss = { showSources = false }, onImport = { importer.launch(arrayOf("*/*")) })

    Column(Modifier.fillMaxSize()) {
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                LutTile("Import", selected = false, onClick = { importer.launch(arrayOf("*/*")) }) {
                    LucideIcon(Ic.Plus, "Import a .cube LUT or a .zip pack", size = 22.dp, tint = Palette.Accent)
                }
            }
            item {
                LutTile("Find online", selected = false, onClick = { showSources = true }) {
                    LucideIcon(Ic.Target, "Find LUTs online", size = 20.dp)
                }
            }
            item {
                LutTile("None", selected = current == null, onClick = { vm.selectLut(null) }) {
                    LucideIcon(Ic.EyeOff, null, size = 20.dp, tint = Palette.TextDim)
                }
            }
            items(vm.luts, key = { it.id }) { e ->
                LutTile(e.name, selected = current?.id == e.id, onClick = { vm.selectLut(e.id) }) {
                    vm.lutThumbs[e.id]?.let {
                        androidx.compose.foundation.Image(
                            it, e.name, Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(12.dp)),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                    }
                }
            }
            item {
                LutTile("Export", selected = false, onClick = { exporter.launch("Emaginator edit.cube") }) {
                    LucideIcon(Ic.Download, "Export the current grade as a .cube LUT", size = 20.dp)
                }
            }
        }
        if (current != null) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) {
                    LabeledSlider(
                        label = current.name, valueText = "${(current.amount * 100).roundToInt()}%",
                        value = current.amount, bipolar = false,
                        onChange = vm::previewLutAmount, onEnd = vm::commit,
                    )
                }
                Spacer(Modifier.width(8.dp))
                // Tap to cycle the input format: what the LUT was made for (most creative LUTs: Rec.709;
                // camera-maker LUTs: their log). Wrong input = crushed, over-saturated or flat results.
                Text(
                    current.input.label,
                    Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f))
                        .pressable({
                            val all = com.emaginator.app.imaging.LutInput.entries
                            vm.setLutInput(all[(all.indexOf(current.input) + 1) % all.size])
                        })
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (current.input == com.emaginator.app.imaging.LutInput.Rec709) Palette.Text else Palette.Accent,
                )
                if (vm.luts.firstOrNull { it.id == current.id }?.builtIn == false) {
                    Spacer(Modifier.width(6.dp))
                    IconAction(Ic.Trash, "Remove this LUT from the library") { vm.deleteLut(current.id) }
                }
            }
        }
    }
}

@Composable
private fun LutTile(label: String, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.width(62.dp).pressable(onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.06f))
                .border(if (selected) 2.dp else 1.dp, if (selected) Palette.Accent else Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) { content() }
        Spacer(Modifier.height(4.dp))
        Text(
            label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            color = if (selected) Palette.Accent else Palette.TextDim,
        )
    }
}
