package com.emaginator.app.ui.editor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.emaginator.app.imaging.AdjustKey
import com.emaginator.app.imaging.Looks
import com.emaginator.app.imaging.NRect
import com.emaginator.app.ui.glass.GlassIconButton
import com.emaginator.app.ui.glass.GlassPill
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LocalHazeState
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.ValueSlider
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun EditorScreen(uri: Uri, onClose: () -> Unit) {
    val vm: EditorViewModel = viewModel(key = "editor:$uri")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haze = rememberHazeState()

    LaunchedEffect(uri) { vm.load(uri) }
    DisposableEffect(uri) { onDispose { vm.release() } }

    var confirmExit by remember { mutableStateOf(false) }
    var showOriginal by remember { mutableStateOf(false) }
    var pendingShare by remember { mutableStateOf(false) }

    fun close() { if (vm.isDirty) confirmExit = true else onClose() }
    BackHandler { close() }

    fun doExport(share: Boolean) {
        scope.launch {
            val out = vm.export()
            if (out == null) {
                Toast.makeText(context, "Couldn't save the photo", Toast.LENGTH_SHORT).show()
            } else if (share) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, out)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "Share photo"))
            } else {
                Toast.makeText(context, vm.exportNote ?: "Saved to Pictures/Emaginator", Toast.LENGTH_LONG).show()
            }
        }
    }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) doExport(pendingShare)
        else Toast.makeText(context, "Storage permission is needed to save", Toast.LENGTH_SHORT).show()
    }

    fun export(share: Boolean) {
        if (vm.saving || vm.loading) return
        val legacy = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
        if (legacy && ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingShare = share
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else doExport(share)
    }

    Box(Modifier.fillMaxSize().background(Palette.Ink)) {
        // Ambient backdrop: a heavily blurred copy of the photo for the glass to refract.
        Box(Modifier.fillMaxSize().hazeSource(haze)) {
            vm.ambient?.let {
                Image(
                    it, null,
                    Modifier.fillMaxSize().blur(60.dp).graphicsLayer { alpha = 0.75f },
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                    contentScale = ContentScale.Crop,
                )
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Palette.Ink.copy(alpha = 0.45f), Palette.Ink.copy(alpha = 0.8f)))
                )
            )
        }

        CompositionLocalProvider(LocalHazeState provides haze) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TopBar(
                    canUndo = vm.canUndo, canRedo = vm.canRedo,
                    onClose = ::close, onUndo = vm::undo, onRedo = vm::redo,
                    onShare = { export(true) }, onSave = { export(false) },
                    saving = vm.saving,
                    onCompare = { showOriginal = it },
                    onCopy = {
                        vm.copyEdit()
                        Toast.makeText(context, "Edit copied. Open another photo and tap Paste", Toast.LENGTH_SHORT).show()
                    },
                    onPaste = vm::pasteEdit, canPaste = EditClipboard.state != null,
                )
                Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 14.dp, vertical = 10.dp)) {
                    ImageStage(vm, showOriginal, onCompare = { showOriginal = it })
                }
                BottomPanel(vm)
            }
        }

        if (confirmExit) {
            DiscardDialog(onKeep = { confirmExit = false }, onDiscard = { confirmExit = false; onClose() })
        }
    }
}

@Composable
private fun TopBar(
    canUndo: Boolean, canRedo: Boolean,
    onClose: () -> Unit, onUndo: () -> Unit, onRedo: () -> Unit,
    onShare: () -> Unit, onSave: () -> Unit, saving: Boolean,
    onCompare: (Boolean) -> Unit,
    onCopy: () -> Unit, onPaste: () -> Unit, canPaste: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(Ic.Close, "Close editor", onClose)
        Spacer(Modifier.width(8.dp))
        GlassPill {
            SmallIcon(Ic.Undo, "Undo", canUndo, onUndo)
            SmallIcon(Ic.Redo, "Redo", canRedo, onRedo)
            SmallIcon(Ic.Copy, "Copy edit", true, onCopy)
            SmallIcon(Ic.Paste, "Paste edit", canPaste, onPaste)
            // Hold to see the original.
            Box(
                Modifier.size(34.dp).clip(CircleShape).pointerInput(Unit) {
                    detectTapGestures(onPress = { onCompare(true); tryAwaitRelease(); onCompare(false) })
                },
                contentAlignment = Alignment.Center,
            ) { LucideIcon(Ic.Compare, "Hold to compare", size = 18.dp) }
        }
        Spacer(Modifier.weight(1f))
        GlassIconButton(Ic.Share, "Share", onShare, enabled = !saving)
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier
                .height(44.dp)
                .clip(RoundedCornerShape(50))
                .background(Brush.linearGradient(listOf(Palette.AccentSoft, Palette.Accent)))
                .pressable(onSave, enabled = !saving)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (saving) CircularProgressIndicator(Modifier.size(16.dp), color = Palette.Ink, strokeWidth = 2.dp)
            else LucideIcon(Ic.Download, null, size = 17.dp, tint = Palette.Ink)
            Text("Save", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = Palette.Ink)
        }
    }
}

@Composable
private fun SmallIcon(@DrawableRes icon: Int, desc: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(34.dp).clip(CircleShape).pressable(onClick, enabled = enabled),
        contentAlignment = Alignment.Center,
    ) { LucideIcon(icon, desc, size = 18.dp, tint = if (enabled) Palette.Text else Palette.TextFaint) }
}

@Composable
private fun ImageStage(vm: EditorViewModel, showOriginal: Boolean, onCompare: (Boolean) -> Unit) {
    val cropping = vm.tool == EditorTool.Crop
    // Placing a mask uses the same touches as zooming, so zoom is off (and reset) in the Local tool.
    val masking = vm.tool == EditorTool.Local
    val fixed = cropping || masking
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val container = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
        when {
            vm.failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LucideIcon(Ic.Image, null, size = 36.dp, tint = Palette.TextDim)
                Spacer(Modifier.height(10.dp))
                Text("Couldn't open this image", style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim)
            }
            vm.loading || vm.rendered == null ->
                CircularProgressIndicator(color = Palette.Accent, strokeWidth = 2.dp)
            else -> {
                val shown = if (showOriginal && !cropping) vm.original ?: vm.rendered!! else vm.rendered!!
                var scale by remember { mutableFloatStateOf(1f) }
                var offset by remember { mutableStateOf(Offset.Zero) }
                LaunchedEffect(fixed) { if (fixed) { scale = 1f; offset = Offset.Zero } }
                val center = Offset(container.width / 2f, container.height / 2f)
                fun clamp(o: Offset, s: Float): Offset {
                    val mx = (s - 1f) * container.width / 2f
                    val my = (s - 1f) * container.height / 2f
                    return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
                }
                Image(
                    shown, "Photo",
                    Modifier
                        .fillMaxSize()
                        // Two-finger pinch to zoom (up to 8×) around your fingers, drag to pan.
                        .pointerInput(fixed) {
                            if (fixed) return@pointerInput
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val ns = (scale * zoom).coerceIn(1f, 8f)
                                val o = centroid - center - (centroid - center - offset) * (ns / scale) + pan
                                scale = ns
                                offset = clamp(o, ns)
                            }
                        }
                        // Double-tap: zoom to 3× where you tapped, or back to fit.
                        .pointerInput(fixed) {
                            if (fixed) return@pointerInput
                            detectTapGestures(onDoubleTap = { p ->
                                if (scale > 1.05f) { scale = 1f; offset = Offset.Zero }
                                else { scale = 3f; offset = clamp((center - p) * 2f, 3f) }
                            })
                        }
                        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                    contentScale = ContentScale.Fit,
                )
                if (scale > 1.05f) {
                    Text(
                        String.format(java.util.Locale.US, "%.1f×", scale),
                        Modifier.align(Alignment.BottomCenter).padding(8.dp)
                            .glass(RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = Palette.Text,
                    )
                }
                if (cropping) {
                    val rect = fitRect(container, shown.width, shown.height)
                    val ratio = vm.cropRatio
                    CropOverlay(
                        imageRect = rect,
                        crop = vm.state.geometry.crop,
                        ratioN = ratio?.let { it / vm.orientedAspect() },
                        onChange = { c -> vm.preview { s -> s.copy(geometry = s.geometry.copy(crop = c)) } },
                        onEnd = vm::commit,
                    )
                }
                if (masking && !showOriginal) LocalHandles(vm, fitRect(container, shown.width, shown.height))
                AnimatedVisibility(
                    showOriginal && !cropping,
                    Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    enter = fadeIn(), exit = fadeOut(),
                ) {
                    Text(
                        "ORIGINAL",
                        Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp),
                        color = Palette.Text,
                    )
                }
                if (vm.rendering || vm.analyzing) {
                    CircularProgressIndicator(
                        Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp),
                        color = Palette.Accent, strokeWidth = 2.dp,
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------- panel

@Composable
private fun BottomPanel(vm: EditorViewModel) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(bottom = 8.dp)
            .glass(RoundedCornerShape(30.dp))
            .padding(top = 14.dp, bottom = 6.dp),
    ) {
        AnimatedContent(
            vm.tool,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            label = "tool",
        ) { tool ->
            Box(Modifier.fillMaxWidth().height(160.dp)) {
                when (tool) {
                    EditorTool.Auto -> AutoPanel(vm)
                    EditorTool.Looks -> LooksPanel(vm)
                    EditorTool.Adjust -> AdjustPanel(vm)
                    EditorTool.Curve -> CurvePanel(vm)
                    EditorTool.Color -> ColorPanel(vm)
                    EditorTool.Local -> LocalPanel(vm)
                    EditorTool.Crop -> CropPanel(vm)
                }
            }
        }
        // Seven tools: the row scrolls sideways on narrow screens.
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ToolTab(Ic.Wand, "Auto", vm.tool == EditorTool.Auto) { vm.selectTool(EditorTool.Auto) }
            ToolTab(Ic.Palette, "Looks", vm.tool == EditorTool.Looks) { vm.selectTool(EditorTool.Looks) }
            ToolTab(Ic.Sliders, "Adjust", vm.tool == EditorTool.Adjust) { vm.selectTool(EditorTool.Adjust) }
            ToolTab(Ic.Curve, "Curve", vm.tool == EditorTool.Curve) { vm.selectTool(EditorTool.Curve) }
            ToolTab(Ic.Rainbow, "Colour", vm.tool == EditorTool.Color) { vm.selectTool(EditorTool.Color) }
            ToolTab(Ic.Target, "Local", vm.tool == EditorTool.Local) { vm.selectTool(EditorTool.Local) }
            ToolTab(Ic.Crop, "Crop", vm.tool == EditorTool.Crop) { vm.selectTool(EditorTool.Crop) }
        }
    }
}

@Composable
private fun ToolTab(@DrawableRes icon: Int, label: String, selected: Boolean, onClick: () -> Unit) {
    val c = if (selected) Palette.Accent else Palette.TextDim
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).pressable(onClick).padding(horizontal = 11.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LucideIcon(icon, null, size = 21.dp, tint = c)
        Spacer(Modifier.height(3.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = c)
    }
}

@Composable
private fun AutoPanel(vm: EditorViewModel) {
    val s = vm.state
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CompactCard(Ic.Wand, "Enhance", s.autoTone != null, Modifier.weight(1f), vm::toggleAuto)
            CompactCard(Ic.ScanEye, "Sharpen", s.sharpen != null, Modifier.weight(1f), vm::toggleSharpen)
            CompactCard(Ic.Aperture, "Background", s.bokeh > 0f, Modifier.weight(1f), vm::toggleBlur)
        }
        Spacer(Modifier.height(6.dp))
        if (s.bokeh > 0f) {
            // Blur strength, not a real aperture: the photo has no depth data, so no f-number is claimed.
            LabeledSlider(
                label = vm.blurStatus ?: "Background blur",
                valueText = "${(s.bokeh * 100).roundToInt()}%",
                value = s.bokeh, bipolar = false,
                onChange = { v -> vm.preview { it.copy(bokeh = v.coerceAtLeast(0.05f)) } }, onEnd = vm::commit,
            )
        } else if (s.autoTone != null) {
            LabeledSlider(
                label = "Strength", valueText = "${(s.autoAmount * 100).roundToInt()}%",
                value = s.autoAmount, bipolar = false,
                onChange = { v -> vm.preview { it.copy(autoAmount = v) } }, onEnd = vm::commit,
            )
        } else {
            Text(
                "Tap Enhance to let Emaginator fix exposure, colour and detail. Pinch to zoom, hold the compare button to see the original.",
                Modifier.fillMaxWidth().padding(top = 10.dp),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CompactCard(@DrawableRes icon: Int, title: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (active) Palette.Accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (active) Palette.Accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(18.dp))
            .pressable(onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(if (active) Palette.Accent else Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) { LucideIcon(icon, null, size = 16.dp, tint = if (active) Palette.Ink else Palette.Text) }
        Spacer(Modifier.height(5.dp))
        Text(title, style = MaterialTheme.typography.labelMedium, color = Palette.Text, maxLines = 1)
    }
}

@Composable
private fun SmartCard(
    @DrawableRes icon: Int, title: String, subtitle: String, active: Boolean,
    modifier: Modifier, onClick: () -> Unit,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (active) Palette.Accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (active) Palette.Accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
            .pressable(onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(if (active) Palette.Accent else Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) { LucideIcon(icon, null, size = 18.dp, tint = if (active) Palette.Ink else Palette.Text) }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.labelLarge, color = Palette.Text, maxLines = 1)
            Text(subtitle, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal), color = Palette.TextDim, maxLines = 1)
        }
    }
}

@Composable
internal fun LabeledSlider(
    label: String, valueText: String, value: Float, bipolar: Boolean,
    onChange: (Float) -> Unit, onEnd: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Spacer(Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = Palette.Text)
        }
        ValueSlider(value = value, onValueChange = onChange, onValueChangeFinished = onEnd, bipolar = bipolar)
    }
}

@Composable
private fun LooksPanel(vm: EditorViewModel) {
    var showLuts by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 14.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SegTab("Looks", !showLuts) { showLuts = false }
            SegTab("LUTs" + if (vm.state.grade.lut != null) " •" else "", showLuts) { showLuts = true }
        }
        if (showLuts) LutPanel(vm) else LookList(vm)
    }
}

@Composable
private fun SegTab(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(50)).background(if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent)
            .pressable(onClick).padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) Palette.Text else Palette.TextDim,
    )
}

@Composable
private fun LookList(vm: EditorViewModel) {
    val s = vm.state
    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(Looks.all, key = { it.id }) { look ->
                val selected = look.id == s.lookId
                Column(
                    Modifier.pressable({ vm.edit { it.copy(lookId = look.id, lookAmount = 1f) } }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(
                                if (selected) 2.dp else 1.dp,
                                if (selected) Palette.Accent else Color.White.copy(alpha = 0.12f),
                                RoundedCornerShape(16.dp),
                            ),
                    ) {
                        vm.lookThumbs[look.id]?.let {
                            Image(it, look.name, Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        look.name, style = MaterialTheme.typography.labelSmall,
                        color = if (selected) Palette.Accent else Palette.TextDim,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        if (s.lookId != Looks.Original.id) {
            Box(Modifier.padding(horizontal = 14.dp)) {
                LabeledSlider(
                    label = Looks.byId(s.lookId).name, valueText = "${(s.lookAmount * 100).roundToInt()}%",
                    value = s.lookAmount, bipolar = false,
                    onChange = { v -> vm.preview { it.copy(lookAmount = v) } }, onEnd = vm::commit,
                )
            }
        }
    }
}

private fun iconFor(k: AdjustKey): Int = when (k) {
    AdjustKey.Exposure -> Ic.Sun
    AdjustKey.Contrast -> Ic.Contrast
    AdjustKey.Highlights -> Ic.SunMedium
    AdjustKey.Shadows -> Ic.Moon
    AdjustKey.Whites -> Ic.Circle
    AdjustKey.Blacks -> Ic.CircleDot
    AdjustKey.Saturation -> Ic.Droplet
    AdjustKey.Vibrance -> Ic.Sparkles
    AdjustKey.Warmth -> Ic.Thermometer
    AdjustKey.Tint -> Ic.Blend
    AdjustKey.Clarity -> Ic.Mountain
    AdjustKey.Sharpness -> Ic.Focus
    AdjustKey.Denoise -> Ic.CloudFog
    AdjustKey.Vignette -> Ic.Eclipse
    AdjustKey.Grain -> Ic.Film
    AdjustKey.Fade -> Ic.SunDim
}

@Composable
private fun AdjustPanel(vm: EditorViewModel) {
    var key by rememberSaveable { mutableStateOf(AdjustKey.Exposure) }
    val manual = vm.state.manual
    val v = key.get(manual)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 14.dp)) {
            LabeledSlider(
                label = key.label,
                valueText = fmt(v, key.bipolar),
                value = v, bipolar = key.bipolar,
                onChange = { nv -> vm.preview { it.copy(manual = key.set(it.manual, nv)) } },
                onEnd = vm::commit,
            )
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(AdjustKey.entries, key = { it.name }) { k ->
                val selected = k == key
                val changed = abs(k.get(manual)) > 0.004f
                Column(
                    Modifier.width(64.dp).pressable({ key = k }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (selected) Palette.Text else Color.White.copy(alpha = 0.07f))
                            .border(
                                1.5.dp,
                                if (changed && !selected) Palette.Accent else Color.Transparent,
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        LucideIcon(iconFor(k), null, size = 19.dp, tint = if (selected) Palette.Ink else Palette.Text)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        k.label.substringBefore(' '),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (selected) Palette.Text else Palette.TextDim,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun fmt(v: Float, bipolar: Boolean): String {
    val n = (v * 100).roundToInt()
    return if (bipolar && n > 0) "+$n" else "$n"
}

private data class CropPreset(val label: String, val ratio: Float?, val original: Boolean = false)

private val cropPresets = listOf(
    CropPreset("Free", null),
    CropPreset("Original", null, original = true),
    CropPreset("1:1", 1f),
    CropPreset("4:5", 4f / 5f),
    CropPreset("3:2", 3f / 2f),
    CropPreset("16:9", 16f / 9f),
    CropPreset("9:16", 9f / 16f),
    CropPreset("XPan", 65f / 24f),
)

@Composable
private fun CropPanel(vm: EditorViewModel) {
    val g = vm.state.geometry
    var selected by rememberSaveable { mutableStateOf("Free") }
    Column(Modifier.fillMaxSize()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(cropPresets, key = { it.label }) { p ->
                val sel = p.label == selected
                Text(
                    p.label,
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (sel) Palette.Text else Color.White.copy(alpha = 0.07f))
                        .pressable({
                            selected = p.label
                            vm.applyCropRatio(if (p.original) vm.orientedAspect() else p.ratio)
                        })
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (sel) Palette.Ink else Palette.TextDim,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                LabeledSlider(
                    label = "Straighten",
                    valueText = String.format(java.util.Locale.US, "%.1f°", g.straighten),
                    value = g.straighten / 30f, bipolar = true,
                    onChange = { v -> vm.preview { it.copy(geometry = it.geometry.copy(straighten = v * 30f)) } },
                    onEnd = vm::commit,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            CropAction(Ic.RotateCw, "Rotate", vm::rotate)
            CropAction(Ic.Flip, "Flip", vm::flip)
            CropAction(Ic.RotateCcw, "Reset") {
                selected = "Free"
                vm.cropRatio = null
                vm.edit { it.copy(geometry = it.geometry.copy(crop = NRect.Full, straighten = 0f, quarterTurns = 0, flipH = false)) }
            }
        }
    }
}

@Composable
private fun CropAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.07f))
            .pressable(onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LucideIcon(icon, null, size = 16.dp)
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Text)
    }
}

@Composable
private fun DiscardDialog(onKeep: () -> Unit, onDiscard: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) { detectTapGestures { onKeep() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(24.dp)
                .widthIn(max = 380.dp)
                .glass(RoundedCornerShape(28.dp), tint = Color.White.copy(alpha = 0.10f))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(22.dp),
        ) {
            Text("Discard edits?", style = MaterialTheme.typography.titleLarge, color = Palette.Text)
            Spacer(Modifier.height(6.dp))
            Text("Your changes to this photo haven't been saved.", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Keep editing",
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.10f))
                        .pressable(onKeep)
                        .padding(vertical = 12.dp),
                    style = MaterialTheme.typography.labelLarge, color = Palette.Text, textAlign = TextAlign.Center,
                )
                Text(
                    "Discard",
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFFFF5A5F))
                        .pressable(onDiscard)
                        .padding(vertical = 12.dp),
                    style = MaterialTheme.typography.labelLarge, color = Color.White, textAlign = TextAlign.Center,
                )
            }
        }
    }
}
