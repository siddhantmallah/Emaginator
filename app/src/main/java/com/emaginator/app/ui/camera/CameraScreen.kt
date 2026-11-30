package com.emaginator.app.ui.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.emaginator.app.AppEvents
import com.emaginator.app.imaging.Bokeh
import com.emaginator.app.imaging.Looks
import com.emaginator.app.ui.glass.GlassIconButton
import com.emaginator.app.ui.glass.GlassPill
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LocalHazeState
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.ValueSlider
import com.emaginator.app.ui.glass.glass
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette
import com.emaginator.app.video.VideoFrames
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/** Developing continues even if the user leaves the camera mid-save. */
private val developScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** Survives leaving the camera so the last-shot thumbnail is still there when you come back. */
private object CameraMemory {
    val pending = mutableIntStateOf(0)
    val lastUri = mutableStateOf<Uri?>(null)
    val lastThumb = mutableStateOf<Bitmap?>(null)
    /** The last capture was a video (tapping the thumbnail opens Reframe instead of the photo editor). */
    val lastIsVideo = mutableStateOf(false)
    val executor: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor()
}

enum class GridStyle(val label: String) { Off("Off"), Thirds("Thirds"), Golden("Golden"), Spiral("Spiral") }

private val apertures = listOf(1.4f, 2f, 2.8f, 4f, 5.6f, 8f, 16f)

private fun Context.has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

@Composable
fun CameraScreen(onClose: () -> Unit, onOpenEditor: (Uri) -> Unit, onOpenReframe: (Uri) -> Unit) {
    val context = LocalContext.current
    val needsStorage = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
    val perms = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            if (needsStorage) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.toTypedArray()
    }
    var granted by remember { mutableStateOf(context.has(Manifest.permission.CAMERA)) }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = context.has(Manifest.permission.CAMERA)
        asked = true
    }
    LaunchedEffect(Unit) {
        val storageMissing = needsStorage && !context.has(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (!granted || storageMissing) launcher.launch(perms)
    }

    if (granted) {
        CameraContent(onClose, onOpenEditor, onOpenReframe)
    } else {
        PermissionGate(
            asked = asked,
            onClose = onClose,
            onAllow = {
                if (asked) {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else launcher.launch(perms)
            },
        )
    }
}

@Composable
private fun CameraContent(onClose: () -> Unit, onOpenEditor: (Uri) -> Unit, onOpenReframe: (Uri) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val haze = rememberHazeState()

    // The camera opens the way you left it: mode, look, flash, timer, grid, frame and the smart options.
    val uiPrefs = remember {
        context.getSharedPreferences("emg_camera_ui", Context.MODE_PRIVATE).also { p ->
            // One-time move to the calmer defaults: the camera's own picture (Original), no scene
            // re-processing, no grid / tips / scene badge, and the phone's own portrait blur.
            if (!p.getBoolean("defaults_v2", false)) {
                p.edit().putString("look", Looks.Original.id).putBoolean("autoScene", false)
                    .putBoolean("tips", false).putString("grid", GridStyle.Off.name).remove("lut")
                    .putBoolean("defaults_v2", true).apply()
                context.getSharedPreferences("emg_camera", Context.MODE_PRIVATE).edit().putBoolean("prefer_vendor", true).apply()
            }
        }
    }
    var flashMode by rememberSaveable { mutableIntStateOf(uiPrefs.getInt("flash", ImageCapture.FLASH_MODE_OFF)) }
    var timer by rememberSaveable { mutableIntStateOf(uiPrefs.getInt("timer", 0)) }
    var grid by rememberSaveable { mutableStateOf(enumOr(uiPrefs.getString("grid", null), GridStyle.Off)) }
    var aspect by rememberSaveable { mutableStateOf(enumOr(uiPrefs.getString("aspect", null), CameraAspect.Classic)) }
    var lookId by rememberSaveable { mutableStateOf(uiPrefs.getString("look", null) ?: Looks.Original.id) }
    // A LUT from the library (built-in cinema looks or your imported .cube files), shown live and baked into photos.
    var lutId by rememberSaveable { mutableStateOf(uiPrefs.getString("lut", null)) }
    var lutApplied by remember { mutableStateOf<com.emaginator.app.imaging.AppliedLut?>(null) }
    var lutEntries by remember { mutableStateOf<List<com.emaginator.app.imaging.LutEntry>>(emptyList()) }
    LaunchedEffect(Unit) { lutEntries = com.emaginator.app.imaging.LutLibrary.list(context) }
    LaunchedEffect(lutId) {
        lutApplied = lutId?.let { com.emaginator.app.imaging.LutLibrary.applied(context, it) }
        if (lutId != null && lutApplied == null) lutId = null
    }
    var autoScene by rememberSaveable { mutableStateOf(uiPrefs.getBoolean("autoScene", false)) }
    var tipsOn by rememberSaveable { mutableStateOf(uiPrefs.getBoolean("tips", false)) }
    var bestShot by rememberSaveable { mutableStateOf(false) }
    var palm by rememberSaveable { mutableStateOf(uiPrefs.getBoolean("palm", false)) }
    var peaking by rememberSaveable { mutableStateOf(true) }
    var fNumber by rememberSaveable { mutableFloatStateOf(2f) }
    var smartMenu by remember { mutableStateOf(false) }
    // Off by default: the scene badge still suggests a look, but only a tap applies it. Silently
    // swapping in a film look because an image label changed made photos unpredictable.
    var sceneOptimizer by rememberSaveable { mutableStateOf(false) }
    var crispness by rememberSaveable { mutableIntStateOf(uiPrefs.getInt("crispness", 1)) }
    var manualLook by rememberSaveable { mutableStateOf(false) }
    var pinchZoom by remember { mutableFloatStateOf(1f) }
    var looksOpen by remember { mutableStateOf(false) }
    val look = Looks.byId(lookId)

    var ev by remember { mutableFloatStateOf(0f) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusKey by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var countdownByHand by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    var lastShotAt by remember { mutableLongStateOf(0L) }
    var pending by CameraMemory.pending
    var lastUri by CameraMemory.lastUri
    var lastThumb by CameraMemory.lastThumb
    var lastIsVideo by CameraMemory.lastIsVideo
    var micOn by rememberSaveable { mutableStateOf(true) }
    var hasMic by remember { mutableStateOf(context.has(Manifest.permission.RECORD_AUDIO)) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasMic = ok
        if (!ok) micOn = false
    }
    val flashOverlay = remember { Animatable(0f) }
    val sound = remember { runCatching { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }.getOrNull() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onOpenEditor(uri)
    }

    val previewView = remember {
        PreviewView(context).apply {
            id = View.generateViewId()
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val assistant = remember { SceneAssistant(context.applicationContext) }
    val ctrl = remember {
        CameraController(context, lifecycleOwner, startMode = enumOr(uiPrefs.getString("mode", null), CameraMode.Photo))
    }
    LaunchedEffect(flashMode, timer, grid, aspect, lookId, autoScene, tipsOn, palm, crispness, ctrl.mode, lutId) {
        uiPrefs.edit()
            .putInt("flash", flashMode).putInt("timer", timer).putString("grid", grid.name).putString("aspect", aspect.name)
            .putString("look", lookId).putBoolean("autoScene", autoScene).putBoolean("tips", tipsOn)
            .putBoolean("palm", palm).putInt("crispness", crispness).putString("mode", ctrl.mode.name).putString("lut", lutId)
            .apply()
    }
    // Shared and never shut down: a capture still in flight when you leave the camera must be able to
    // deliver its result, or the saving spinner would wait for it forever.
    val executor = CameraMemory.executor
    val mode = ctrl.mode

    LaunchedEffect(Unit) {
        runCatching { ctrl.start(previewView.surfaceProvider) }
            .onFailure { Toast.makeText(context, "Camera unavailable", Toast.LENGTH_SHORT).show() }
    }

    LaunchedEffect(ctrl.isRecording) { previewView.keepScreenOn = ctrl.isRecording }

    // Sound for video: ask once, the first time Video is opened.
    LaunchedEffect(mode) {
        if (mode == CameraMode.Video && !hasMic && micOn) micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    DisposableEffect(Unit) {
        AppEvents.cameraActive = true
        assistant.startSensors()
        val orientation = object : OrientationEventListener(context) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                ctrl.setRotation(
                    when (o) {
                        in 45 until 135 -> Surface.ROTATION_270
                        in 135 until 225 -> Surface.ROTATION_180
                        in 225 until 315 -> Surface.ROTATION_90
                        else -> Surface.ROTATION_0
                    }
                )
            }
        }
        orientation.enable()
        onDispose {
            AppEvents.cameraActive = false
            orientation.disable()
            ctrl.stop()
            assistant.stop()
            sound?.release()
        }
    }

    // What the analyser should look for.
    LaunchedEffect(tipsOn, bestShot, palm, mode, sceneOptimizer, ctrl.vendorProcessing) {
        assistant.wantFaces = tipsOn || bestShot
        assistant.wantGestures = palm
        assistant.wantScene = tipsOn || sceneOptimizer
        assistant.wantPortraitMask = mode == CameraMode.Portrait && !ctrl.vendorProcessing && LivePreviewEffect.supportsLiveDepth
        assistant.wantHistogram = mode == CameraMode.Pro
    }

    // Feed the assistant viewfinder frames (keeps the camera free for Ultra HDR capture).
    LaunchedEffect(previewView) {
        while (true) {
            delay(if (assistant.wantPortraitMask || assistant.wantGestures) 150L else 260L)
            if (!assistant.ready || ctrl.camera == null) continue
            // A small copy scaled on the GPU (the analysis works at <= 640 px anyway). Copying the full-size
            // viewfinder several times a second on the main thread was a steady source of stutter.
            val frame = runCatching {
                val tv = previewView.getChildAt(0) as? android.view.TextureView
                if (tv != null && tv.width > 0 && tv.height > 0) {
                    val k = 640f / maxOf(tv.width, tv.height)
                    if (k < 1f) tv.getBitmap((tv.width * k).toInt(), (tv.height * k).toInt()) else tv.bitmap
                } else previewView.bitmap
            }.getOrNull() ?: continue
            assistant.submit(frame)
        }
    }

    // Scene optimiser: switch to the scene's look unless you've picked one yourself.
    val scene = assistant.scene
    LaunchedEffect(scene?.id, sceneOptimizer) {
        if (scene != null && sceneOptimizer && !manualLook && mode != CameraMode.Night) lookId = scene.lookId
    }

    // X-Ray uses a real infrared/mono sensor on phones that have one.
    LaunchedEffect(lookId) { ctrl.setInfrared(lookId == Looks.XRay.id) }

    LaunchedEffect(ev, ctrl.camera) { ctrl.setExposure(ev) }
    LaunchedEffect(ctrl.camera) { ev = 0f; focusPoint = null }

    // Live look, macro focus peaking and the portrait depth preview.
    // Focus peaking whenever focus is set by hand (Macro, or Pro with manual focus).
    val showPeaking = (mode == CameraMode.Macro || (mode == CameraMode.Pro && ctrl.manualFocus != null)) && peaking && LivePreviewEffect.supportsPeaking
    // With the phone's own portrait blur the phone renders the effect; don't stack ours on top.
    val ownPortrait = mode == CameraMode.Portrait && !ctrl.vendorProcessing
    val liveMask = if (ownPortrait) assistant.portraitMask else null
    val liveBlur = if (ownPortrait) Bokeh.strengthFor(fNumber) * 0.022f else 0f
    LaunchedEffect(lookId, showPeaking, liveMask, liveBlur, mode, lutApplied) {
        // Video is recorded straight from the camera, without a look, so preview it that way too.
        val liveAdj = if (mode == CameraMode.Video) com.emaginator.app.imaging.Adjustments.None else look.adjustments
        val liveGrade = if (mode == CameraMode.Video) com.emaginator.app.imaging.Grade.None else com.emaginator.app.imaging.Grade(lut = lutApplied)
        LivePreviewEffect.apply(previewView, liveAdj, showPeaking, liveMask, liveBlur, liveGrade)
    }
    DisposableEffect(previewView) {
        val l = View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                (v.getTag(com.emaginator.app.R.id.tag_preview_look) as? LivePreviewEffect.Look)
                    ?.let { LivePreviewEffect.apply(v, it.adj, it.peaking, it.mask, it.blur, it.grade) }
            }
        }
        previewView.addOnLayoutChangeListener(l)
        onDispose { previewView.removeOnLayoutChangeListener(l); LivePreviewEffect.clear(previewView) }
    }

    LaunchedEffect(focusKey) {
        if (focusPoint != null) { delay(4000); focusPoint = null }
    }

    fun focusAt(o: Offset) {
        ctrl.focusAt(previewView.meteringPointFactory.createPoint(o.x, o.y))
        focusPoint = o
        focusKey++
    }

    fun spec() = ShotSpec(
        mirror = ctrl.front, aspect = aspect, look = look, autoScene = autoScene, mode = mode,
        lensModel = ctrl.activeStop()?.lens?.description,
        bokeh = if (mode == CameraMode.Portrait && !ctrl.vendorProcessing) Bokeh.strengthFor(fNumber) else 0f,
        vendor = ctrl.vendorProcessing,
        lut = lutApplied,
        crispness = crispness,
        // Zoom beyond the native ratio of the lens in use is a crop (e.g. 2× on the main lens).
        digitalZoom = run {
            val native = ctrl.lensSet.lenses
                .mapNotNull { it.zoomRatio }
                .filter { it <= ctrl.zoom + 0.05f }
                .maxOrNull() ?: 1f
            if (ctrl.boundDirectId != null) ctrl.zoom else ctrl.zoom / native
        },
    )

    fun saved(res: CapturePipeline.Result?, appCtx: Context) {
        if (res?.uri != null) {
            lastUri = res.uri
            lastIsVideo = false
            lastThumb = res.thumbnail
            res.note?.let { Toast.makeText(appCtx, it, Toast.LENGTH_SHORT).show() }
        } else Toast.makeText(appCtx, "Couldn't save the photo", Toast.LENGTH_SHORT).show()
    }

    fun toggleRecording() {
        if (ctrl.isRecording) { ctrl.stopRecording(); return }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val appCtx = context.applicationContext
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound?.play(MediaActionSound.START_VIDEO_RECORDING)
        lastShotAt = System.currentTimeMillis()
        val started = ctrl.startRecording(withAudio = micOn && hasMic) { result ->
            if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound?.play(MediaActionSound.STOP_VIDEO_RECORDING)
            result.error?.let { Toast.makeText(appCtx, it, Toast.LENGTH_LONG).show() }
            val uri = result.uri ?: return@startRecording
            lastUri = uri
            lastIsVideo = true
            pending++
            developScope.launch {
                lastThumb = VideoFrames.thumbnail(appCtx, uri)
                pending--
            }
        }
        if (!started) Toast.makeText(appCtx, "Video isn't ready yet", Toast.LENGTH_SHORT).show()
    }

    /**
     * Super-resolution shot: a quick burst while you hold still, merged into one larger, more detailed
     * picture. Developing continues if you leave the camera.
     */
    fun fireSuperRes() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound?.play(MediaActionSound.SHUTTER_CLICK)
        lastShotAt = System.currentTimeMillis()
        val s = ShotSpec(
            mirror = false, aspect = aspect, look = look, autoScene = autoScene, mode = mode,
            lensModel = ctrl.activeStop()?.lens?.description, crispness = crispness, lut = lutApplied, superRes = true,
        )
        val appCtx = context.applicationContext
        shooting = true
        pending++
        scope.launch {
            val burst = try {
                ctrl.captureBurst(com.emaginator.app.imaging.SuperRes.FRAMES, executor)
            } catch (e: kotlinx.coroutines.CancellationException) {
                pending--; shooting = false; ctrl.processing = null
                throw e
            }
            shooting = false
            developScope.launch {
                val res = runCatching {
                    CapturePipeline.developSuperRes(appCtx, burst, s) { p -> developScope.launch { ctrl.processing = p } }
                }.onFailure { android.util.Log.e("EmgCam", "super-res failed", it) }.getOrNull()
                ctrl.processing = null
                saved(res, appCtx)
                pending--
            }
        }
    }

    /** Full-sensor shot: the viewfinder pauses for a moment while the camera reads out the whole sensor. */
    fun fireHiRes() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound?.play(MediaActionSound.SHUTTER_CLICK)
        lastShotAt = System.currentTimeMillis()
        val appCtx = context.applicationContext
        val lens = ctrl.activeStop()?.lens?.description
        shooting = true
        pending++
        scope.launch {
            ctrl.processing = 5
            val uri = ctrl.captureHiRes(lens) { p -> ctrl.processing = p }
            ctrl.processing = null
            shooting = false
            if (uri != null) {
                lastUri = uri; lastIsVideo = false
                lastThumb = com.emaginator.app.imaging.BitmapIO.decode(appCtx, uri, 240)
                Toast.makeText(appCtx, "Saved at full resolution", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(appCtx, "Full-resolution capture isn't available here; try 12 MP", Toast.LENGTH_LONG).show()
            pending--
        }
    }

    fun fire() {
        if (mode == CameraMode.Video) { toggleRecording(); return }
        if (mode == CameraMode.Photo && ctrl.hiRes && ctrl.hiResTarget() != null) { fireHiRes(); return }
        if (mode == CameraMode.Photo && ctrl.superRes && !ctrl.front && ctrl.hiResTarget() == null) { fireSuperRes(); return }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode == AudioManager.RINGER_MODE_NORMAL) sound?.play(MediaActionSound.SHUTTER_CLICK)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch { flashOverlay.snapTo(0.9f); flashOverlay.animateTo(0f, tween(320)) }
        lastShotAt = System.currentTimeMillis()
        val s = spec()
        val appCtx = context.applicationContext
        pending++
        // Our own multi-frame Night merge, used when the phone doesn't offer its night mode to apps.
        if (mode == CameraMode.Night && !ctrl.vendorProcessing) {
            val frames = when {
                assistant.stats.luma < 0.08f -> 8
                assistant.stats.luma < 0.18f -> 6
                else -> 4
            }
            shooting = true
            scope.launch {
                val burst = try {
                    ctrl.captureBurst(frames, executor)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Left the camera mid-burst: nothing to develop, but don't leave the spinner waiting.
                    pending--; shooting = false; ctrl.processing = null
                    throw e
                }
                shooting = false
                developScope.launch {
                    val res = runCatching {
                        CapturePipeline.developNight(appCtx, burst, s) { p -> developScope.launch { ctrl.processing = p } }
                    }.onFailure { android.util.Log.e("EmgCam", "night failed", it) }.getOrNull()
                    ctrl.processing = null
                    saved(res, appCtx)
                    pending--
                }
            }
        } else {
            fun take(isRetry: Boolean) {
                ctrl.capture(flashMode, executor) { raw, failure ->
                    developScope.launch {
                        if (raw == null) {
                            // Some phones advertise capture setups they then refuse: switch and retake once.
                            if (!isRetry && failure != null && ctrl.recoverFromCaptureFailure(failure)) {
                                Toast.makeText(appCtx, "Tuning the camera for this phone… retaking", Toast.LENGTH_SHORT).show()
                                take(isRetry = true)
                            } else {
                                Toast.makeText(appCtx, "Capture failed, please try again", Toast.LENGTH_SHORT).show()
                                pending--
                            }
                            return@launch
                        }
                        val res = runCatching { CapturePipeline.develop(appCtx, raw, s) }
                            .onFailure { android.util.Log.e("EmgCam", "develop failed", it) }.getOrNull()
                        saved(res, appCtx)
                        pending--
                    }
                }
            }
            take(isRetry = false)
        }
    }

    fun shoot(seconds: Int = timer, byHand: Boolean = false) {
        if (countdown > 0 || ctrl.camera == null || shooting || ctrl.processing != null) return
        scope.launch {
            if (seconds > 0) {
                countdownByHand = byHand
                for (i in seconds downTo 1) { countdown = i; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); delay(1000) }
                countdown = 0
            }
            fire()
        }
    }

    LaunchedEffect(Unit) { AppEvents.shutter.collect { shoot() } }

    // Palm / peace-sign capture: hold the gesture briefly, then a 3-second countdown.
    // The assistant counts how long the gesture is held; each completed hold bumps the trigger once.
    var handledTrigger by remember { mutableIntStateOf(assistant.gestureTrigger) }
    LaunchedEffect(assistant.gestureTrigger) {
        val t = assistant.gestureTrigger
        if (t == handledTrigger) return@LaunchedEffect
        handledTrigger = t
        if (palm && System.currentTimeMillis() - lastShotAt > 4000) shoot(3, byHand = true)
    }

    // Best shot: steady, level, focused and everyone smiling with eyes open → shoot.
    val ready = bestShot && mode != CameraMode.Video && assistant.readyForBestShot(ctrl.focusSettled) && countdown == 0 && !shooting
    LaunchedEffect(ready) {
        if (ready) {
            delay(700)
            if (System.currentTimeMillis() - lastShotAt > 3500) shoot(0)
        }
    }

    // Scene stats change several times a second; derivedStateOf only recomposes when the tip itself changes.
    val tip by remember { derivedStateOf { if (tipsOn) assistant.tip(ctrl.mode, ctrl.zoom, lookId, ctrl.front, ctrl.macroSuggested) else null } }

    // ---------------------------------------------------------------- UI pieces
    val previewArea: @Composable (Modifier) -> Unit = { mod ->
        Box(mod.clip(RoundedCornerShape(4.dp))) {
            AndroidView(
                factory = { (previewView.parent as? android.view.ViewGroup)?.removeView(previewView); previewView },
                modifier = Modifier.fillMaxSize().hazeSource(haze),
            )
            FrameOverlay(
                aspect = if (mode == CameraMode.Video) CameraAspect.Classic else aspect, grid = grid, roll = { assistant.roll },
                faces = if (tipsOn || bestShot) assistant.faces else emptyList(),
                showTarget = tipsOn, modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(ctrl.camera) {
                        detectTapGestures(
                            onTap = { smartMenu = false; focusAt(it) },
                            onDoubleTap = { scope.launch { ctrl.flip() } },
                        )
                    }
                    .pointerInput(ctrl.camera) {
                        // Two-finger pinch: track our own target so fast pinches don't fight the
                        // camera's (slightly delayed) zoom state.
                        awaitEachGesture {
                            val first = awaitFirstDown(requireUnconsumed = false)
                            pinchZoom = ctrl.zoom
                            var multi = false
                            var last = first.position
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.count { it.pressed }
                                if (pressed == 1) event.changes.firstOrNull { it.id == first.id }?.let { last = it.position }
                                if (pressed >= 2) multi = true
                                if (pressed >= 2) {
                                    val z = event.calculateZoom()
                                    if (z != 1f) {
                                        pinchZoom = (pinchZoom * z).coerceIn(ctrl.minZoom, ctrl.maxZoom)
                                        ctrl.zoomTo(pinchZoom)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                            // A clear sideways swipe with one finger switches to the next / previous mode.
                            val dx = last.x - first.position.x
                            val dy = last.y - first.position.y
                            if (!multi && focusPoint == null && abs(dx) > 90.dp.toPx() && abs(dx) > 2.2f * abs(dy) && !ctrl.isRecording) {
                                val modes = ctrl.availableModes
                                val i = modes.indexOf(ctrl.mode) + if (dx < 0) 1 else -1
                                modes.getOrNull(i)?.let { m -> scope.launch { ctrl.setMode(m) } }
                            }
                        }
                    }
                    .pointerInput(ctrl.camera) {
                        detectTransformGestures { _, pan, zoomChange, _ ->
                            if (zoomChange != 1f) Unit
                            else if (focusPoint != null && abs(pan.y) > abs(pan.x)) {
                                ev = (ev - pan.y / 260f).coerceIn(-2f, 2f)
                                focusKey++
                            }
                        }
                    }
            )
            focusPoint?.let { FocusRing(it, ev) }

            AnimatedVisibility(
                (tipsOn || sceneOptimizer) && scene != null && countdown == 0 && mode != CameraMode.Video && mode != CameraMode.Pro,
                Modifier.align(Alignment.TopStart).padding(10.dp),
                enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut(),
            ) {
                val sc = scene ?: return@AnimatedVisibility
                SceneBadge(
                    scene = sc,
                    optimised = lookId == sc.lookId && (sc.mode == null || sc.mode == mode),
                    onOptimise = {
                        manualLook = false
                        lookId = sc.lookId
                        sc.mode?.let { m -> if (m in ctrl.availableModes) scope.launch { ctrl.setMode(m) } }
                        sc.zoom?.let { z -> ctrl.zoomTo(z) }
                    },
                )
            }

            AnimatedVisibility(
                tip != null && countdown == 0 && mode != CameraMode.Video && mode != CameraMode.Pro,
                // Below the scene badge, so the two never overlap.
                Modifier.align(Alignment.TopCenter).padding(top = if ((tipsOn || sceneOptimizer) && scene != null) 96.dp else 58.dp),
                enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut() + slideOutVertically { -it / 2 },
            ) {
                val t = tip ?: return@AnimatedVisibility
                TipChip(t) {
                    when (val a = t.action) {
                        is TipAction.Mode -> scope.launch { ctrl.setMode(a.mode) }
                        is TipAction.Look -> lookId = a.id
                        is TipAction.Zoom -> ctrl.zoomTo(a.ratio)
                        TipAction.Brighten -> ev = (ev + 0.7f).coerceAtMost(2f)
                        null -> Unit
                    }
                }
            }

            if (mode == CameraMode.Video) {
                if (ctrl.openGate) OpenGateGuides(Modifier.fillMaxSize())
                Column(Modifier.align(Alignment.TopCenter).padding(top = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (ctrl.isRecording) RecordingChip(ctrl.recordedNanos, ctrl.isPaused, onPause = { ctrl.togglePause() })
                    else VideoFormatChip(ctrl.openGate, ctrl.videoResolution, ctrl.videoFps)
                    if (ctrl.openGate && !ctrl.isRecording) { Spacer(Modifier.height(6.dp)); OpenGateLegend() }
                }
            }
            if (mode == CameraMode.Pro) {
                Histogram(assistant.histogram, Modifier.align(Alignment.TopStart).padding(10.dp))
                ExposureReadout(ctrl, Modifier.align(Alignment.TopEnd).padding(10.dp))
            }
            ctrl.processing?.let { p -> ProgressBadge(p, Modifier.align(Alignment.Center)) }
            if (shooting && ctrl.processing == null) ProgressBadge(0, Modifier.align(Alignment.Center))

            if (countdown > 0) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (countdownByHand) LucideIcon(Ic.Hand, null, size = 30.dp, tint = Palette.Accent)
                    Text(
                        "$countdown",
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = 120.sp, fontWeight = FontWeight.Light),
                        color = Color.White.copy(alpha = 0.92f),
                    )
                }
            }
            if (bestShot && countdown == 0) {
                Text(
                    if (ready) "Hold…" else "Best shot armed",
                    Modifier.align(Alignment.BottomStart).padding(10.dp)
                        .glass(RoundedCornerShape(50), tint = if (ready) Palette.Accent.copy(alpha = 0.3f) else Palette.GlassFill)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Palette.Text,
                )
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = flashOverlay.value }.background(Color.Black))
        }
    }

    val overlayControls: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, horizontalAlignment = Alignment.CenterHorizontally) {
            if (mode == CameraMode.Macro && ctrl.supportsManualFocus) {
                MacroBar(
                    focus = ctrl.manualFocus, distanceCm = ctrl.focusDistanceCm,
                    peaking = peaking, peakingAvailable = LivePreviewEffect.supportsPeaking,
                    onFocus = { ctrl.setManualFocus(it) }, onAuto = { ctrl.clearManualFocus() },
                    onPeaking = { peaking = !peaking },
                )
                Spacer(Modifier.height(10.dp))
            }
            if ((mode == CameraMode.Night || mode == CameraMode.Portrait) && ctrl.vendorAvailable) {
                EngineSwitch(mode, phone = ctrl.vendorProcessing) { scope.launch { ctrl.setPreferVendor(!ctrl.preferVendor) } }
                Spacer(Modifier.height(8.dp))
            }
            if (ownPortrait) {
                // Blur strength for our own subject-mask blur (the phone's portrait mode sets its own).
                ApertureDial(fNumber) { fNumber = it }
                Spacer(Modifier.height(10.dp))
            }
            LensDial(
                stops = ctrl.stops, active = ctrl.activeStop(), shownZoom = ctrl.displayZoom,
                zoom = ctrl.zoom, minZoom = ctrl.minZoom, maxZoom = ctrl.maxZoom,
                onSelect = { s -> scope.launch { ctrl.select(s) } },
                onZoom = { ctrl.zoomTo(it) },
            )
            Spacer(Modifier.height(10.dp))
            if (mode == CameraMode.Video) {
                if (!ctrl.isRecording) VideoBar(
                    openGate = ctrl.openGate, onOpenGate = { scope.launch { ctrl.setOpenGate(!ctrl.openGate) } },
                    fps = ctrl.videoFps, onFps = {
                        val list = ctrl.supportedFps
                        val next = list[(list.indexOf(ctrl.videoFps) + 1).mod(list.size)]
                        scope.launch { ctrl.setVideoFps(next) }
                    },
                    stabilize = ctrl.videoStabilize, onStabilize = {
                        if (!ctrl.videoStabilize && ctrl.openGate) {
                            Toast.makeText(context, "Stabilisation crops the edges of the Open Gate frame", Toast.LENGTH_SHORT).show()
                        }
                        scope.launch { ctrl.setVideoStabilize(!ctrl.videoStabilize) }
                    },
                    mic = micOn && hasMic, onMic = {
                        if (!hasMic) micPermission.launch(Manifest.permission.RECORD_AUDIO) else micOn = !micOn
                    },
                    torch = ctrl.torch, hasTorch = ctrl.hasFlash, onTorch = { ctrl.switchTorch(!ctrl.torch) },
                )
            } else if (mode == CameraMode.Pro) {
                ProPanel(ctrl)
            } else if (looksOpen) LookStrip(
                selected = if (lutId != null) null else lookId,
                onSelect = { lookId = it; lutId = null; manualLook = true; looksOpen = false },
                luts = lutEntries, selectedLut = lutId,
                // A LUT is a complete grade on its own, so the look underneath goes back to Original.
                onSelectLut = { id -> lutId = id; lookId = Looks.Original.id; manualLook = true; looksOpen = false },
            ) else {
                // Collapsed: one chip saying what's applied; tap to choose another.
                val current = lutId?.let { id -> lutEntries.firstOrNull { it.id == id }?.name } ?: look.name
                Row(
                    Modifier.glass(RoundedCornerShape(50)).pressable({ looksOpen = true }).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LucideIcon(Ic.Palette, null, size = 14.dp, tint = if (lookId == Looks.Original.id && lutId == null) Palette.TextDim else Palette.Accent)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        "LOOK  ·  " + current.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold),
                        color = Palette.Text,
                    )
                }
            }
        }
    }

    val thumb: @Composable () -> Unit = {
        Thumbnail(lastThumb, busy = pending > 0) {
            val u = lastUri
            if (ctrl.isRecording) return@Thumbnail
            if (u != null) { if (lastIsVideo) onOpenReframe(u) else onOpenEditor(u) }
            else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
    val shutter: @Composable () -> Unit = {
        if (mode == CameraMode.Video) RecordButton(
            enabled = ctrl.camera != null && countdown == 0,
            recording = ctrl.isRecording,
            onClick = { if (ctrl.isRecording) ctrl.stopRecording() else shoot() },
        ) else ShutterButton(
            enabled = ctrl.camera != null && countdown == 0 && !shooting && ctrl.processing == null,
            armed = bestShot, night = mode == CameraMode.Night,
            onClick = { shoot() },
        )
    }
    val flipButton: @Composable () -> Unit = {
        GlassIconButton(
            Ic.SwitchCamera, "Switch camera", { scope.launch { ctrl.flip() } },
            size = 56.dp, iconSize = 24.dp, enabled = ctrl.hasFront,
        )
    }
    val modes: @Composable () -> Unit = {
        ModeSelector(ctrl.availableModes, mode) { m -> scope.launch { ctrl.setMode(m) } }
    }
    val toolbar: @Composable (Boolean) -> Unit = { vertical ->
        CameraToolbar(
            vertical = vertical,
            flashMode = flashMode, // Flash needs auto-exposure, so it's unavailable while ISO / shutter are set by hand.
            hasFlash = ctrl.hasFlash && mode != CameraMode.Night && mode != CameraMode.Video && !(mode == CameraMode.Pro && ctrl.manualExposureActive), onFlash = {
                flashMode = when (flashMode) {
                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                    else -> ImageCapture.FLASH_MODE_OFF
                }
            },
            timer = timer, onTimer = { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } },
            grid = grid, onGrid = { grid = GridStyle.entries[(grid.ordinal + 1) % GridStyle.entries.size] },
            aspect = aspect, onAspect = { aspect = CameraAspect.entries[(aspect.ordinal + 1) % CameraAspect.entries.size] },
            smartActive = bestShot || palm, onSmart = { smartMenu = !smartMenu },
            ultraHdr = ctrl.ultraHdr && mode != CameraMode.Video && !(ctrl.hiRes && ctrl.hiResTarget() != null),
            showAspect = mode != CameraMode.Video,
            // Resolution switch: full-sensor capture where the phone allows it, otherwise multi-frame super-res.
            hiResLabel = ctrl.hiResTarget()?.let { "${HiResCapture.megapixels(it)} MP" }
                ?: if (mode == CameraMode.Photo && !ctrl.front) "24 MP" else null,
            hiResOn = if (ctrl.hiResTarget() != null) ctrl.hiRes else ctrl.superRes,
            onHiRes = {
                if (ctrl.hiResTarget() != null) ctrl.switchHiRes(!ctrl.hiRes)
                else {
                    ctrl.switchSuperRes(!ctrl.superRes)
                    if (ctrl.superRes) Toast.makeText(context, "24 MP: hold still for a second while it merges several frames", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
    val smartPanel: @Composable (Modifier) -> Unit = { mod ->
        AnimatedVisibility(smartMenu, mod, enter = fadeIn() + scaleIn(initialScale = 0.92f), exit = fadeOut()) {
            SmartPanel(
                autoScene = autoScene, onAutoScene = { autoScene = !autoScene },
                tips = tipsOn, onTips = { tipsOn = !tipsOn },
                optimizer = sceneOptimizer, onOptimizer = { sceneOptimizer = !sceneOptimizer; manualLook = false },
                bestShot = bestShot, onBestShot = { bestShot = !bestShot },
                palm = palm, onPalm = { palm = !palm },
                grid = grid,
                crispness = crispness, onCrispness = { crispness = it },
            )
        }
    }

    CompositionLocalProvider(LocalHazeState provides haze) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val landscape = maxWidth > maxHeight
            // Standard (non Open Gate) video is 16:9, so the viewfinder takes that shape.
            val wide169 = mode == CameraMode.Video && !ctrl.openGate
            if (!landscape) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassIconButton(Ic.Close, "Close camera", onClose)
                        Spacer(Modifier.weight(1f))
                        toolbar(false)
                    }
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                        previewArea(Modifier.fillMaxWidth().aspectRatio(if (wide169) 9f / 16f else 3f / 4f, matchHeightConstraintsFirst = false))
                        overlayControls(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 6.dp))
                        smartPanel(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 12.dp))
                    }
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) { modes() }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) { thumb(); shutter(); flipButton() }
                }
            } else {
                Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Column(
                        Modifier.fillMaxHeight().padding(10.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        GlassIconButton(Ic.Close, "Close camera", onClose)
                        toolbar(true)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        previewArea(Modifier.fillMaxHeight().aspectRatio(if (wide169) 16f / 9f else 4f / 3f, matchHeightConstraintsFirst = true))
                        overlayControls(Modifier.align(Alignment.BottomCenter).widthIn(max = 560.dp).padding(bottom = 8.dp))
                        smartPanel(Modifier.align(Alignment.TopStart).padding(8.dp))
                    }
                    Column(
                        Modifier.fillMaxHeight().width(120.dp).padding(vertical = 18.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { flipButton(); modes(); shutter(); thumb() }
                }
            }
        }
    }
}

// ============================================================================ pieces

/** Live scene recognition, like a scene optimiser: what the camera sees and the best way to shoot it. */
@Composable
private fun SceneBadge(scene: Scene, optimised: Boolean, onOptimise: () -> Unit) {
    Column(Modifier.widthIn(max = 260.dp).glass(RoundedCornerShape(18.dp)).padding(horizontal = 10.dp, vertical = 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(26.dp).clip(CircleShape).background(Palette.Accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) { LucideIcon(scene.icon, null, size = 15.dp, tint = Palette.Accent) }
            Spacer(Modifier.width(8.dp))
            Text(scene.name, style = MaterialTheme.typography.labelLarge, color = Palette.Text)
            Spacer(Modifier.width(10.dp))
            if (optimised) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LucideIcon(Ic.Check, null, size = 13.dp, tint = Palette.Accent)
                    Spacer(Modifier.width(3.dp))
                    Text("Optimised", style = MaterialTheme.typography.labelSmall, color = Palette.Accent)
                }
            } else {
                Text(
                    "Optimise",
                    Modifier.clip(RoundedCornerShape(50)).background(Palette.Accent).pressable(onOptimise)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Palette.Ink,
                )
            }
        }
        Text(
            scene.hint,
            Modifier.padding(top = 3.dp, start = 34.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal),
            color = Palette.TextDim,
        )
    }
}

@Composable
private fun TipChip(tip: Tip, onAction: () -> Unit) {
    Row(
        Modifier.glass(RoundedCornerShape(50)).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LucideIcon(tip.icon, null, size = 16.dp, tint = Palette.Accent)
        Spacer(Modifier.width(8.dp))
        Text(tip.text, style = MaterialTheme.typography.labelMedium, color = Palette.Text)
        Spacer(Modifier.width(8.dp))
        if (tip.actionLabel != null) {
            Text(
                tip.actionLabel,
                Modifier.clip(RoundedCornerShape(50)).background(Palette.Accent).pressable(onAction)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Palette.Ink,
            )
        } else Spacer(Modifier.width(6.dp))
    }
}

@Composable
private fun ProgressBadge(progress: Int, modifier: Modifier) {
    Column(
        modifier.glass(RoundedCornerShape(24.dp)).padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            progress = { progress.coerceIn(0, 100) / 100f },
            modifier = Modifier.size(34.dp), color = Palette.Accent, strokeWidth = 3.dp,
            trackColor = Color.White.copy(alpha = 0.15f),
        )
        Spacer(Modifier.height(8.dp))
        Text(if (progress < 50) "Hold still" else "Developing", style = MaterialTheme.typography.labelLarge, color = Palette.Text)
    }
}

@Composable
private fun ModeSelector(modes: List<CameraMode>, selected: CameraMode, onSelect: (CameraMode) -> Unit) {
    if (modes.size < 2) return
    // A carousel that keeps the selected mode in the middle, so every mode can be reached and the
    // current one is always where your eye expects it.
    val scroll = rememberScrollState()
    val centres = remember { mutableStateMapOf<CameraMode, Pair<Int, Int>>() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val viewport = constraints.maxWidth
        // Half the bar of padding on each side lets the first and last modes reach the middle too. Item
        // positions are measured inside that padding, so centring item x means scrolling to x + w / 2.
        LaunchedEffect(selected, centres[selected], viewport) {
            val (x, w) = centres[selected] ?: return@LaunchedEffect
            scroll.animateScrollTo((x + w / 2).coerceAtLeast(0))
        }
        val side = with(LocalDensity.current) { (viewport / 2).toDp() }
    Row(
        Modifier.horizontalScroll(scroll).padding(horizontal = side),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        modes.forEach { m ->
            val sel = m == selected
            Column(
                Modifier
                    .onGloballyPositioned { c -> centres[m] = c.positionInParent().x.toInt() to c.size.width }
                    .clip(RoundedCornerShape(50)).pressable({ onSelect(m) }).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    m.label,
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold),
                    color = if (sel) Palette.Accent else Palette.Text.copy(alpha = 0.7f),
                )
                Spacer(Modifier.height(4.dp))
                Box(Modifier.size(4.dp).clip(CircleShape).background(if (sel) Palette.Accent else Color.Transparent))
            }
        }
    }
    }
}

/** Reads a saved enum by name, falling back when it's missing or no longer exists. */
private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
    name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: fallback

/**
 * Lens buttons built from the phone's real lenses. Drag sideways across them for a continuous
 * zoom ruler that runs all the way to this phone's maximum.
 */
@Composable
private fun LensDial(
    stops: List<ZoomStop>, active: ZoomStop?, shownZoom: Float, zoom: Float, minZoom: Float, maxZoom: Float,
    onSelect: (ZoomStop) -> Unit, onZoom: (Float) -> Unit,
) {
    if (stops.isEmpty()) return
    // Read inside the long-lived drag handler, so it must always see the latest values.
    val zoomNow by rememberUpdatedState(zoom)
    val onZoomNow by rememberUpdatedState(onZoom)
    var showLabel by remember { mutableStateOf(false) }
    var ruler by remember { mutableStateOf(false) }
    var dragKey by remember { mutableIntStateOf(0) }
    val current = remember { mutableFloatStateOf(zoom) }
    LaunchedEffect(active?.label) { if (active != null) { showLabel = true; delay(2200); showLabel = false } }
    LaunchedEffect(dragKey) { if (ruler) { delay(1600); ruler = false } }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(ruler, enter = fadeIn(), exit = fadeOut()) {
            ZoomRuler(zoom, minZoom, maxZoom, stops)
        }
        AnimatedVisibility(!ruler && showLabel && active?.lens != null, enter = fadeIn(), exit = fadeOut()) {
            val l = active?.lens
            val crop = l != null && active.ratio > 1.05f && l.zoomRatio != null && active.ratio / l.zoomRatio > 1.4f
            Text(
                if (l == null) "" else if (crop) "${l.kind.label} · ${(l.eqFocalMm * active.ratio / (l.zoomRatio ?: 1f)).roundToInt()} mm crop"
                else l.description,
                Modifier.padding(bottom = 8.dp).glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall,
                color = Palette.Text,
            )
        }
        Box(
            Modifier.pointerInput(minZoom, maxZoom) {
                detectHorizontalDragGestures(
                    onDragStart = { current.floatValue = zoomNow; ruler = true },
                    onDragEnd = { dragKey++ },
                    onDragCancel = { dragKey++ },
                ) { ch, dx ->
                    ch.consume()
                    current.floatValue = (current.floatValue * exp(-dx * 0.0045f)).coerceIn(minZoom, maxZoom)
                    onZoomNow(current.floatValue)
                    dragKey++
                }
            }
        ) {
            GlassPill {
                stops.forEach { s ->
                    val selected = s == active
                    val label = if (selected && abs(shownZoom - s.ratio) > 0.05f) LensCatalog.fmt(shownZoom) else s.label
                    Box(
                        Modifier
                            .size(if (selected) 40.dp else 34.dp)
                            .clip(CircleShape)
                            .background(if (selected) Color.Black.copy(alpha = 0.35f) else Color.Transparent)
                            .pressable({ onSelect(s) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label + if (selected) "×" else "",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = if (selected) 12.sp else 11.sp),
                            color = if (selected) Palette.Accent else Palette.Text,
                        )
                    }
                }
            }
        }
    }
}

/** Logarithmic zoom ruler from this phone's minimum to its maximum, lens positions marked. */
@Composable
private fun ZoomRuler(zoom: Float, minZoom: Float, maxZoom: Float, stops: List<ZoomStop>) {
    Column(
        Modifier.padding(bottom = 8.dp).width(300.dp).glass(RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            LensCatalog.fmt(zoom) + "×",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Palette.Accent,
        )
        val lo = ln(minZoom.coerceAtLeast(0.1f)); val hi = ln(maxZoom.coerceAtLeast(minZoom + 0.01f))
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
            fun xOf(z: Float) = ((ln(z) - lo) / (hi - lo)).coerceIn(0f, 1f) * size.width
            val cy = size.height / 2
            var z = minZoom
            while (z <= maxZoom) {
                val x = xOf(z)
                drawLine(Color.White.copy(alpha = 0.28f), Offset(x, cy - 4.dp.toPx()), Offset(x, cy + 4.dp.toPx()), 1.dp.toPx())
                z *= 1.12f
            }
            stops.forEach { s ->
                val x = xOf(s.ratio)
                drawLine(Color.White.copy(alpha = 0.85f), Offset(x, cy - 9.dp.toPx()), Offset(x, cy + 9.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
            }
            val x = xOf(zoom)
            drawLine(Palette.Accent, Offset(x, 0f), Offset(x, size.height), 2.5.dp.toPx(), StrokeCap.Round)
        }
        Row(Modifier.fillMaxWidth()) {
            Text("${LensCatalog.fmt(minZoom)}×", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
            Spacer(Modifier.weight(1f))
            Text("MAX ${LensCatalog.fmt(maxZoom)}×", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
        }
    }
}

/** Portrait aperture: f/1.4 (creamiest) to f/16 (almost everything sharp). */
@Composable
private fun ApertureDial(f: Float, onChange: (Float) -> Unit) {
    GlassPill {
        LucideIcon(Ic.Aperture, null, Modifier.padding(start = 6.dp), size = 16.dp, tint = Palette.Accent)
        apertures.forEach { a ->
            val sel = a == f
            Text(
                "${(Bokeh.strengthFor(a) * 100).roundToInt()}%",
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (sel) Color.Black.copy(alpha = 0.35f) else Color.Transparent)
                    .pressable({ onChange(a) })
                    .padding(horizontal = 7.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = if (sel) Palette.Accent else Palette.Text,
            )
        }
    }
}

@Composable
private fun MacroBar(
    focus: Float?, distanceCm: Float?, peaking: Boolean, peakingAvailable: Boolean,
    onFocus: (Float) -> Unit, onAuto: () -> Unit, onPeaking: () -> Unit,
) {
    Row(
        Modifier.padding(horizontal = 12.dp).glass(RoundedCornerShape(50)).padding(start = 6.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (focus == null) "AF" else "MF",
            Modifier.clip(RoundedCornerShape(50))
                .background(if (focus == null) Palette.Accent else Color.White.copy(alpha = 0.12f))
                .pressable(onAuto).padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (focus == null) Palette.Ink else Palette.Text,
        )
        Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            ValueSlider(value = focus ?: 0.5f, onValueChange = onFocus, onValueChangeFinished = {}, bipolar = false)
        }
        Text(
            distanceCm?.let { if (it >= 100f) "∞" else "${it.roundToInt()} cm" } ?: "Auto",
            Modifier.width(44.dp), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim,
        )
        if (peakingAvailable) {
            Box(Modifier.size(32.dp).clip(CircleShape).pressable(onPeaking), contentAlignment = Alignment.Center) {
                LucideIcon(Ic.ScanEye, "Focus peaking", size = 18.dp, tint = if (peaking) Palette.Accent else Palette.TextDim)
            }
        }
    }
}

@Composable
private fun SmartPanel(
    autoScene: Boolean, onAutoScene: () -> Unit,
    tips: Boolean, onTips: () -> Unit,
    optimizer: Boolean, onOptimizer: () -> Unit,
    bestShot: Boolean, onBestShot: () -> Unit,
    palm: Boolean, onPalm: () -> Unit,
    grid: GridStyle,
    crispness: Int, onCrispness: (Int) -> Unit,
) {
    Column(Modifier.width(260.dp).glass(RoundedCornerShape(22.dp), tint = Color.White.copy(alpha = 0.14f)).padding(8.dp)) {
        SmartRow(Ic.Wand, "Scene enhance", "Auto light & colour on every shot", autoScene, onAutoScene)
        SmartRow(Ic.Aperture, "Scene optimiser", "Recognises the scene and picks the look", optimizer, onOptimizer)
        SmartRow(Ic.Sparkles, "Smart tips", "Lighting, framing and lens advice", tips, onTips)
        SmartRow(Ic.ScanFace, "Best shot", "Shoots when steady, level and smiling", bestShot, onBestShot)
        SmartRow(Ic.Hand, "Palm capture", "Show ✋ or ✌ for a 3 s timer", palm, onPalm)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Sharpness", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Palette.Text)
            listOf("Soft", "Natural", "Crisp").forEachIndexed { i, label ->
                val sel = i == crispness
                Text(
                    label,
                    Modifier.padding(start = 4.dp).clip(RoundedCornerShape(50))
                        .background(if (sel) Palette.Accent else Color.White.copy(alpha = 0.08f))
                        .pressable({ onCrispness(i) })
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sel) Palette.Ink else Palette.TextDim,
                )
            }
        }
        Text(
            "Grid: ${grid.label} — tap the grid button to cycle Thirds / Golden / Spiral",
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
        )
    }
}

@Composable
private fun SmartRow(icon: Int, title: String, subtitle: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).pressable(onClick).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(if (on) Palette.Accent else Color.White.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) { LucideIcon(icon, null, size = 16.dp, tint = if (on) Palette.Ink else Palette.Text) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = Palette.Text)
            Text(subtitle, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal), color = Palette.TextDim)
        }
    }
}

@Composable
private fun CameraToolbar(
    vertical: Boolean,
    flashMode: Int, hasFlash: Boolean, onFlash: () -> Unit,
    timer: Int, onTimer: () -> Unit,
    grid: GridStyle, onGrid: () -> Unit,
    aspect: CameraAspect, onAspect: () -> Unit,
    smartActive: Boolean, onSmart: () -> Unit,
    ultraHdr: Boolean = false,
    showAspect: Boolean = true,
    hiResLabel: String? = null, hiResOn: Boolean = false, onHiRes: () -> Unit = {},
) {
    val items: @Composable () -> Unit = {
        ToolButton(
            icon = if (flashMode == ImageCapture.FLASH_MODE_OFF || !hasFlash) Ic.ZapOff else Ic.Zap,
            label = when { !hasFlash -> null; flashMode == ImageCapture.FLASH_MODE_AUTO -> "A"; else -> null },
            active = hasFlash && flashMode == ImageCapture.FLASH_MODE_ON,
            enabled = hasFlash, desc = "Flash", onClick = onFlash,
        )
        ToolButton(
            icon = if (timer == 0) Ic.TimerOff else Ic.Timer,
            label = if (timer == 0) null else "${timer}s",
            active = timer > 0, desc = "Timer", onClick = onTimer,
        )
        ToolButton(
            if (grid == GridStyle.Spiral) Ic.Spline else Ic.Grid,
            if (grid == GridStyle.Golden) "φ" else null,
            active = grid != GridStyle.Off, desc = "Grid", onClick = onGrid,
        )
        if (showAspect) Box(
            Modifier.height(36.dp).widthIn(min = 44.dp).clip(RoundedCornerShape(50)).pressable(onAspect).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                aspect.label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (aspect == CameraAspect.Classic) Palette.Text else Palette.Accent,
            )
        }
        if (hiResLabel != null) {
            Box(
                Modifier.height(36.dp).widthIn(min = 44.dp).clip(RoundedCornerShape(50)).pressable(onHiRes).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (hiResOn) hiResLabel else "12 MP",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hiResOn) Palette.Accent else Palette.Text,
                )
            }
        }
        ToolButton(Ic.Sparkles, null, active = smartActive, desc = "Smart features", onClick = onSmart)
        if (ultraHdr) {
            Text(
                "HDR", Modifier.padding(horizontal = 6.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 10.sp),
                color = Palette.Accent,
            )
        }
    }
    if (vertical) {
        Column(
            Modifier.glass(RoundedCornerShape(50)).padding(vertical = 6.dp, horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { items() }
    } else GlassPill { items() }
}

@Composable
private fun ToolButton(icon: Int, label: String?, active: Boolean, desc: String, onClick: () -> Unit, enabled: Boolean = true) {
    val tint = when { !enabled -> Palette.TextFaint; active -> Palette.Accent; else -> Palette.Text }
    Box(Modifier.size(36.dp).clip(CircleShape).pressable(onClick, enabled = enabled), contentAlignment = Alignment.Center) {
        LucideIcon(icon, desc, size = 19.dp, tint = tint)
        if (label != null) {
            Text(
                label, Modifier.align(Alignment.BottomEnd).offset(x = 2.dp, y = 1.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp), color = tint,
            )
        }
    }
}

@Composable
private fun ShutterButton(enabled: Boolean, armed: Boolean, night: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.86f else 1f, spring(0.5f, 800f), label = "shutter")
    val ring = if (armed) Palette.Accent else Color.White
    val fill = if (night) Color(0xFFFFD9B0) else Color.White
    Box(
        Modifier
            .size(80.dp)
            .border(4.dp, ring.copy(alpha = if (enabled) 0.95f else 0.4f), CircleShape)
            .padding(7.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(fill.copy(alpha = if (enabled) 1f else 0.4f))
            .pointerInput(enabled) {
                detectTapGestures(
                    onPress = {
                        val press = PressInteraction.Press(it)
                        source.emit(press)
                        val released = tryAwaitRelease()
                        source.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    },
                    onTap = { if (enabled) onClick() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (night) LucideIcon(Ic.Moon, null, size = 22.dp, tint = Palette.Ink)
    }
}

@Composable
private fun Thumbnail(bitmap: Bitmap?, busy: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).glass(RoundedCornerShape(16.dp)).pressable(onClick), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap.asImageBitmap(), "Last photo",
                Modifier.fillMaxSize().padding(3.dp).clip(RoundedCornerShape(13.dp)),
                contentScale = ContentScale.Crop,
            )
        } else LucideIcon(Ic.Images, "Open gallery", size = 22.dp)
        if (busy) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            CircularProgressIndicator(Modifier.size(24.dp), color = Palette.Accent, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun LookStrip(
    selected: String?, onSelect: (String) -> Unit,
    luts: List<com.emaginator.app.imaging.LutEntry> = emptyList(), selectedLut: String? = null, onSelectLut: (String) -> Unit = {},
) {
    val state = rememberLazyListState()
    LazyRow(
        Modifier.glass(RoundedCornerShape(50)),
        state = state,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(Looks.camera, key = { it.id }) { look ->
            val isSel = look.id == selected
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (isSel) Color.Black.copy(alpha = 0.35f) else Color.Transparent)
                    .pressable({ onSelect(look.id) })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (look.id in Looks.film) {
                    LucideIcon(Ic.Film, null, size = 12.dp, tint = if (isSel) Palette.Accent else Palette.TextDim)
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    look.name.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.4.sp),
                    color = if (isSel) Palette.Accent else Palette.Text.copy(alpha = 0.85f),
                )
            }
        }
        // LUTs follow the looks, marked with a small "LUT" tag.
        items(luts, key = { "lut:" + it.id }) { e ->
            val isSel = e.id == selectedLut
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (isSel) Color.Black.copy(alpha = 0.35f) else Color.Transparent)
                    .pressable({ onSelectLut(e.id) })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "LUT",
                    Modifier.clip(RoundedCornerShape(4.dp)).background(Palette.Accent.copy(alpha = if (isSel) 0.9f else 0.35f))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.Bold),
                    color = Palette.Ink,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    e.name.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.4.sp),
                    color = if (isSel) Palette.Accent else Palette.Text.copy(alpha = 0.85f),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Framing overlay: aspect mask, composition grid (thirds, golden ratio, golden spiral),
 * a horizon level, face brackets and a composition target for the main subject.
 */
@Composable
private fun FrameOverlay(
    aspect: CameraAspect, grid: GridStyle, roll: () -> Float, faces: List<SeenFace>, showTarget: Boolean, modifier: Modifier,
) {
    val dim by animateFloatAsState(if (aspect == CameraAspect.Classic) 0f else 1f, tween(250), label = "dim")
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val target = aspect.ratioFor(w, h)
        val cur = w / h
        val frame = if (aspect == CameraAspect.Classic || abs(cur - target) < 0.01f) Rect(0f, 0f, w, h)
        else if (cur > target) { val nw = h * target; Rect((w - nw) / 2, 0f, (w + nw) / 2, h) }
        else { val nh = w / target; Rect(0f, (h - nh) / 2, w, (h + nh) / 2) }

        if (dim > 0f) {
            val shade = Color.Black.copy(alpha = 0.62f * dim)
            drawRect(shade, Offset.Zero, androidx.compose.ui.geometry.Size(w, frame.top))
            drawRect(shade, Offset(0f, frame.bottom), androidx.compose.ui.geometry.Size(w, h - frame.bottom))
            drawRect(shade, Offset(0f, frame.top), androidx.compose.ui.geometry.Size(frame.left, frame.height))
            drawRect(shade, Offset(frame.right, frame.top), androidx.compose.ui.geometry.Size(w - frame.right, frame.height))
            drawRect(Color.White.copy(alpha = 0.35f * dim), frame.topLeft, frame.size, style = Stroke(1.dp.toPx()))
        }

        val gc = Color.White.copy(alpha = 0.28f)
        val sw = 0.8.dp.toPx()
        val fractions = when (grid) {
            GridStyle.Thirds -> listOf(1f / 3f, 2f / 3f)
            GridStyle.Golden -> listOf(0.382f, 0.618f)
            else -> emptyList()
        }
        fractions.forEach { f ->
            val x = frame.left + frame.width * f; val y = frame.top + frame.height * f
            drawLine(gc, Offset(x, frame.top), Offset(x, frame.bottom), sw)
            drawLine(gc, Offset(frame.left, y), Offset(frame.right, y), sw)
        }
        if (grid == GridStyle.Spiral) {
            // Golden (logarithmic) spiral converging on the lower-right golden point.
            val c = Offset(frame.left + frame.width * 0.618f, frame.top + frame.height * 0.618f)
            val b = (ln(1.618) / (Math.PI / 2)).toFloat()
            val rMax = hypot(frame.width, frame.height) * 0.62f
            val path = Path()
            var first = true
            var t = 0f
            while (t > -6f * Math.PI.toFloat()) {
                val r = rMax * exp(b * t)
                val a = t + Math.PI.toFloat()
                val p = Offset(c.x + r * cos(a) * 0.8f, c.y + r * sin(a))
                if (first) { path.moveTo(p.x, p.y); first = false } else path.lineTo(p.x, p.y)
                t -= 0.05f
            }
            drawPath(path, gc, style = Stroke(1.dp.toPx()))
        }

        // Horizon level: fixed ticks + a line that tilts with the phone; turns orange when level.
        if (grid != GridStyle.Off) {
            // Read here, in the draw phase: tilt changes many times a second and should only redraw this
            // line, not recompose the viewfinder.
            val roll = roll()
            val level = abs(roll) < 1f
            val col = if (level) Palette.Accent else Color.White.copy(alpha = 0.75f)
            val cx = frame.center.x; val cy = frame.center.y
            val half = frame.width * 0.12f
            drawLine(col, Offset(cx - half - 26.dp.toPx(), cy), Offset(cx - half - 10.dp.toPx(), cy), 1.5.dp.toPx(), StrokeCap.Round)
            drawLine(col, Offset(cx + half + 10.dp.toPx(), cy), Offset(cx + half + 26.dp.toPx(), cy), 1.5.dp.toPx(), StrokeCap.Round)
            rotate(if (level) 0f else -roll.coerceIn(-30f, 30f), Offset(cx, cy)) {
                drawLine(col, Offset(cx - half, cy), Offset(cx + half, cy), 1.5.dp.toPx(), StrokeCap.Round)
            }
        }

        // Face brackets (orange when smiling) + composition target for a single subject.
        faces.forEach { f ->
            val r = Rect(f.box.left * w, f.box.top * h, f.box.right * w, f.box.bottom * h)
            val happy = (f.smiling ?: 0f) > 0.55f
            val col = if (happy) Palette.Accent else Color.White.copy(alpha = 0.8f)
            val l = r.width * 0.22f
            val s = 1.5.dp.toPx()
            drawLine(col, r.topLeft, Offset(r.left + l, r.top), s); drawLine(col, r.topLeft, Offset(r.left, r.top + l), s)
            drawLine(col, r.topRight, Offset(r.right - l, r.top), s); drawLine(col, r.topRight, Offset(r.right, r.top + l), s)
            drawLine(col, r.bottomLeft, Offset(r.left + l, r.bottom), s); drawLine(col, r.bottomLeft, Offset(r.left, r.bottom - l), s)
            drawLine(col, r.bottomRight, Offset(r.right - l, r.bottom), s); drawLine(col, r.bottomRight, Offset(r.right, r.bottom - l), s)
        }
        if (showTarget && faces.size == 1) {
            val f = faces[0]
            val fc = Offset((f.box.left + f.box.right) / 2 * w, (f.box.top + f.box.bottom) / 2 * h)
            val pts = if (grid == GridStyle.Golden || grid == GridStyle.Spiral) listOf(0.382f, 0.618f) else listOf(1f / 3f, 2f / 3f)
            val candidates = pts.flatMap { x -> pts.map { y -> Offset(frame.left + frame.width * x, frame.top + frame.height * y) } }
            val best = candidates.minBy { (it - fc).getDistance() }
            if ((best - fc).getDistance() > frame.width * 0.08f) {
                drawCircle(Palette.Accent, 10.dp.toPx(), best, style = Stroke(1.5.dp.toPx()))
                drawLine(
                    Palette.Accent.copy(alpha = 0.8f), fc, best, 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)),
                )
            } else drawCircle(Palette.Accent, 10.dp.toPx(), best)
        }
    }
}

@Composable
private fun FocusRing(at: Offset, ev: Float) {
    val density = LocalDensity.current
    val sizePx = with(density) { 76.dp.toPx() }
    val anim = remember(at) { Animatable(1.35f) }
    LaunchedEffect(at) { anim.animateTo(1f, spring(0.55f, 500f)) }
    Box(
        Modifier
            .offset { IntOffset((at.x - sizePx / 2).roundToInt(), (at.y - sizePx / 2).roundToInt()) }
            .size(76.dp)
            .graphicsLayer { scaleX = anim.value; scaleY = anim.value }
            .border(1.5.dp, Palette.Accent, RoundedCornerShape(10.dp)),
    ) {
        Row(Modifier.align(Alignment.CenterEnd).offset(x = 34.dp), verticalAlignment = Alignment.CenterVertically) {
            LucideIcon(Ic.Sun, "Exposure", size = 18.dp, tint = Palette.Accent)
            if (abs(ev) > 0.05f) {
                Text(
                    (if (ev > 0) "+" else "") + String.format(java.util.Locale.US, "%.1f", ev),
                    Modifier.padding(start = 3.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Accent,
                )
            }
        }
    }
}

@Composable
private fun PermissionGate(asked: Boolean, onClose: () -> Unit, onAllow: () -> Unit) {
    val haze = rememberHazeState()
    Box(Modifier.fillMaxSize()) {
        com.emaginator.app.ui.home.AuroraBackground(Modifier.fillMaxSize().hazeSource(haze))
        CompositionLocalProvider(LocalHazeState provides haze) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) {
                GlassIconButton(Ic.Close, "Close", onClose, Modifier.align(Alignment.TopStart))
                Column(
                    Modifier.align(Alignment.Center).widthIn(max = 420.dp).glass(RoundedCornerShape(28.dp)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LucideIcon(Ic.Camera, null, size = 36.dp, tint = Palette.Accent)
                    Spacer(Modifier.height(14.dp))
                    Text("Camera access", style = MaterialTheme.typography.titleLarge, color = Palette.Text)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Emaginator needs the camera to take photos. Nothing leaves your phone.",
                        style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(
                        if (asked) "Open settings" else "Allow camera",
                        Modifier.clip(RoundedCornerShape(50)).background(Palette.Accent).pressable(onAllow)
                            .padding(horizontal = 22.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.labelLarge, color = Palette.Ink,
                    )
                }
            }
        }
    }
}
