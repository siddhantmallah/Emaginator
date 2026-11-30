package com.emaginator.app.ui.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.AutoEnhance
import com.emaginator.app.imaging.BitmapIO
import com.emaginator.app.imaging.Bokeh
import com.emaginator.app.imaging.GeometryOps
import com.emaginator.app.imaging.ImageEngine
import com.emaginator.app.imaging.Look
import com.emaginator.app.imaging.NightMerge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

enum class CameraAspect(val label: String, val ratio: Float) {
    Classic("4:3", 4f / 3f),
    Wide("16:9", 16f / 9f),
    Square("1:1", 1f),
    XPan("XPan", 65f / 24f);

    /** Target width/height for a frame of the given orientation. XPan is always a horizontal strip. */
    fun ratioFor(w: Float, h: Float): Float = when {
        this == XPan -> ratio
        h > w -> 1f / ratio
        else -> ratio
    }
}

/** Everything about how a shot should be developed. */
class ShotSpec(
    val mirror: Boolean,
    val aspect: CameraAspect,
    val look: Look,
    val autoScene: Boolean,
    val mode: CameraMode,
    val lensModel: String?,
    /** Portrait blur strength 0..1. */
    val bokeh: Float = 0f,
    /** How much of the zoom is a digital crop of the lens in use (1 = none, 2 = 2× crop). */
    val digitalZoom: Float = 1f,
    /** How much of the ISP's sharpening to keep: 0 = soft, 1 = natural, 2 = crisp (full). */
    val crispness: Int = 1,
    /** Already finished by the phone's own Night / Portrait processing: only the look is added on top. */
    val vendor: Boolean = false,
    /** A LUT from the library, applied after the look. */
    val lut: com.emaginator.app.imaging.AppliedLut? = null,
    /** Several frames merged into one larger, more detailed picture ([com.emaginator.app.imaging.SuperRes]). */
    val superRes: Boolean = false,
) {
    /** Original look, no scene enhance, plain photo: keep the sensor JPEG byte-for-byte. */
    val pure get() = lut == null && (mode == CameraMode.Photo || mode == CameraMode.Pro || vendor) && look.adjustments == com.emaginator.app.imaging.Adjustments.None && !autoScene && aspect == CameraAspect.Classic && !mirror
}

/**
 * Turns sensor captures into a finished photo:
 * (merge burst) → orient → frame → (portrait lens blur) → analyse scene → mode-tuned look → save with EXIF.
 * One shot is developed at a time to keep memory in check.
 */
object CapturePipeline {
    private val lock = Mutex()

    data class Result(val uri: Uri?, val thumbnail: Bitmap?, val note: String? = null)

    private fun tuning(mode: CameraMode, scene: AutoEnhance.Analysis?, digitalZoom: Float, crispness: Int, vendor: Boolean, superRes: Boolean = false): Adjustments {
        // The phone's Night / Portrait output is already merged, denoised and sharpened: touching its
        // detail again would only undo that work. At most a light scene correction is added.
        if (vendor) return scene?.let { AutoEnhance.enhance(it) * 0.25f } ?: Adjustments.None
        // A merged burst is already clean and sharpened: no extra noise reduction or softening.
        if (superRes) return scene?.let { AutoEnhance.enhance(it) * 0.35f } ?: Adjustments.None
        // Measured vs the stock app over 4 pairs: full ISP sharpness ran 1.4–1.6× its detail,
        // 0.67× ran 0.6×; "natural" sits between, "soft" and "crisp" bracket it.
        val soften = when (crispness) { 0 -> 0.33f; 2 -> 0f; else -> 0.18f }
        val dn = when (crispness) { 0 -> 0.12f; 2 -> 0f; else -> 0.06f }
        val auto = scene?.let { AutoEnhance.enhance(it) } ?: Adjustments.None
        // A digital crop is an enlargement: it needs sharpening and has little noise left to hide.
        if (digitalZoom > 1.3f && mode != CameraMode.Night) {
            // Measured: a 2× crop had half the stock app's detail; wide-radius sharpening restores it.
            val k = ((digitalZoom - 1f) * 0.5f).coerceIn(0.25f, 0.7f)
            return (auto * 0.35f).copy(sharpness = 0f, denoise = 0f, clarity = 0.06f, zoomSharpen = k)
        }
        return when (mode) {
            // Calibrated side by side with the stock app on the same scenes (3 pairs): the ISP's high-quality
            // pass is ~1.5× stronger on detail, grain and edges alike, so fine detail is scaled to 0.67×
            // (soften) with a little edge-preserving noise cleanup on top.
            // Video never develops stills; treated like Photo should a frame ever come through here.
            // Pro: exposure and white balance are the photographer's choice, so no automatic correction.
            CameraMode.Pro -> Adjustments(denoise = dn, soften = soften)
            CameraMode.Photo, CameraMode.Video -> (auto * 0.35f).copy(sharpness = 0f, denoise = dn, clarity = 0.03f, soften = soften)
            CameraMode.Portrait -> (auto * 0.35f).copy(sharpness = 0f, denoise = dn, clarity = 0f, soften = soften)
            CameraMode.Macro -> (auto * 0.40f).copy(sharpness = 0.10f, denoise = 0f, clarity = 0.05f)
            CameraMode.Night -> {
                // Merged frames are clean enough to lift hard: bright, open shadows, held highlights.
                val lift = scene?.let { ((0.30f - it.p50) * 2.2f).coerceIn(0f, 0.55f) } ?: 0.3f
                (auto * 0.5f).copy(denoise = 0.12f) + Adjustments(
                    exposure = lift, shadows = 0.40f, highlights = -0.45f, blacks = -0.06f,
                    sharpness = 0.22f, clarity = 0.10f, vibrance = 0.12f, natural = 0.5f,
                )
            }
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        if (Build.VERSION.SDK_INT >= 26) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    })

    suspend fun develop(context: Context, raw: RawCapture, spec: ShotSpec): Result = lock.withLock {
        val t0 = System.currentTimeMillis()
        try { developInner(context, raw, spec) } finally {
            Log.i("EmgCam", "developed mode=${spec.mode} pure=${spec.pure} in ${System.currentTimeMillis() - t0} ms")
        }
    }

    private suspend fun developInner(context: Context, raw: RawCapture, spec: ShotSpec): Result = run {
        withContext(Dispatchers.Default) {
            if (spec.pure && raw.jpeg != null) {
                val uri = BitmapIO.saveOriginal(context, raw.jpeg, raw.rotationDegrees, spec.lensModel)
                val thumb = decode(raw.jpeg)?.let { b ->
                    val m = Matrix().apply { postRotate(raw.rotationDegrees.toFloat()) }
                    val s = Bitmap.createScaledBitmap(b, 240, (240f * b.height / b.width).toInt().coerceAtLeast(1), true)
                    Bitmap.createBitmap(s, 0, 0, s.width, s.height, m, true)
                }
                return@withContext Result(uri, thumb)
            }
            val exif = raw.jpeg?.let { runCatching { ExifInterface(ByteArrayInputStream(it)) }.getOrNull() }
            val decoded = raw.jpeg?.let { decode(it) } ?: raw.fallback ?: return@withContext Result(null, null)
            finish(context, decoded, raw.rotationDegrees, exif, spec)
        }
    }

    /** Super-resolution: merge the burst onto a 1.4× grid (about 24 MP from 12.5 MP frames), then finish as usual. */
    suspend fun developSuperRes(context: Context, frames: List<RawCapture>, spec: ShotSpec, onProgress: (Int) -> Unit): Result = lock.withLock {
        withContext(Dispatchers.Default) {
            val bytes = frames.mapNotNull { it.jpeg }
            if (bytes.isEmpty()) return@withContext Result(null, null)
            val exif = runCatching { ExifInterface(ByteArrayInputStream(bytes[0])) }.getOrNull()
            val merged = com.emaginator.app.imaging.SuperRes.develop(bytes) { p -> onProgress(50 + p * 45 / 100) }
                ?: return@withContext Result(null, null)
            finish(context, merged, frames[0].rotationDegrees, exif, spec)
        }
    }

    suspend fun developNight(context: Context, frames: List<RawCapture>, spec: ShotSpec, onProgress: (Int) -> Unit): Result = lock.withLock {
        withContext(Dispatchers.Default) {
            val bytes = frames.mapNotNull { it.jpeg }
            if (bytes.isEmpty()) return@withContext Result(null, null)
            val exif = runCatching { ExifInterface(ByteArrayInputStream(bytes[0])) }.getOrNull()
            val merged = NightMerge.merge(bytes) { done -> onProgress(50 + done * 40 / bytes.size) }
                ?: return@withContext Result(null, null)
            finish(context, merged, frames[0].rotationDegrees, exif, spec)
        }
    }

    private suspend fun finish(context: Context, decoded: Bitmap, rotation: Int, exif: ExifInterface?, spec: ShotSpec): Result {
        var bmp = decoded
        if (rotation != 0 || spec.mirror) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            if (spec.mirror) m.postScale(-1f, 1f)
            // On Android 14+ this also transforms the HDR gain map.
            bmp = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
            if (bmp !== decoded && !(Build.VERSION.SDK_INT >= 34 && decoded.hasGainmap())) decoded.recycle()
        }
        if (spec.aspect != CameraAspect.Classic) {
            bmp = GeometryOps.centerCrop(bmp, spec.aspect.ratioFor(bmp.width.toFloat(), bmp.height.toFloat()))
        }
        val gainmap = if (Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap()) bmp.gainmap else null

        var note: String? = null
        if (spec.mode == CameraMode.Portrait && spec.bokeh > 0.01f && !spec.vendor) {
            val mask = Bokeh.subjectMask(bmp)
            if (mask != null) {
                bmp = runCatching { Bokeh.render(bmp, mask, spec.bokeh) }
                    .onFailure { Log.e("EmgCam", "bokeh failed", it); note = "Portrait blur failed, saved without it" }
                    .getOrDefault(bmp)
            } else note = "No subject found for portrait blur"
        }

        val wantScene = spec.mode != CameraMode.Pro && (spec.autoScene || (spec.mode == CameraMode.Night && !spec.vendor))
        val scene = if (wantScene) AutoEnhance.analyze(bmp) else null
        val adj = spec.look.adjustments + tuning(spec.mode, scene, spec.digitalZoom, spec.crispness, spec.vendor, spec.superRes)
        val grade = com.emaginator.app.imaging.Grade(lut = spec.lut)
        // Nothing to apply (Original, no LUT): skip the per-pixel pass entirely, which is the slow part.
        val developed = if (adj.clamped() == Adjustments.None && grade.isIdentity) bmp else ImageEngine.process(bmp, adj, grade)
        // The gain map was made for the unedited frame. Over a blurred background it would put sharp,
        // glowing highlights back on HDR screens, and it re-adds colour to a black-and-white look, so
        // those shots are saved as SDR.
        val blurred = spec.mode == CameraMode.Portrait && (spec.bokeh > 0.01f || spec.vendor)
        // A LUT regrades the colours the gain map was made for, so LUT shots are saved as SDR too.
        val keepHdr = !blurred && adj.mono <= 0f && adj.xray <= 0f && spec.lut == null
        if (Build.VERSION.SDK_INT >= 34 && gainmap != null && keepHdr) developed.gainmap = gainmap

        val uri = BitmapIO.saveJpeg(context, developed, "EMG", exif = exif, lensModel = spec.lensModel)
        val thumb = Bitmap.createScaledBitmap(developed, 240, (240f * developed.height / developed.width).toInt().coerceAtLeast(1), true)
        return Result(uri, thumb, note)
    }
}
