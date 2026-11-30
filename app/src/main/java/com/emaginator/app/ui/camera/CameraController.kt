package com.emaginator.app.ui.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import android.hardware.camera2.CameraMetadata
import kotlinx.coroutines.guava.await
import androidx.camera.core.AspectRatio
import androidx.camera.core.MirrorMode
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine

enum class CameraMode(val label: String) { Macro("MACRO"), Photo("PHOTO"), Video("VIDEO"), Night("NIGHT"), Portrait("PORTRAIT"), Pro("PRO") }

/** Raw capture handed to the developing pipeline. */
class RawCapture(
    val jpeg: ByteArray?,
    val fallback: android.graphics.Bitmap?,
    val rotationDegrees: Int,
)

/**
 * Owns the CameraX session: which physical lens / mode is bound, zoom, focus, the analysis stream
 * that feeds the scene assistant, single and burst capture. State is Compose-observable.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    /** The mode to open in (the one used last time). */
    startMode: CameraMode = CameraMode.Photo,
) {
    var mode by mutableStateOf(startMode); private set
    var front by mutableStateOf(false); private set
    var camera by mutableStateOf<Camera?>(null); private set
    var lensSet by mutableStateOf(LensSet.Empty); private set
    var availableModes by mutableStateOf(listOf(CameraMode.Photo)); private set
    var hasFront by mutableStateOf(true); private set
    var hasFlash by mutableStateOf(false); private set
    var ultraHdr by mutableStateOf(false); private set
    var zoom by mutableFloatStateOf(1f); private set
    var minZoom by mutableFloatStateOf(1f); private set
    var maxZoom by mutableFloatStateOf(1f); private set
    /** 0 = infinity … 1 = closest focus; null = autofocus. */
    var manualFocus by mutableStateOf<Float?>(null); private set
    var focusDistanceCm by mutableStateOf<Float?>(null); private set
    var macroSuggested by mutableStateOf(false); private set
    /** Capture/develop progress 0..100 while a multi-frame shot is running. */
    var processing by mutableStateOf<Int?>(null)
    var focusSettled by mutableStateOf(false); private set
    var boundDirectId by mutableStateOf<String?>(null); private set

    private var provider: ProcessCameraProvider? = null
    private val main = Handler(Looper.getMainLooper())
    private var surfaceProvider: Preview.SurfaceProvider? = null
    private var boundMinFocusDiopter = 0f
    private var manualFocusDiopters: Float? = null
    private var focusCalibrated = false
    private var mainMfdDiopter = 0f
    private var closeFrames = 0
    private var farFrames = 0
    private var zoomObserved: Pair<CameraInfo, Observer<ZoomState>>? = null
    private var targetRotation = Surface.ROTATION_0

    var imageCapture: ImageCapture = buildCapture(false, CameraMode.Photo, false); private set
    var zeroLag by mutableStateOf(false); private set
    /** Bind the infrared/mono sensor (X-Ray) when the phone has one. */
    var infrared by mutableStateOf(false); private set
    private var preview: Preview = buildPreview(CameraMode.Photo)
    /**
     * Night lets auto-exposure use longer shutter times: the advertised frame-rate range with the lowest
     * floor (e.g. 7–30 or 10–30). Null when the camera offers nothing below its normal range; asking for
     * an unsupported range makes some phones reject the whole session.
     */
    private var nightFpsRange: Range<Int>? = null

    private fun pickNightFps(info: CameraInfo?): Range<Int>? {
        val ranges = info?.let { runCatching {
            Camera2CameraInfo.from(it).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        }.getOrNull() } ?: return null
        return ranges.filter { it.upper >= 24 && it.lower < 15 }.minWithOrNull(compareBy({ it.lower }, { -it.upper }))
    }

    private fun buildPreview(m: CameraMode, ratio: Int = AspectRatio.RATIO_4_3) = Preview.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy(ratio, AspectRatioStrategy.FALLBACK_RULE_AUTO)).build()
        )
        .also { b ->
            val ext = Camera2Interop.Extender(b).setSessionCaptureCallback(focusWatcher())
            val fps = nightFpsRange
            if (m == CameraMode.Night && fps != null) ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
        }
        .build()

    /** How quickly the shot is taken after the press. */
    enum class Timing { ZeroLag, Fast, Quality }

    /** One way of configuring capture; some phones advertise combinations they then refuse to shoot. */
    internal data class Setup(val ultra: Boolean, val timing: Timing) {
        val key get() = "${if (ultra) "uhdr" else "jpeg"}_$timing"
    }

    private val prefs = context.getSharedPreferences("emg_camera", Context.MODE_PRIVATE)
    private var boundSetup: Setup? = null
    private var boundCameraId: String? = null
    private fun badKey(cameraId: String?, s: Setup) = "bad_${cameraId}_${s.key}"

    /**
     * Zero shutter lag keeps the frame you saw when you pressed, even if the phone moves right after.
     * Fast is the next best thing; Quality waits for the camera's slowest, most careful frame.
     */
    private fun buildCapture(ultra: Boolean, m: CameraMode, zsl: Boolean, timing: Timing = if (zsl) Timing.ZeroLag else Timing.Quality) = ImageCapture.Builder()
        .setCaptureMode(
            when {
                m == CameraMode.Night -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                timing == Timing.ZeroLag -> ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
                timing == Timing.Fast -> ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                else -> ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            }
        )
        .setJpegQuality(100)
        .setTargetRotation(targetRotation)
        .setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(4080, 3060), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
        )
        .also { b ->
            val ext = Camera2Interop.Extender(b)
            if (m == CameraMode.Night) {
                nightFpsRange?.let { ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            } else {
                // Ask the ISP for its best (slowest) detail and noise processing on the still.
                ext.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                ext.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
                )
            }
        }
        .apply { if (ultra) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
        .build()

    // ------------------------------------------------------------------ Pro: manual exposure, white balance, focus

    /** What this camera lets apps set by hand. */
    data class ProCaps(
        val iso: Range<Int>?,
        val exposureNs: Range<Long>?,
        val awbModes: List<Int>,
        val kelvin: Range<Int>?,
    ) {
        val manualExposure get() = iso != null && exposureNs != null
    }

    enum class WhiteBalance(val label: String, val awbMode: Int) {
        Auto("Auto", CaptureRequest.CONTROL_AWB_MODE_AUTO),
        Daylight("Daylight", CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT),
        Cloudy("Cloudy", CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
        Shade("Shade", CaptureRequest.CONTROL_AWB_MODE_SHADE),
        Tungsten("Tungsten", CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT),
        Fluorescent("Fluorescent", CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT),
    }

    var proCaps by mutableStateOf(ProCaps(null, null, emptyList(), null)); private set
    /** Manual ISO, or null for auto. */
    var proIso by mutableStateOf<Int?>(null); private set
    /** Manual shutter time in nanoseconds, or null for auto. */
    var proShutterNs by mutableStateOf<Long?>(null); private set
    var proWb by mutableStateOf(WhiteBalance.Auto); private set
    /** Manual colour temperature (needs Android 16 and a camera that supports it), or null. */
    var proKelvin by mutableStateOf<Int?>(null); private set

    /** What auto-exposure is doing right now, for the readout (and the starting point for manual). */
    var liveIso by mutableStateOf<Int?>(null); private set
    var liveExposureNs by mutableStateOf<Long?>(null); private set
    private var liveFrame = 0

    /** ISO stops (1/3 EV) this camera can do. */
    val isoStops: List<Int>
        get() {
            val r = proCaps.iso ?: return emptyList()
            return ISO_STOPS.filter { it in r.lower..r.upper }
        }

    /** Shutter stops (1/3 EV) this camera can do, longest last, capped at 30 s. */
    val shutterStops: List<Long>
        get() {
            val r = proCaps.exposureNs ?: return emptyList()
            return SHUTTER_STOPS.filter { it in r.lower..minOf(r.upper, 30_000_000_000L) }
        }

    val wbOptions: List<WhiteBalance>
        get() = WhiteBalance.entries.filter { it == WhiteBalance.Auto || it.awbMode in proCaps.awbModes }

    private fun readProCaps(info: CameraInfo?) {
        fun <T> ch(key: CameraCharacteristics.Key<T>): T? = info?.let { runCatching { Camera2CameraInfo.from(it).getCameraCharacteristic(key) }.getOrNull() }
        val caps = ch(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
        val manual = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        val kelvin = if (Build.VERSION.SDK_INT >= 36) {
            val modes = ch(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_MODES)?.toList().orEmpty()
            if (CameraMetadata.COLOR_CORRECTION_MODE_CCT in modes) ch(CameraCharacteristics.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE) else null
        } else null
        proCaps = ProCaps(
            iso = if (manual) ch(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) else null,
            exposureNs = if (manual) ch(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null,
            awbModes = ch(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty(),
            kelvin = kelvin,
        )
        // A new camera starts in auto; values from another lens may not even be valid here.
        proIso = null; proShutterNs = null; proWb = WhiteBalance.Auto; proKelvin = null
    }

    fun pickIso(iso: Int?) { proIso = iso; applyRequestOptions() }
    fun pickShutter(ns: Long?) { proShutterNs = ns; applyRequestOptions() }
    fun pickWhiteBalance(wb: WhiteBalance) { proWb = wb; proKelvin = null; applyRequestOptions() }
    fun pickKelvin(k: Int?) { proKelvin = k; applyRequestOptions() }

    /** Back to full auto (leaving Pro, or the "A" button). */
    fun resetPro() {
        proIso = null; proShutterNs = null; proWb = WhiteBalance.Auto; proKelvin = null
        applyRequestOptions()
    }

    val manualExposureActive get() = proIso != null || proShutterNs != null

    /**
     * Sends every manual setting in one go: Camera2 replaces the whole set on each call, so manual focus,
     * exposure and white balance must always be sent together.
     */
    private fun applyRequestOptions() {
        val cam = camera ?: return
        if (vendorProcessing) return
        val b = CaptureRequestOptions.Builder()
        var any = false
        manualFocusDiopters?.let { d ->
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, d)
            any = true
        }
        if (manualExposureActive && proCaps.manualExposure) {
            // Setting one of ISO / shutter by hand switches auto-exposure off, so the other one is pinned
            // at what auto-exposure was using a moment ago: the picture doesn't jump.
            val iso = proIso ?: liveIso ?: 100
            val t = proShutterNs ?: liveExposureNs ?: 16_666_666L
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            // Long exposures need the frame to last at least as long as the exposure.
            b.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(t, 33_333_333L))
            any = true
        }
        val k = proKelvin
        if (k != null && Build.VERSION.SDK_INT >= 36 && proCaps.kelvin != null) {
            b.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_CCT)
            b.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE, k)
            any = true
        } else if (proWb != WhiteBalance.Auto) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, proWb.awbMode)
            any = true
        }
        runCatching {
            val c2 = Camera2CameraControl.from(cam.cameraControl)
            if (any) c2.setCaptureRequestOptions(b.build()) else c2.clearCaptureRequestOptions()
        }.onFailure { Log.w("EmgCam", "manual settings rejected", it) }
    }

    private companion object {
        val ISO_STOPS = listOf(25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600)
        /** 1/8000 s … 30 s in third stops, in nanoseconds. */
        val SHUTTER_STOPS: List<Long> = listOf(
            8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125,
            100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
        ).map { 1_000_000_000L / it } + listOf(0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0)
            .map { (it * 1_000_000_000L).toLong() }

        /** "1/250", "1/3", "2.5″". */
        fun shutterLabel(ns: Long): String {
            val s = ns / 1e9
            return if (s >= 0.4) (if (s % 1.0 == 0.0) "${s.toInt()}″" else "${"%.1f".format(java.util.Locale.US, s)}″")
            else "1/${(1.0 / s).let { if (it >= 10) it.roundToInt() else it.roundToInt() }}"
        }
    }

    fun shutterText(ns: Long) = shutterLabel(ns)

    // ------------------------------------------------------------------ the phone's own Night / Portrait

    private var extensions: ExtensionsManager? = null
    /** Cameras that can shoot at full sensor resolution (found once per camera session). */
    var hiResTargets by mutableStateOf<List<HiResCapture.Target>?>(null); private set
    /** Photo mode saves full-sensor pictures (slower; see [HiResCapture]). Remembered. */
    var hiRes by mutableStateOf(prefs.getBoolean("hi_res", false)); private set

    fun switchHiRes(on: Boolean) { hiRes = on; prefs.edit().putBoolean("hi_res", on).apply() }

    /** Photo mode merges a short burst into a ~24 MP picture (where full-sensor capture isn't available). Remembered. */
    var superRes by mutableStateOf(prefs.getBoolean("super_res", false)); private set

    fun switchSuperRes(on: Boolean) { superRes = on; prefs.edit().putBoolean("super_res", on).apply() }

    /** The full-sensor camera for the lens in use, or null when there isn't one (front, 2x crop, other modes). */
    fun hiResTarget(): HiResCapture.Target? {
        val ts = hiResTargets ?: return null
        if (front || mode != CameraMode.Photo) return null
        boundDirectId?.let { id -> ts.firstOrNull { it.id == id }?.let { return it } }
        val lens = activeStop()?.lens ?: return null
        // A digital crop (e.g. 2x on the main lens) isn't a real lens: full-sensor capture would undo it.
        if (lens.zoomRatio != null && kotlin.math.abs(zoom - lens.zoomRatio) > 0.15f) return null
        return ts.filter { it.eqMm != null }.minByOrNull { kotlin.math.abs(it.eqMm!! - lens.eqFocalMm) }
            ?.takeIf { kotlin.math.abs(it.eqMm!! - lens.eqFocalMm) / lens.eqFocalMm < 0.2f }
    }

    /**
     * One full-sensor photo: CameraX lets go of the camera, [HiResCapture] takes the shot, and the normal
     * session (lens and zoom) is restored afterwards. Returns the saved picture, or null on failure.
     */
    suspend fun captureHiRes(lensModel: String?, onProgress: (Int) -> Unit): android.net.Uri? {
        if (Build.VERSION.SDK_INT < 31) return null
        val t = hiResTarget() ?: return null
        val device = when (targetRotation) { Surface.ROTATION_90 -> 270; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 90; else -> 0 }
        val rot = HiResCapture.jpegRotation(context, t.id, device)
        val z = zoom
        val direct = boundDirectId
        provider?.unbindAll()
        camera = null
        return try {
            HiResCapture.capture(context, t, rot, lensModel, onProgress)
        } catch (e: Throwable) {
            Log.w("EmgHiRes", "hi-res capture failed", e)
            null
        } finally {
            rebind(direct)
            zoomTo(z)
        }
    }
    private val vendorPrefKey = "prefer_vendor"
    /** Use the phone maker's Night and Portrait processing when the phone offers it to apps. */
    var preferVendor by mutableStateOf(prefs.getBoolean(vendorPrefKey, true)); private set
    /** The bound session runs the phone's own processing for the current mode (Night or Portrait). */
    var vendorProcessing by mutableStateOf(false); private set
    /** The phone offers its own processing for the current mode, whether or not it's in use. */
    var vendorAvailable by mutableStateOf(false); private set

    suspend fun setPreferVendor(on: Boolean) {
        if (on == preferVendor || isRecording) return
        preferVendor = on
        prefs.edit().putBoolean(vendorPrefKey, on).apply()
        if (mode == CameraMode.Night || mode == CameraMode.Portrait) rebindKeepingZoom()
    }

    private fun extensionFor(m: CameraMode) = when (m) {
        CameraMode.Night -> ExtensionMode.NIGHT
        CameraMode.Portrait -> ExtensionMode.BOKEH
        else -> null
    }

    /**
     * Binds Preview + ImageCapture through the phone's extension (Night: multi-frame RAW merging done by
     * the phone's own camera software; Portrait: its depth-based blur). Extensions don't allow Camera2
     * tweaks, Ultra HDR or zero shutter lag, so the use cases are kept plain.
     */
    private fun bindExtension(p: ProcessCameraProvider, selector: CameraSelector): Camera? {
        preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
            .build().also { it.surfaceProvider = surfaceProvider }
        imageCapture = ImageCapture.Builder()
            .setJpegQuality(100)
            .setTargetRotation(targetRotation)
            .setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            )
            .build()
        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(imageCapture).build()
        return runCatching { p.bindToLifecycle(lifecycleOwner, selector, group) }
            .onFailure { Log.w("EmgCam", "extension bind failed (mode=$mode)", it) }
            .getOrNull()
            ?.also {
                ultraHdr = false; zeroLag = false; boundSetup = null
                // No focus callbacks through an extension: don't hold best-shot back waiting for one.
                focusSettled = true
                Log.i("EmgCam", "bound mode=$mode with the phone's own processing")
            }
    }

    fun setRotation(rotation: Int) {
        targetRotation = rotation
        imageCapture.targetRotation = rotation
        // A clip's orientation is fixed when recording starts; don't turn it mid-take.
        if (!isRecording) videoCapture?.targetRotation = rotation
    }

    // ------------------------------------------------------------------ video & Open Gate

    /** Open Gate: record the sensor's full 4:3 area instead of cropping it to 16:9, to reframe later. */
    var openGate by mutableStateOf(true); private set
    var videoFps by mutableIntStateOf(30); private set
    /** Electronic stabilisation crops into the frame, which defeats Open Gate, so it starts off. */
    var videoStabilize by mutableStateOf(false); private set
    var supportedFps by mutableStateOf(listOf(30)); private set
    /** What the encoder actually records (CameraX picks the closest size the phone supports). */
    var videoResolution by mutableStateOf<Size?>(null); private set
    var isRecording by mutableStateOf(false); private set
    var isPaused by mutableStateOf(false); private set
    var recordedNanos by mutableLongStateOf(0L); private set
    var torch by mutableStateOf(false); private set
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    suspend fun setOpenGate(on: Boolean) { if (on != openGate && !isRecording) { openGate = on; rebindKeepingZoom() } }
    suspend fun setVideoFps(fps: Int) { if (fps != videoFps && !isRecording) { videoFps = fps; rebindKeepingZoom() } }
    suspend fun setVideoStabilize(on: Boolean) { if (on != videoStabilize && !isRecording) { videoStabilize = on; rebindKeepingZoom() } }

    fun switchTorch(on: Boolean) {
        val cam = camera ?: return
        if (!hasFlash) return
        cam.cameraControl.enableTorch(on)
        torch = on
    }

    private suspend fun rebindKeepingZoom() {
        val z = zoom
        rebind(boundDirectId)
        zoomTo(z)
    }

    /** Frame rates worth offering: the standard ones this camera can run at. */
    private fun fpsOptions(info: CameraInfo?): List<Int> {
        val ranges = info?.supportedFrameRateRanges.orEmpty()
        val out = listOf(24, 25, 30, 48, 50, 60).filter { f -> ranges.any { it.upper == f } }
        return (out + 30).distinct().sorted()
    }

    private fun bindVideo(p: ProcessCameraProvider, selector: CameraSelector, info: CameraInfo?): Camera? {
        supportedFps = fpsOptions(info)
        if (videoFps !in supportedFps) videoFps = 30
        val ratio = if (openGate) AspectRatio.RATIO_4_3 else AspectRatio.RATIO_16_9
        preview = buildPreview(mode, ratio).also { it.surfaceProvider = surfaceProvider }
        // Highest quality the phone can encode at this shape; CameraX checks the encoder's limits.
        val qualities = QualitySelector.fromOrderedList(
            listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
        )
        // Requested settings first, then safer combinations if the phone refuses them.
        val attempts = buildList {
            add(videoFps to videoStabilize)
            if (videoStabilize) add(videoFps to false)
            if (videoFps != 30) add(30 to false)
        }
        for ((fps, stab) in attempts) {
            val recorder = Recorder.Builder().setAspectRatio(ratio).setQualitySelector(qualities).build()
            val vc = VideoCapture.Builder(recorder)
                .setTargetFrameRate(Range(fps, fps))
                .setVideoStabilizationEnabled(stab)
                .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                .setTargetRotation(targetRotation)
                .build()
            val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(vc).build()
            val cam = runCatching { p.bindToLifecycle(lifecycleOwner, selector, group) }
                .onFailure { Log.w("EmgCam", "video bind failed (fps=$fps stab=$stab openGate=$openGate)", it) }
                .getOrNull()
            if (cam != null) {
                videoCapture = vc
                videoFps = fps
                videoStabilize = stab
                videoResolution = vc.resolutionInfo?.resolution
                Log.i("EmgCam", "bound video ${videoResolution} @${fps} openGate=$openGate stab=$stab")
                return cam
            }
            p.unbindAll()
        }
        return null
    }

    /** Result of a finished take: where it was saved (null if nothing usable) and why it ended early. */
    class VideoResult(val uri: android.net.Uri?, val error: String?)

    @android.annotation.SuppressLint("MissingPermission")
    fun startRecording(withAudio: Boolean, onFinished: (VideoResult) -> Unit): Boolean {
        val vc = videoCapture ?: return false
        if (isRecording) return false
        vc.targetRotation = targetRotation
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val name = "EMG_$stamp"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) {
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_MOVIES}/Emaginator")
            } else {
                @Suppress("DEPRECATION")
                val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "Emaginator")
                dir.mkdirs()
                @Suppress("DEPRECATION")
                put(android.provider.MediaStore.MediaColumns.DATA, java.io.File(dir, "$name.mp4").absolutePath)
            }
        }
        val output = MediaStoreOutputOptions.Builder(context.contentResolver, android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
        var pending = vc.output.prepareRecording(context, output)
        if (withAudio) pending = pending.withAudioEnabled()
        recordedNanos = 0L
        isPaused = false
        recording = pending.start(androidx.core.content.ContextCompat.getMainExecutor(context)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> isRecording = true
                is VideoRecordEvent.Pause -> isPaused = true
                is VideoRecordEvent.Resume -> isPaused = false
                is VideoRecordEvent.Status -> recordedNanos = ev.recordingStats.recordedDurationNanos
                is VideoRecordEvent.Finalize -> {
                    isRecording = false; isPaused = false; recording = null
                    val uri = ev.outputResults.outputUri.takeIf { it != android.net.Uri.EMPTY }
                    val err = ev.error
                    // These end the take early but leave a playable file behind.
                    val keptAnyway = err == VideoRecordEvent.Finalize.ERROR_NONE ||
                        err == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED ||
                        err == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
                        err == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE ||
                        err == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                    val msg = when (err) {
                        VideoRecordEvent.Finalize.ERROR_NONE -> null
                        VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "Clip too short, nothing was saved"
                        VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "Storage full, the clip was cut short"
                        VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "Camera closed, the clip was cut short"
                        VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> "File size limit reached"
                        else -> "Recording failed (${ev.cause?.message ?: "error $err"})"
                    }
                    if (err != VideoRecordEvent.Finalize.ERROR_NONE) Log.w("EmgCam", "recording finalize error $err", ev.cause)
                    onFinished(VideoResult(if (keptAnyway) uri else null, msg))
                }
            }
        }
        return true
    }

    fun stopRecording() { recording?.stop() }

    fun togglePause() {
        val r = recording ?: return
        if (isPaused) r.resume() else r.pause()
    }

    // ------------------------------------------------------------------ binding

    /** True once the screen has let go of the camera: nothing may bind it again after that. */
    private var stopped = false

    suspend fun start(sp: Preview.SurfaceProvider) {
        stopped = false
        resetCaptureFallbacks()
        surfaceProvider = sp
        val p = provider ?: ProcessCameraProvider.awaitInstance(context).also { provider = it }
        hasFront = runCatching { p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
        if (extensions == null) {
            extensions = runCatching { ExtensionsManager.getInstanceAsync(context, p).await() }
                .onFailure { Log.w("EmgCam", "camera extensions unavailable", it) }
                .getOrNull()
        }
        extensions?.let { e ->
            val names = mapOf(ExtensionMode.AUTO to "AUTO", ExtensionMode.HDR to "HDR", ExtensionMode.NIGHT to "NIGHT",
                ExtensionMode.BOKEH to "BOKEH", ExtensionMode.FACE_RETOUCH to "FACE_RETOUCH")
            val back = names.filter { (m, _) -> runCatching { e.isExtensionAvailable(CameraSelector.DEFAULT_BACK_CAMERA, m) }.getOrDefault(false) }.values
            Log.i("EmgCam", "phone extensions (back camera): $back")
        }
        if (hiResTargets == null) hiResTargets = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { HiResCapture.probe(context) }
        rebind()
    }

    suspend fun setMode(m: CameraMode) {
        if (m == mode || isRecording) return
        val old = mode
        mode = m
        // Photo, Pro and (our own) Portrait use the same camera session, so switching between them needn't
        // restart the camera (no black flash, zoom kept). Night, Macro, Video and the phone's own Portrait
        // need a different session and rebind.
        fun ownSession(x: CameraMode) = when (x) {
            CameraMode.Photo, CameraMode.Pro -> true
            CameraMode.Portrait -> !(preferVendor && boundDirectId == null && extensions?.let { e ->
                runCatching { e.isExtensionAvailable(baseSelector(front), ExtensionMode.BOKEH) }.getOrDefault(false)
            } == true)
            else -> false
        }
        if (camera == null || vendorProcessing || !ownSession(old) || !ownSession(m)) rebind()
        else {
            // No rebind: still tell the UI whether the phone could do this mode itself (for the engine switch).
            vendorAvailable = m == CameraMode.Portrait && boundDirectId == null && extensions?.let { e ->
                runCatching { e.isExtensionAvailable(baseSelector(front), ExtensionMode.BOKEH) }.getOrDefault(false)
            } == true
        }
        // Manual settings belong to Pro; every other mode is automatic.
        if (old == CameraMode.Pro && m != CameraMode.Pro) { resetPro(); clearManualFocus() }
        // Portraits look best at a short-tele framing, like a classic 50 mm.
        if (boundDirectId == null && !front) {
            if (m == CameraMode.Portrait && zoom < 1.9f) zoomTo(2f)
            else if (old == CameraMode.Portrait && m == CameraMode.Photo && kotlin.math.abs(zoom - 2f) < 0.05f) zoomTo(1f)
        }
    }

    /**
     * A shot failed. Only a genuine capture failure (not the camera closing because you switched lens,
     * mode or left the screen) counts against the setup it was taken with, and only the second such
     * failure in a row marks that setup as unusable on this phone. Then rebind with the next best setup
     * (keeping zoom) and report whether a retry makes sense.
     */
    suspend fun recoverFromCaptureFailure(failure: CaptureFailure): Boolean {
        if (stopped || failure.code != ImageCapture.ERROR_CAPTURE_FAILED) return false
        val s = failure.setup ?: return false
        if (s != boundSetup || failure.cameraId != boundCameraId) return false   // already rebound since
        if (s == Setup(false, Timing.Quality)) return false
        val strikesKey = "strikes_${failure.cameraId}_${s.key}"
        val strikes = prefs.getInt(strikesKey, 0) + 1
        prefs.edit().putInt(strikesKey, strikes).apply()
        if (strikes < 2) return false
        Log.w("EmgCam", "setup ${s.key} failed twice on camera ${failure.cameraId}; falling back")
        prefs.edit().putBoolean(badKey(failure.cameraId, s), true).remove(strikesKey).apply()
        val z = zoom
        rebind(boundDirectId)
        camera?.cameraControl?.setZoomRatio(z)
        return camera != null && !stopped
    }

    /** A successful shot clears the strike count for the setup it used. */
    private fun clearStrikes(setup: Setup?, cameraId: String?) {
        if (setup == null) return
        val k = "strikes_${cameraId}_${setup.key}"
        if (prefs.contains(k)) prefs.edit().remove(k).apply()
    }

    /**
     * Forget setups marked as unusable after a system update (camera drivers change, a setup that failed
     * on the old build may work now) or when asked from settings.
     */
    fun resetCaptureFallbacks(force: Boolean = false) {
        // A system update or a new app version may fix what failed before, so both give setups another chance.
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val build = Build.FINGERPRINT + "#" + installed
        if (!force && prefs.getString("build", null) == build) return
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("bad_") || it.startsWith("strikes_") }.forEach { e.remove(it) }
        e.putString("build", build).apply()
    }

    suspend fun setInfrared(on: Boolean) {
        if (on == infrared) return
        infrared = on
        if (lensSet.infraredId != null) rebind()
    }

    suspend fun flip() {
        if (!hasFront || isRecording) return
        front = !front
        rebind()
    }

    private fun baseSelector(isFront: Boolean) =
        if (isFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

    private fun modesFor(isFront: Boolean, set: LensSet): List<CameraMode> = buildList {
        val macro = set.macroLens
        // Everyday modes in the middle, specialist ones at the ends (like most camera apps).
        add(CameraMode.Night)
        add(CameraMode.Portrait)
        add(CameraMode.Photo)
        add(CameraMode.Video)
        add(CameraMode.Pro)
        if (!isFront && macro?.minFocusCm != null && macro.minFocusCm <= 15f) add(CameraMode.Macro)
    }

    private suspend fun rebind(directId: String? = null) {
        if (stopped) return
        val p = provider ?: return
        val set = LensCatalog.discover(p, front)
        lensSet = set
        availableModes = modesFor(front, set)
        if (mode !in availableModes) mode = CameraMode.Photo
        manualFocus = null
        manualFocusDiopters = null
        focusDistanceCm = null
        macroSuggested = false
        focusSettled = false

        val macroLens = set.macroLens
        val macroDirect = if (mode == CameraMode.Macro) macroLens?.directId else null
        val wantDirect = directId ?: (if (infrared) set.infraredId else null) ?: macroDirect
        val selector = if (wantDirect != null) LensCatalog.directSelector(wantDirect) else baseSelector(front)

        // Ultra HDR (gain-map JPEG) when supported; Night merges frames itself so it uses plain JPEG.
        val info = runCatching { selector.filter(p.availableCameraInfos).firstOrNull() }.getOrNull()
        val canUltra = Build.VERSION.SDK_INT >= 34 && mode != CameraMode.Night && info != null && runCatching {
            ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
        }.getOrDefault(false)

        nightFpsRange = if (mode == CameraMode.Night) pickNightFps(info) else null
        p.unbindAll()
        videoCapture = null
        videoResolution = null
        torch = false
        val camId = info?.let { runCatching { Camera2CameraInfo.from(it).cameraId }.getOrNull() }
        info?.let { i -> runCatching {
            val map = Camera2CameraInfo.from(i).getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val normal = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            val high = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width.toLong() * it.height }?.take(3)
            Log.i("EmgCam", "camera $camId jpeg max=$normal highRes=$high")
        } }
        // The phone's own Night / Portrait processing works on the standard front or back camera only.
        val extMode = extensionFor(mode)
        val ext = extensions
        val base = baseSelector(front)
        vendorAvailable = extMode != null && wantDirect == null && ext != null &&
            runCatching { ext.isExtensionAvailable(base, extMode) }.getOrDefault(false)
        var cam: Camera? = null
        vendorProcessing = false
        if (vendorAvailable && preferVendor && ext != null && extMode != null) {
            cam = runCatching { ext.getExtensionEnabledCameraSelector(base, extMode) }.getOrNull()?.let { bindExtension(p, it) }
            vendorProcessing = cam != null
            if (cam == null) p.unbindAll()
        }
        if (cam == null) cam = if (mode == CameraMode.Video) bindVideo(p, selector, info) else bindPhoto(p, selector, info, camId, canUltra)
        if (!vendorProcessing) readProCaps(info)
        finishBind(cam, set, wantDirect, macroLens)
    }

    private fun bindPhoto(p: ProcessCameraProvider, selector: CameraSelector, info: CameraInfo?, camId: String?, canUltra: Boolean): Camera? {
        preview = buildPreview(mode).also { it.surfaceProvider = surfaceProvider }
        var cam: Camera? = null
        val canZsl = mode != CameraMode.Night && info?.isZslSupported == true
        // Best setup first, skipping any this phone has already refused to shoot with.
        val attempts = buildList {
            if (canUltra && canZsl) add(Setup(true, Timing.ZeroLag))
            // A responsive shutter matters more than the HDR gain map: zero lag without Ultra HDR comes
            // before Ultra HDR's slow "quality" capture (measured 1.5 s from press to picture on an S-series).
            if (canZsl) add(Setup(false, Timing.ZeroLag))
            if (canUltra) add(Setup(true, Timing.Quality))
            add(Setup(false, if (mode == CameraMode.Night) Timing.Fast else Timing.Quality))
        }.filter { !prefs.getBoolean(badKey(camId, it), false) }
            .ifEmpty { listOf(Setup(false, Timing.Quality)) }
        for (s in attempts) {
            imageCapture = buildCapture(s.ultra, mode, s.timing == Timing.ZeroLag, s.timing)
            val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(imageCapture).build()
            cam = runCatching { p.bindToLifecycle(lifecycleOwner, selector, group) }
                .onFailure { Log.w("EmgCam", "bind failed (${s.key}, mode=$mode)", it) }
                .getOrNull()
            if (cam != null) {
                ultraHdr = s.ultra; zeroLag = s.timing == Timing.ZeroLag
                boundSetup = s; boundCameraId = camId
                Log.i("EmgCam", "bound mode=$mode setup=${s.key} camera=$camId")
                break
            }
            p.unbindAll()
        }
        return cam
    }

    private fun finishBind(cam: Camera?, set: LensSet, wantDirect: String?, macroLens: Lens?) {
        camera = cam
        boundDirectId = wantDirect
        hasFlash = cam?.cameraInfo?.hasFlashUnit() == true
        boundMinFocusDiopter = cam?.let { runCatching {
            Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        }.getOrNull() } ?: 0f
        // Only a calibrated lens reports distances in real dioptres; otherwise a "12 cm" readout is made up.
        focusCalibrated = cam?.let { runCatching {
            Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
        }.getOrNull() } == CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED
        mainMfdDiopter = set.lenses.firstOrNull { it.kind == LensKind.Wide }?.minFocusCm?.let { 100f / it } ?: 0f
        cam?.cameraInfo?.zoomState?.value?.let { z -> zoom = z.zoomRatio; minZoom = z.minZoomRatio; maxZoom = z.maxZoomRatio }
        zoomObserved?.let { (i, o) -> i.zoomState.removeObserver(o) }
        cam?.cameraInfo?.let { i ->
            val o = Observer<ZoomState> { z -> zoom = z.zoomRatio; minZoom = z.minZoomRatio; maxZoom = z.maxZoomRatio }
            i.zoomState.observe(lifecycleOwner, o)
            zoomObserved = i to o
        }

        // Macro through the logical camera when the lens can't be opened directly.
        if (mode == CameraMode.Macro && wantDirect == null) macroLens?.zoomRatio?.let { zoomTo(it) }
    }

    fun stop() {
        stopped = true
        // Finish an ongoing take properly so it is saved, then let go of the camera.
        runCatching { recording?.stop() }
        runCatching { provider?.unbindAll() }
        camera = null
    }

    // ------------------------------------------------------------------ zoom & lenses

    /** Stops for the current mode. */
    val stops: List<ZoomStop>
        get() {
            if (mode == CameraMode.Macro) {
                val lens = lensSet.macroLens
                val base = if (boundDirectId != null) 1f else (lens?.zoomRatio ?: 1f)
                return listOf(1f, 1.5f, 2f).map { k -> ZoomStop(base * k, LensCatalog.fmt(k), lens) }
                    .filter { it.ratio <= maxZoom + 0.01f }
            }
            return lensSet.stops.filter { it.useDirectId != null || (it.ratio >= minZoom - 0.05f && it.ratio <= maxZoom + 0.01f) }
        }

    /**
     * The lens stop in use. A directly opened lens (a tele the logical camera doesn't expose) runs its
     * own zoom from 1×, so it is matched by id rather than by zoom ratio.
     */
    fun activeStop(): ZoomStop? {
        val all = stops
        val direct = boundDirectId
        if (direct != null && mode != CameraMode.Macro) all.firstOrNull { it.useDirectId == direct }?.let { return it }
        val logical = all.filter { it.useDirectId == null }.ifEmpty { all }
        return logical.lastOrNull { zoom >= it.ratio - 0.05f } ?: logical.firstOrNull()
    }

    /** Zoom as the user thinks of it (relative to the main lens), also when a lens is opened directly. */
    val displayZoom: Float
        get() {
            val direct = boundDirectId ?: return zoom
            if (mode == CameraMode.Macro) return zoom
            val stop = stops.firstOrNull { it.useDirectId == direct } ?: return zoom
            return stop.ratio * zoom
        }

    suspend fun select(stop: ZoomStop) {
        // Opening a different physical lens restarts the camera, which would end the take.
        if (isRecording && (stop.useDirectId != boundDirectId)) { zoomTo(stop.ratio); return }
        if (stop.useDirectId != null && stop.useDirectId != boundDirectId) { rebind(stop.useDirectId); return }
        if (stop.useDirectId == null && boundDirectId != null && mode != CameraMode.Macro) rebind(null)
        zoomTo(stop.ratio)
    }

    fun zoomTo(r: Float) {
        camera?.cameraControl?.setZoomRatio(r.coerceIn(minZoom, maxZoom))
    }

    // ------------------------------------------------------------------ focus & exposure

    fun focusAt(point: MeteringPoint) {
        val cam = camera ?: return
        if (manualFocus != null) clearManualFocus()
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(5, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    /** Manual focus (Macro and Pro): [v] 0 = far … 1 = the lens's closest focus. */
    fun setManualFocus(v: Float) {
        if (camera == null) return
        val mfd = boundMinFocusDiopter.takeIf { it > 0f } ?: return
        manualFocus = v
        val diopters = v.coerceIn(0f, 1f) * mfd
        manualFocusDiopters = diopters
        focusDistanceCm = if (focusCalibrated && diopters > 0.01f) 100f / diopters else null
        applyRequestOptions()
    }

    fun clearManualFocus() {
        manualFocus = null
        manualFocusDiopters = null
        focusDistanceCm = null
        applyRequestOptions()
    }

    val supportsManualFocus get() = boundMinFocusDiopter > 0f

    fun setExposure(ev: Float) {
        val cam = camera ?: return
        val es = cam.cameraInfo.exposureState
        if (!es.isExposureCompensationSupported) return
        val step = es.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val idx = (ev / step).roundToInt().coerceIn(es.exposureCompensationRange.lower, es.exposureCompensationRange.upper)
        cam.cameraControl.setExposureCompensationIndex(idx)
    }

    /** Watches focus distance (macro suggestion) and AF state (best-shot readiness). */
    private fun focusWatcher() = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val af = result.get(CaptureResult.CONTROL_AF_STATE)
            val settled = af == null || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || af == CaptureResult.CONTROL_AF_STATE_INACTIVE
            if (settled != focusSettled) main.post { focusSettled = settled }
            // What auto-exposure chose, a few times a second, for the Pro readout.
            if (++liveFrame % 8 == 0) {
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                if (iso != null || t != null) main.post { liveIso = iso; liveExposureNs = t }
            }

            if (mode != CameraMode.Photo || front || mainMfdDiopter <= 0f) return
            val fd = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: return
            if (zoom !in 0.95f..1.9f) return
            if (fd >= mainMfdDiopter * 0.9f) { closeFrames++; farFrames = 0 } else if (fd < mainMfdDiopter * 0.7f) { farFrames++; closeFrames = 0 }
            if (closeFrames == 20 && !macroSuggested && CameraMode.Macro in availableModes) main.post { macroSuggested = true }
            if (farFrames == 20 && macroSuggested) main.post { macroSuggested = false }
        }
    }

    // ------------------------------------------------------------------ capture

    private fun ImageProxy.toRaw(): RawCapture? = try {
        val fmt = format
        val isJpeg = fmt == ImageFormat.JPEG || (Build.VERSION.SDK_INT >= 34 && fmt == ImageFormat.JPEG_R)
        if (isJpeg) {
            val buf = planes[0].buffer
            RawCapture(ByteArray(buf.remaining()).also { buf.get(it) }, null, imageInfo.rotationDegrees)
        } else RawCapture(null, toBitmap(), imageInfo.rotationDegrees)
    } catch (t: Throwable) {
        Log.w("EmgCam", "read capture failed", t); null
    } finally { close() }

    /** Why a shot failed, and which setup it was taken with (the camera may have been rebound since). */
    class CaptureFailure internal constructor(val code: Int, internal val setup: Setup?, internal val cameraId: String?)

    fun capture(flashMode: Int, executor: Executor, onDone: (RawCapture?, CaptureFailure?) -> Unit) {
        val cap = imageCapture
        val setup = boundSetup
        val camId = boundCameraId
        cap.flashMode = if (hasFlash) flashMode else ImageCapture.FLASH_MODE_OFF
        val vendor = vendorProcessing
        val pressedAt = System.currentTimeMillis()
        if (vendor) main.post { processing = 0 }
        cap.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            // The phone's Night mode takes a few seconds to merge; it reports how far along it is.
            override fun onCaptureProcessProgressed(progress: Int) {
                if (vendor) main.post { processing = (progress * 0.9f).toInt() }
            }

            override fun onCaptureSuccess(image: ImageProxy) {
                Log.i("EmgCam", "capture delivered in ${System.currentTimeMillis() - pressedAt} ms (${image.width}x${image.height}, vendor=$vendor)")
                if (vendor) main.post { processing = null }
                val raw = image.toRaw()
                if (raw != null) clearStrikes(setup, camId)
                onDone(raw, if (raw == null) CaptureFailure(ImageCapture.ERROR_UNKNOWN, setup, camId) else null)
            }
            override fun onError(exception: ImageCaptureException) {
                if (vendor) main.post { processing = null }
                Log.w("EmgCam", "capture failed (code ${exception.imageCaptureError})", exception)
                onDone(null, CaptureFailure(exception.imageCaptureError, setup, camId))
            }
        })
    }

    /** Burst for Night: [count] frames back to back. Progress covers the first half of the bar. */
    suspend fun captureBurst(count: Int, executor: Executor): List<RawCapture> {
        val cap = imageCapture
        cap.flashMode = ImageCapture.FLASH_MODE_OFF
        val out = ArrayList<RawCapture>(count)
        processing = 0
        for (i in 0 until count) {
            val raw = suspendCancellableCoroutine<RawCapture?> { cont ->
                cap.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) = cont.resume(image.toRaw())
                    override fun onError(exception: ImageCaptureException) {
                        Log.w("EmgCam", "burst frame failed", exception); cont.resume(null)
                    }
                })
            }
            if (raw?.jpeg != null) out += raw
            processing = ((i + 1) * 50) / count
        }
        return out
    }
}
