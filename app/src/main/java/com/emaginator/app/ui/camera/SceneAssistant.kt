package com.emaginator.app.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.emaginator.app.imaging.Looks
import com.google.android.gms.tasks.Tasks
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One live suggestion with an optional one-tap fix. */
@Immutable
data class Tip(val text: String, val icon: Int, val action: TipAction? = null, val actionLabel: String? = null)

sealed interface TipAction {
    data class Mode(val mode: CameraMode) : TipAction
    data class Look(val id: String) : TipAction
    data class Zoom(val ratio: Float) : TipAction
    data object Brighten : TipAction
}

/** A detected face in normalised (0..1) preview coordinates. */
@Immutable
data class SeenFace(val box: RectF, val smiling: Float?, val eyesOpen: Float?)

@Immutable
data class SceneStats(
    val luma: Float = 0.5f, val clipped: Float = 0f, val dark: Float = 0f,
    val warm: Float = 0f, val saturation: Float = 0.3f, val green: Float = 0f, val centerVsEdge: Float = 0f,
)

/**
 * Analyses ~8 preview frames a second: exposure, colour, faces, hand gestures and a live
 * person mask for the portrait preview. Also tracks how level and how steady the phone is.
 */
class SceneAssistant(private val context: Context) : SensorEventListener {
    var stats by mutableStateOf(SceneStats()); private set
    var faces by mutableStateOf<List<SeenFace>>(emptyList()); private set
    var gesture by mutableStateOf<String?>(null); private set
    /** Goes up by one each time a palm / peace sign has been held steadily (gesture capture). */
    var gestureTrigger by androidx.compose.runtime.mutableIntStateOf(0); private set
    private var gestureFrames = 0
    private var gestureMisses = 0
    var portraitMask by mutableStateOf<Bitmap?>(null); private set
    /** Device roll in degrees (0 = level) for the current holding orientation. */
    var roll by mutableFloatStateOf(0f); private set
    /** Smoothed angular speed (rad/s); small = steady. */
    var motion by mutableFloatStateOf(1f); private set

    @Volatile var wantFaces = true
    @Volatile var wantGestures = false
    @Volatile var wantPortraitMask = false
    @Volatile var wantScene = true
    @Volatile var wantHistogram = false
    /** Brightness histogram of the viewfinder (Pro), or null when not measured. */
    var histogram by mutableStateOf<FloatArray?>(null); private set

    private val main = Handler(Looper.getMainLooper())
    private var lastRun = 0L
    private var frameNo = 0

    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.08f)
                .build()
        )
    }
    private val segmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).build()
        )
    }
    private var gestureRecognizer: GestureRecognizer? = null
    private var gestureFailed = false

    private fun recognizer(): GestureRecognizer? {
        if (gestureRecognizer == null && !gestureFailed) {
            gestureRecognizer = runCatching {
                GestureRecognizer.createFromOptions(
                    context,
                    GestureRecognizer.GestureRecognizerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("gesture_recognizer.task").build())
                        .setRunningMode(RunningMode.IMAGE)
                        .setNumHands(2)
                        .build()
                )
            }.onFailure { Log.w("EmgAssist", "gesture model failed", it); gestureFailed = true }.getOrNull()
        }
        return gestureRecognizer
    }

    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var busy = false

    private val labeler by lazy {
        com.google.mlkit.vision.label.ImageLabeling.getClient(
            com.google.mlkit.vision.label.defaults.ImageLabelerOptions.Builder().setConfidenceThreshold(0.55f).build()
        )
    }
    private val recentScenes = ArrayDeque<Scene>()

    /** The recognised scene (stable over the last few looks), or null while unsure. */
    var scene by mutableStateOf<Scene?>(null); private set

    /** True when the analyser can take another frame. */
    val ready get() = !busy

    /**
     * Feed a viewfinder frame. Frames come straight from the preview, so they're already upright
     * and mirrored like the screen: every coordinate we report matches what the user sees.
     */
    fun submit(frame: Bitmap) {
        if (busy) { frame.recycle(); return }
        busy = true
        worker.execute {
            try { analyze(frame) } catch (t: Throwable) { Log.w("EmgAssist", "analysis failed", t) }
            finally { frame.recycle(); busy = false }
        }
    }

    private fun analyze(src: Bitmap) {
        frameNo++
        val upright = if (max(src.width, src.height) > 640) {
            val s = 640f / max(src.width, src.height)
            Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true)
        } else src

        val s = measure(upright)
        main.post { stats = s }

        if (wantHistogram) {
            val hist = luminanceHistogram(upright)
            main.post { histogram = hist }
        }

        if (wantFaces && frameNo % 2 == 0) {
            runCatching {
                val list = Tasks.await(faceDetector.process(InputImage.fromBitmap(upright, 0)), 400, TimeUnit.MILLISECONDS)
                val fw = upright.width.toFloat(); val fh = upright.height.toFloat()
                val seen = list.map {
                    val b = it.boundingBox
                    SeenFace(
                        RectF(b.left / fw, b.top / fh, b.right / fw, b.bottom / fh),
                        it.smilingProbability,
                        listOfNotNull(it.leftEyeOpenProbability, it.rightEyeOpenProbability).minOrNull(),
                    )
                }
                main.post { faces = seen }
            }
        } else if (!wantFaces && faces.isNotEmpty()) main.post { faces = emptyList() }

        if (wantScene && frameNo % 3 == 0) {
            runCatching {
                val labels = Tasks.await(labeler.process(InputImage.fromBitmap(upright, 0)), 600, TimeUnit.MILLISECONDS)
                val detected = Scenes.classify(labels.map { it.text to it.confidence }, s, faces.size)
                recentScenes.addLast(detected)
                while (recentScenes.size > 3) recentScenes.removeFirst()
                // Only change the badge when the last looks agree, so it doesn't flicker.
                val stable = recentScenes.groupingBy { it.id }.eachCount().maxByOrNull { it.value }
                    ?.takeIf { it.value >= 2 }?.key?.let { id -> recentScenes.last { it.id == id } }
                if (stable != null) main.post { scene = stable }
            }.onFailure { Log.w("EmgAssist", "labeling failed", it) }
        }

        if (wantGestures) {
            val name = runCatching {
                val res = recognizer()?.recognize(BitmapImageBuilder(upright).build())
                res?.gestures()?.flatten()?.filter { it.score() > 0.6f }?.maxByOrNull { it.score() }?.categoryName()
            }.getOrNull()
            val g = name?.takeIf { it != "None" }
            main.post { gesture = g }
            // Count consecutive analysed frames showing a palm or peace sign (one dropped frame is
            // forgiven). Holding it for 3 frames fires one trigger; lowering the hand re-arms it.
            if (g == "Open_Palm" || g == "Victory") {
                gestureMisses = 0
                gestureFrames++
                if (gestureFrames == 3) main.post { gestureTrigger++ }
            } else if (++gestureMisses >= 2) {
                gestureFrames = 0
            }
        } else gestureFrames = 0

        if (wantPortraitMask) {
            runCatching {
                val m = Tasks.await(segmenter.process(InputImage.fromBitmap(upright, 0)), 400, TimeUnit.MILLISECONDS)
                val buf = m.buffer.asFloatBuffer()
                val px = IntArray(m.width * m.height)
                for (i in px.indices) px[i] = ((buf.get(i).coerceIn(0f, 1f) * 255f).toInt() shl 24)
                var cover = 0
                for (i in px.indices) if ((px[i] ushr 24) > 128) cover++
                // No person in view: don't blur the whole preview.
                val bmp = if (cover > px.size / 50) Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888) else null
                main.post { portraitMask = bmp }
            }
        } else if (portraitMask != null) main.post { portraitMask = null }

        if (upright !== src) upright.recycle()
    }

    /** 64-bin brightness histogram (sRGB luma), each bin as a share of all pixels. */
    private fun luminanceHistogram(bmp: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(bmp, 192, max(1, 192 * bmp.height / max(1, bmp.width)), false)
        val w = small.width; val h = small.height
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        if (small !== bmp) small.recycle()
        val bins = FloatArray(64)
        for (c in px) {
            val y = (54 * ((c shr 16) and 0xFF) + 183 * ((c shr 8) and 0xFF) + 19 * (c and 0xFF)) shr 8
            bins[y shr 2] += 1f
        }
        val n = px.size.toFloat()
        for (i in bins.indices) bins[i] /= n
        return bins
    }

    private fun measure(bmp: Bitmap): SceneStats {
        val small = Bitmap.createScaledBitmap(bmp, 64, max(1, 64 * bmp.height / max(1, bmp.width)), true)
        val w = small.width; val h = small.height
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        if (small !== bmp) small.recycle()
        var sum = 0f; var clip = 0; var dark = 0; var rs = 0f; var bs = 0f; var sat = 0f; var green = 0
        var center = 0f; var centerN = 0; var edge = 0f; var edgeN = 0
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val r = ((c shr 16) and 0xFF) / 255f; val g = ((c shr 8) and 0xFF) / 255f; val b = (c and 0xFF) / 255f
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            sum += l; rs += r; bs += b
            if (l > 0.96f) clip++
            if (l < 0.12f) dark++
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            sat += if (mx > 0f) (mx - mn) / mx else 0f
            if (g > r * 1.1f && g > b * 1.1f) green++
            val inCenter = x in w / 4 until 3 * w / 4 && y in h / 4 until 3 * h / 4
            if (inCenter) { center += l; centerN++ } else { edge += l; edgeN++ }
        }
        val n = (w * h).toFloat()
        return SceneStats(
            luma = sum / n, clipped = clip / n, dark = dark / n,
            warm = (rs - bs) / n, saturation = sat / n, green = green / n,
            centerVsEdge = (center / max(1, centerN)) - (edge / max(1, edgeN)),
        )
    }

    // ------------------------------------------------------------------ sensors

    private var sensorManager: SensorManager? = null

    fun startSensors() {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensorManager = sm
        sm.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        runCatching { faceDetector.close() }
        runCatching { segmenter.close() }
        runCatching { gestureRecognizer?.close() }
        runCatching { labeler.close() }
        worker.shutdown()
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY, Sensor.TYPE_ACCELEROMETER -> {
                val gx = e.values[0]; val gy = e.values[1]
                // Angle of gravity in the screen plane; snap to the nearest holding orientation.
                val a = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
                val nearest = (Math.round(a / 90f) * 90f)
                roll = roll * 0.7f + (a - nearest) * 0.3f
            }
            Sensor.TYPE_GYROSCOPE -> {
                val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                motion = motion * 0.85f + m * 0.15f
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ------------------------------------------------------------------ advice

    /** The single most useful suggestion right now, or null when the shot is already good. */
    fun tip(mode: CameraMode, zoom: Float, lookId: String, front: Boolean, macroSuggested: Boolean): Tip? {
        val s = stats
        val f = faces
        if (macroSuggested && mode == CameraMode.Photo) return Tip("Too close to focus", com.emaginator.app.ui.glass.Ic.Flower, TipAction.Mode(CameraMode.Macro), "Macro")
        if (mode == CameraMode.Photo && s.luma < 0.14f && s.dark > 0.55f) return Tip("Low light", com.emaginator.app.ui.glass.Ic.Moon, TipAction.Mode(CameraMode.Night), "Night")
        if (f.isNotEmpty()) {
            val main = f.maxBy { it.box.width() * it.box.height() }
            val faceLum = s.luma + s.centerVsEdge
            if (s.centerVsEdge < -0.18f && s.clipped > 0.04f) return Tip("Backlit subject", com.emaginator.app.ui.glass.Ic.Sun, TipAction.Brighten, "Brighten")
            if (mode == CameraMode.Photo && f.size == 1 && main.box.width() > 0.12f) return Tip("Great for a portrait", com.emaginator.app.ui.glass.Ic.Aperture, TipAction.Mode(CameraMode.Portrait), "Portrait")
            if (!front && mode == CameraMode.Photo && f.size == 1 && main.box.width() < 0.07f && zoom < 1.5f) return Tip("Get closer to your subject", com.emaginator.app.ui.glass.Ic.Focus, TipAction.Zoom(2f), "2×")
            if (!front && f.size >= 3 && f.any { it.box.left < 0.04f || it.box.right > 0.96f } && zoom >= 0.95f) return Tip("Fit everyone in", com.emaginator.app.ui.glass.Ic.Scan, TipAction.Zoom(0.6f), ".6×")
            if (faceLum < 0.25f) return Tip("Face is in shadow", com.emaginator.app.ui.glass.Ic.Sun, TipAction.Brighten, "Brighten")
        }
        if (abs(roll) in 2.5f..12f) return Tip("Level the horizon", com.emaginator.app.ui.glass.Ic.Grid, null, null)
        // Look advice now comes from the scene badge (recognised scene), not from colour alone.
        return null
    }

    /** True when everything lines up for the best shot. */
    fun readyForBestShot(focusSettled: Boolean): Boolean {
        if (motion > 0.07f || abs(roll) > 2.5f || !focusSettled) return false
        val f = faces
        if (f.isEmpty()) return true
        return f.all { (it.smiling ?: 1f) > 0.55f && (it.eyesOpen ?: 1f) > 0.45f }
    }
}
