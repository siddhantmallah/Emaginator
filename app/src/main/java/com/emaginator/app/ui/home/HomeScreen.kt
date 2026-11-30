package com.emaginator.app.ui.home

import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.emaginator.app.ui.camera.LensCatalog
import com.emaginator.app.ui.camera.LensSet
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LocalHazeState
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Camera-first home: a live-looking lens you tap to shoot, the phone's real lens line-up,
 * recent shots, and the editor one tap away.
 */
@Composable
fun HomeScreen(onOpenCamera: () -> Unit, onEditPhoto: (Uri) -> Unit, onReframeVideo: (Uri) -> Unit) {
    val context = LocalContext.current
    val haze = rememberHazeState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onEditPhoto(uri)
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onReframeVideo(uri)
    }
    var lenses by remember { mutableStateOf(LensSet.Empty) }
    val recent = remember { mutableStateListOf<Pair<Uri, Bitmap>>() }

    LaunchedEffect(Unit) {
        lenses = runCatching {
            val p = ProcessCameraProvider.awaitInstance(context)
            LensCatalog.discover(p, front = false)
        }.getOrDefault(LensSet.Empty)
    }
    LaunchedEffect(Unit) {
        recent.clear()
        recent.addAll(loadRecent(context))
    }

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        Backdrop(Modifier.fillMaxSize().hazeSource(haze))
        CompositionLocalProvider(LocalHazeState provides haze) {
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
                    Spacer(Modifier.height(18.dp))
                    // Wordmark
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.Accent))
                        Spacer(Modifier.size(10.dp))
                        Text(
                            "EMAGINATOR",
                            style = MaterialTheme.typography.titleMedium.copy(letterSpacing = 6.sp, fontWeight = FontWeight.SemiBold),
                            color = Palette.Text,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            "CAMERA · EDITOR",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 2.sp),
                            color = Palette.TextFaint,
                        )
                    }
                    Spacer(Modifier.height(18.dp))

                    // The lens: tap to shoot.
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1f).pressable(onOpenCamera),
                        contentAlignment = Alignment.Center,
                    ) {
                        LensHero(lenses, Modifier.fillMaxSize())
                    }
                    Text(
                        "Tap the lens to shoot",
                        Modifier.align(Alignment.CenterHorizontally),
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.sp),
                        color = Palette.TextDim,
                    )
                    Spacer(Modifier.height(18.dp))

                    // What this phone's camera can do.
                    if (lenses.lenses.isNotEmpty()) {
                        CapabilityRow(lenses)
                        Spacer(Modifier.height(18.dp))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BigButton(
                            Ic.Camera, "Camera", "Shoot", accent = true,
                            modifier = Modifier.weight(1f), onClick = onOpenCamera,
                        )
                        BigButton(
                            Ic.Sliders, "Edit", "A photo", accent = false,
                            modifier = Modifier.weight(1f),
                            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    BigButton(
                        Ic.Proportions, "Reframe & grade", "A video: 16:9 · 9:16 · 1:1 · LUTs", accent = false,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                    )

                    if (recent.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Text(
                            "RECENT",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 2.sp),
                            color = Palette.TextFaint,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                }
                if (recent.isNotEmpty()) {
                    LazyRow(
                        Modifier.widthIn(max = 600.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recent, key = { it.first.toString() }) { (uri, bmp) ->
                            Image(
                                bmp.asImageBitmap(), "Recent photo",
                                Modifier.size(84.dp).clip(RoundedCornerShape(14.dp)).pressable({ onEditPhoto(uri) }),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(28.dp))
                Text(
                    "Made by Siddhant Mallah",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp),
                    color = Palette.Text,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Free forever · No ads · No tracking",
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.TextFaint,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun CapabilityRow(set: LensSet) {
    val chips = buildList {
        add("${set.lenses.size} lens" + if (set.lenses.size > 1) "es" else "")
        val minZ = set.stops.minOfOrNull { it.ratio }
        val maxZ = set.stops.maxOfOrNull { it.ratio }
        if (minZ != null && maxZ != null) add("${LensCatalog.fmt(minZ)}× – ${LensCatalog.fmt(maxZ)}×")
        set.lenses.joinToString(" · ") { it.eqFocalMm.roundToInt().toString() }.let { add("$it mm") }
        set.macroLens?.minFocusCm?.let { if (it <= 15f) add("Macro ${it.roundToInt()} cm") }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(chips) { c ->
            Text(
                c,
                Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelMedium,
                color = Palette.Text,
            )
        }
    }
}

@Composable
private fun BigButton(
    icon: Int, title: String, subtitle: String, accent: Boolean,
    modifier: Modifier, onClick: () -> Unit,
) {
    Row(
        modifier
            .height(72.dp)
            .then(
                if (accent) Modifier.clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(listOf(Palette.AccentSoft, Palette.Accent)))
                else Modifier.glass(RoundedCornerShape(22.dp))
            )
            .pressable(onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LucideIcon(icon, null, size = 24.dp, tint = if (accent) Palette.Ink else Palette.Text)
        Spacer(Modifier.size(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (accent) Palette.Ink else Palette.Text)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = if (accent) Palette.Ink.copy(alpha = 0.7f) else Palette.TextDim)
        }
    }
}

/** A front-on camera lens: knurled barrel, focal-length ring, coated glass and a breathing iris. */
@Composable
private fun LensHero(set: LensSet, modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "lens")
    val iris by t.animateFloat(0.34f, 0.52f, infiniteRepeatable(tween(3800), RepeatMode.Reverse), label = "iris")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(60000, easing = LinearEasing)), label = "spin")
    val focal = set.lenses.map { it.eqFocalMm.roundToInt() }.ifEmpty { listOf(13, 23, 66, 113) }

    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2f * 0.96f

        // Barrel
        drawCircle(Brush.radialGradient(listOf(Color(0xFF2A2C33), Color(0xFF0B0C10)), c, r), r, c)
        drawCircle(Color.White.copy(alpha = 0.10f), r, c, style = Stroke(1.5f))
        // Knurled grip
        val gripOuter = r * 0.97f; val gripInner = r * 0.88f
        for (i in 0 until 120) {
            val a = Math.toRadians(i * 3.0 + spin * 0.1).toFloat()
            drawLine(
                Color.White.copy(alpha = if (i % 2 == 0) 0.08f else 0.03f),
                Offset(c.x + cos(a) * gripInner, c.y + sin(a) * gripInner),
                Offset(c.x + cos(a) * gripOuter, c.y + sin(a) * gripOuter), 2f,
            )
        }
        // Focal ring with this phone's focal lengths
        val ringR = r * 0.80f
        drawCircle(Color(0xFF15161B), r * 0.86f, c)
        drawCircle(Palette.Accent.copy(alpha = 0.55f), ringR, c, style = Stroke(1.2f))
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = android.graphics.Color.argb(200, 245, 245, 247)
            textSize = r * 0.065f
            textAlign = android.graphics.Paint.Align.CENTER
            letterSpacing = 0.08f
        }
        val labels = focal.map { "$it" } + "mm"
        labels.forEachIndexed { i, s ->
            val a = Math.toRadians(-140.0 + i * (100.0 / (labels.size - 1).coerceAtLeast(1))).toFloat()
            val x = c.x + cos(a) * (r * 0.835f); val y = c.y + sin(a) * (r * 0.835f) + paint.textSize / 3
            drawContext.canvas.nativeCanvas.drawText(s, x, y, paint)
        }
        val brand = android.graphics.Paint(paint).apply { color = android.graphics.Color.argb(150, 255, 138, 61); textSize = r * 0.055f }
        drawContext.canvas.nativeCanvas.drawText("EMAGINATOR · NATURAL COLOUR", c.x, c.y + r * 0.86f, brand)

        // Glass
        val glassR = r * 0.70f
        drawCircle(Brush.radialGradient(listOf(Color(0xFF1B2440), Color(0xFF05060A)), c, glassR), glassR, c)
        drawIris(c.x, c.y, glassR * 0.92f, iris)
        // Coating reflections
        drawCircle(
            Brush.radialGradient(listOf(Color(0x5546A0FF), Color.Transparent), Offset(c.x - glassR * 0.35f, c.y - glassR * 0.4f), glassR * 0.6f),
            glassR * 0.6f, Offset(c.x - glassR * 0.35f, c.y - glassR * 0.4f),
        )
        drawCircle(
            Brush.radialGradient(listOf(Color(0x44FF8A3D), Color.Transparent), Offset(c.x + glassR * 0.4f, c.y + glassR * 0.35f), glassR * 0.5f),
            glassR * 0.5f, Offset(c.x + glassR * 0.4f, c.y + glassR * 0.35f),
        )
        drawCircle(Color.White.copy(alpha = 0.7f), glassR * 0.05f, Offset(c.x - glassR * 0.42f, c.y - glassR * 0.46f))
        drawCircle(Color.White.copy(alpha = 0.12f), glassR, c, style = Stroke(2f))
    }
}

/** Six-blade iris; [open] is the aperture radius as a fraction of [r]. */
private fun DrawScope.drawIris(cx: Float, cy: Float, r: Float, open: Float) {
    val blades = 6
    val hole = r * open
    for (i in 0 until blades) {
        rotate(i * 360f / blades + open * 120f, Offset(cx, cy)) {
            val p = Path().apply {
                moveTo(cx + hole, cy)
                lineTo(cx + r * 1.05f, cy - r * 0.55f)
                lineTo(cx + r * 1.05f, cy + r * 0.62f)
                lineTo(cx + hole * 0.5f, cy + hole * 0.866f)
                close()
            }
            drawPath(p, Brush.linearGradient(listOf(Color(0xFF22252D), Color(0xFF0E0F13)), Offset(cx, cy - r), Offset(cx + r, cy + r)))
            drawPath(p, Color.White.copy(alpha = 0.06f), style = Stroke(1f))
        }
    }
    drawCircle(Color.Black.copy(alpha = 0.6f), hole * 0.98f, Offset(cx, cy))
    drawCircle(Brush.radialGradient(listOf(Palette.Accent.copy(alpha = 0.35f), Color.Transparent), Offset(cx, cy), hole), hole, Offset(cx, cy))
}

@Composable
private fun Backdrop(modifier: Modifier) {
    Canvas(modifier.background(Palette.Ink)) {
        val w = size.width; val h = size.height
        drawCircle(
            Brush.radialGradient(listOf(Palette.Accent.copy(alpha = 0.22f), Color.Transparent), Offset(w * 0.5f, h * 0.28f), w * 0.9f),
            w * 0.9f, Offset(w * 0.5f, h * 0.28f),
        )
        drawCircle(
            Brush.radialGradient(listOf(Color(0x33465AFF), Color.Transparent), Offset(w * 0.1f, h * 0.9f), w * 0.8f),
            w * 0.8f, Offset(w * 0.1f, h * 0.9f),
        )
    }
}

/** The app's own photos (readable without storage permission on Android 10+). */
private suspend fun loadRecent(context: android.content.Context): List<Pair<Uri, Bitmap>> = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext emptyList()
    runCatching {
        val out = mutableListOf<Pair<Uri, Bitmap>>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("%Emaginator%"),
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { cur ->
            while (cur.moveToNext() && out.size < 12) {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cur.getLong(0))
                runCatching { context.contentResolver.loadThumbnail(uri, Size(240, 240), null) }.getOrNull()?.let { out += uri to it }
            }
        }
        out
    }.getOrDefault(emptyList())
}

/** Kept for other screens that use the soft colour backdrop. */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "aurora")
    val phase by t.animateFloat(
        0f, (2 * Math.PI).toFloat(),
        infiniteRepeatable(tween(26000, easing = LinearEasing), RepeatMode.Restart),
        label = "phase",
    )
    Canvas(modifier.background(Palette.Ink)) {
        val w = size.width; val h = size.height
        val r = maxOf(w, h)
        fun blob(cx: Float, cy: Float, radius: Float, color: Color) {
            drawCircle(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center = Offset(cx, cy), radius = radius), radius, Offset(cx, cy))
        }
        blob(w * (0.15f + 0.10f * cos(phase)), h * (0.18f + 0.06f * sin(phase)), r * 0.55f, Color(0x99FF7A2E))
        blob(w * (0.92f + 0.08f * sin(phase * 1.3f)), h * (0.38f + 0.08f * cos(phase)), r * 0.50f, Color(0x805B5BF0))
        blob(w * (0.30f + 0.12f * sin(phase * 0.7f)), h * (0.78f + 0.05f * cos(phase * 1.1f)), r * 0.55f, Color(0x7028B7A8))
    }
}

