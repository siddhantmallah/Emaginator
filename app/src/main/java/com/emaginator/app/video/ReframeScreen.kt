package com.emaginator.app.video

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.emaginator.app.ui.glass.GlassChip
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.AppliedLut
import com.emaginator.app.imaging.Grade
import com.emaginator.app.imaging.ImageEngine
import com.emaginator.app.imaging.LutEntry
import com.emaginator.app.imaging.LutLibrary
import com.emaginator.app.ui.glass.GlassIconButton
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Reframe a clip: pick 16:9, 9:16, 1:1 or 4:5, drag the frame where you want it (scrub through the clip
 * to check it holds), and export a new video. Made for 4:3 Open Gate recordings, works on any video.
 */
@Composable
fun ReframeScreen(uri: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<VideoFrames.Info?>(null) }
    var failed by remember { mutableStateOf(false) }
    var still by remember { mutableStateOf<Bitmap?>(null) }
    var shape by remember { mutableStateOf(Reframe.Shape.Tall) }
    var cx by remember { mutableFloatStateOf(0.5f) }
    var cy by remember { mutableFloatStateOf(0.5f) }
    // The clip itself, looping, with the chosen LUT applied live.
    val clip = rememberClipPlayer(uri)
    var progress by remember { mutableStateOf<Int?>(null) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    var savedUri by remember { mutableStateOf<Uri?>(null) }
    // Optional grade from the LUT library, previewed on the frame and baked into the export.
    var lutEntries by remember { mutableStateOf<List<LutEntry>>(emptyList()) }
    var lutId by remember { mutableStateOf<String?>(null) }
    var lut by remember { mutableStateOf<AppliedLut?>(null) }
    var graded by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(Unit) { lutEntries = LutLibrary.list(context) }
    LaunchedEffect(lutId) { lut = lutId?.let { LutLibrary.applied(context, it) } }
    LaunchedEffect(lut) { clip.setLut(lut) }
    LaunchedEffect(still, lut) {
        val s = still; val l = lut
        graded = if (s != null && l != null) ImageEngine.process(s, Adjustments.None, Grade(lut = l)) else null
    }

    LaunchedEffect(uri) {
        val i = VideoFrames.info(context, uri)
        if (i == null) { failed = true; return@LaunchedEffect }
        info = i
        still = VideoFrames.frame(context, uri, 0L, 1280)
    }
    // Scrubbing shows another moment of the clip, so you can check the subject stays in frame.

    fun cancelExport() { exportJob?.cancel(); exportJob = null; progress = null }
    BackHandler { if (exportJob != null) cancelExport() else onClose() }

    val frame = info?.let { Reframe.frameFor(it.width, it.height, shape, cx, cy) }

    Column(Modifier.fillMaxSize().background(Palette.Ink).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(Ic.Back, "Back", { if (exportJob != null) cancelExport() else onClose() })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Reframe", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                val i = info
                if (i != null && frame != null) {
                    val (ow, oh) = Reframe.outputSize(i.width, i.height, frame)
                    Text("${i.width}×${i.height} → ${ow}×${oh}", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                }
            }
            val busy = progress != null
            Row(
                Modifier.height(44.dp).clip(RoundedCornerShape(50))
                    .background(Brush.linearGradient(listOf(Palette.AccentSoft, Palette.Accent)))
                    .pressable({
                        val i = info ?: return@pressable
                        val f = frame ?: return@pressable
                        savedUri = null
                        progress = 0
                        exportJob = scope.launch {
                            val out = Reframe.export(context, uri, i, f, lut) { p -> progress = p }
                            progress = null
                            exportJob = null
                            when (out) {
                                is Reframe.Outcome.Saved -> {
                                    savedUri = out.uri
                                    Toast.makeText(context, "Saved to Movies/Emaginator", Toast.LENGTH_SHORT).show()
                                }
                                is Reframe.Outcome.Failed -> Toast.makeText(context, out.reason, Toast.LENGTH_LONG).show()
                            }
                        }
                    }, enabled = !busy && info != null)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Palette.Ink, strokeWidth = 2.dp)
                else LucideIcon(Ic.Download, null, size = 17.dp, tint = Palette.Ink)
                Text(if (busy) "${progress}%" else "Export", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = Palette.Ink)
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(12.dp), contentAlignment = Alignment.Center) {
            val i = info
            val img = graded ?: still
            when {
                failed -> Text("Couldn't open this video", color = Palette.TextDim)
                i == null || img == null || frame == null -> CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp)
                else -> {
                    val density = LocalDensity.current
                    val boxW = with(density) { maxWidth.toPx() }
                    val boxH = with(density) { maxHeight.toPx() }
                    val pic = i.width.toFloat() / i.height
                    val (pw, ph) = if (boxW / boxH > pic) (boxH * pic) to boxH else boxW to (boxW / pic)
                    val ox = (boxW - pw) / 2f; val oy = (boxH - ph) / 2f
                    Box(Modifier.fillMaxSize()) {
                        val picture = Modifier.offset { IntOffset(ox.roundToInt(), oy.roundToInt()) }
                            .size(with(density) { pw.toDp() }, with(density) { ph.toDp() })
                        // The still frame shows until the video has drawn its first frame.
                        Image(img.asImageBitmap(), null, picture, contentScale = ContentScale.FillBounds)
                        if (clip.error == null) {
                            ClipSurface(clip, picture.graphicsLayer { alpha = if (clip.hasFrame) 1f else 0f })
                        }
                        Canvas(
                            Modifier.fillMaxSize().pointerInput(shape, i) {
                                detectDragGestures { ch, drag ->
                                    ch.consume()
                                    val f = Reframe.frameFor(i.width, i.height, shape, cx, cy)
                                    // Move the frame's centre by the drag, keeping it inside the picture.
                                    cx = ((f.left + f.right) / 2f + drag.x / pw).coerceIn(f.width / 2f, 1f - f.width / 2f)
                                    cy = ((f.top + f.bottom) / 2f + drag.y / ph).coerceIn(f.height / 2f, 1f - f.height / 2f)
                                }
                            }
                        ) {
                            val l = ox + frame.left * pw; val t = oy + frame.top * ph
                            val r = ox + frame.right * pw; val b = oy + frame.bottom * ph
                            val shade = Color.Black.copy(alpha = 0.6f)
                            drawRect(shade, Offset(ox, oy), Size(pw, t - oy))
                            drawRect(shade, Offset(ox, b), Size(pw, oy + ph - b))
                            drawRect(shade, Offset(ox, t), Size(l - ox, b - t))
                            drawRect(shade, Offset(r, t), Size(ox + pw - r, b - t))
                            drawRect(Palette.Accent, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
                            // Thirds inside the frame.
                            for (k in 1..2) {
                                val x = l + (r - l) * k / 3f; val y = t + (b - t) * k / 3f
                                drawLine(Color.White.copy(alpha = 0.3f), Offset(x, t), Offset(x, b), 1f)
                                drawLine(Color.White.copy(alpha = 0.3f), Offset(l, y), Offset(r, y), 1f)
                            }
                        }
                        Row(
                            Modifier.align(Alignment.TopCenter).glass(RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LucideIcon(Ic.Move, null, size = 13.dp, tint = Palette.TextDim)
                            Spacer(Modifier.width(6.dp))
                            Text("Drag to place the frame", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                        }
                    }
                }
            }
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(if (clip.playing) Ic.Pause else Ic.Play, if (clip.playing) "Pause" else "Play", { clip.toggle() })
                Spacer(Modifier.width(10.dp))
                Slider(
                    value = if (clip.durationMs > 0) clip.positionMs.toFloat() / clip.durationMs else 0f,
                    onValueChange = { clip.seekFraction(it) },
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Palette.Accent, activeTrackColor = Palette.Accent, inactiveTrackColor = Color.White.copy(alpha = 0.2f)),
                )
                Spacer(Modifier.width(10.dp))
                Text(clock(clip.positionMs) + " / " + clock(clip.durationMs), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
            }
            clip.error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim) }
            if (lutEntries.isNotEmpty()) {
                androidx.compose.foundation.lazy.LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item { GlassChip("No grade", lutId == null, onClick = { lutId = null }) }
                    items(lutEntries.size) { k ->
                        val e = lutEntries[k]
                        GlassChip(e.name, lutId == e.id, onClick = { lutId = e.id })
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Reframe.Shape.entries.forEach { s ->
                    GlassChip(
                        s.label, s == shape, onClick = { shape = s },
                        icon = when (s) {
                            Reframe.Shape.Wide -> Ic.RectH
                            Reframe.Shape.Tall -> Ic.RectV
                            Reframe.Shape.Square -> Ic.Square
                            Reframe.Shape.Portrait -> Ic.Smartphone
                        },
                    )
                }
            }
            savedUri?.let { out ->
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.align(Alignment.CenterHorizontally).glass(RoundedCornerShape(50)).pressable({
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, out)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share video"))
                    }).padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LucideIcon(Ic.Share, null, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Share", style = MaterialTheme.typography.labelLarge, color = Palette.Text)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.align(Alignment.CenterHorizontally).glass(RoundedCornerShape(50)).pressable({
                        // Opens the finished file in the phone's video player, to check the exported result.
                        val view = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(out, "video/mp4")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(view) }
                            .onFailure { Toast.makeText(context, "No video player found", Toast.LENGTH_SHORT).show() }
                    }).padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LucideIcon(Ic.Play, null, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Play the exported clip", style = MaterialTheme.typography.labelLarge, color = Palette.Text)
                }
            }
        }
    }
}

/** "1:05" from milliseconds. */
private fun clock(ms: Long): String {
    val t = (ms / 1000).coerceAtLeast(0)
    return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
}
