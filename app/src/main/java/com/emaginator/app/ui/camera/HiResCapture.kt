package com.emaginator.app.ui.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import androidx.annotation.RequiresApi
import com.emaginator.app.imaging.BitmapIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executor

/**
 * Full-sensor ("hi-res") photos. Phone makers expose the sensor's maximum resolution (50 / 200 MP
 * readouts) only through Camera2's maximum-resolution sensor mode, which CameraX can't use. This finds
 * which cameras offer it and, separately, takes the shot with a short Camera2 session.
 */
object HiResCapture {
    private const val TAG = "EmgHiRes"

    /** One camera (logical or physical) that can shoot at full sensor resolution. */
    data class Target(val id: String, val parentId: String?, val jpeg: Size?, val raw: Size?, val focalMm: Float?, val eqMm: Float?)

    /** Every camera id (logical and its physical lenses) with an ultra-high-resolution sensor mode. */
    fun probe(context: Context): List<Target> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        val cm = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val out = ArrayList<Target>()
        val seen = HashSet<String>()
        fun check(id: String, parent: String?) {
            if (!seen.add(id)) return
            val ch = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: return
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
            val uhr = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            val jpeg = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            val raw = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
            val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val facing = ch.get(CameraCharacteristics.LENS_FACING)
            // 35 mm-equivalent focal length, to match this camera to the lens chosen on the dial.
            val eq = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { s ->
                val diag = kotlin.math.sqrt(s.width * s.width + s.height * s.height)
                focal?.let { it * 43.27f / diag }
            }
            Log.i(TAG, "camera $id (parent=$parent facing=$facing f=$focal eq=$eq) uhr=$uhr maxJpeg=$jpeg maxRaw=$raw")
            if (uhr && jpeg != null && facing == CameraCharacteristics.LENS_FACING_BACK) out += Target(id, parent, jpeg, raw, focal, eq)
            ch.physicalCameraIds.forEach { check(it, id) }
        }
        runCatching { cm.cameraIdList.forEach { check(it, null) } }.onFailure { Log.w(TAG, "probe failed", it) }
        Log.i(TAG, "hi-res capable: ${out.map { "${it.id}:${it.jpeg ?: it.raw}" }}")
        return out
    }

    /** Megapixels of the full-sensor JPEG, for the toggle label ("50 MP"). */
    fun megapixels(t: Target): Int = t.jpeg?.let { ((it.width.toLong() * it.height + 500_000) / 1_000_000).toInt() } ?: 0

    /**
     * Rotation to record for a picture from camera [id] when the phone is turned by [deviceDegrees]
     * (clockwise from its natural portrait). The JPEG is stored as the sensor sees it plus this tag.
     */
    fun jpegRotation(context: Context, id: String, deviceDegrees: Int): Int {
        val cm = context.getSystemService(CameraManager::class.java) ?: return 0
        val ch = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: return 0
        val sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val front = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return if (front) (sensor - deviceDegrees + 360) % 360 else (sensor + deviceDegrees) % 360
    }

    /**
     * Takes one full-sensor photo with [t] and saves it untouched to Pictures/Emaginator. The caller must
     * have released the camera (CameraX) first. Focus and exposure settle on a small default-mode stream
     * for up to ~1.5 s, then a single maximum-resolution still is captured.
     */
    @SuppressLint("MissingPermission")
    @RequiresApi(31)
    suspend fun capture(context: Context, t: Target, rotationDegrees: Int, lensModel: String?, onProgress: (Int) -> Unit): Uri? {
        val size = t.jpeg ?: return null
        val cm = context.getSystemService(CameraManager::class.java) ?: return null
        val thread = HandlerThread("hires").apply { start() }
        val handler = Handler(thread.looper)
        val executor = Executor { handler.post(it) }
        // A physical lens that can't be opened on its own is reached through its logical camera.
        val openId = if (t.parentId != null && t.id !in cm.cameraIdList) t.parentId else t.id
        val physical = if (openId != t.id) t.id else null
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val small = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3)
        val full = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 1)
        try {
            small.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
            val jpeg = CompletableDeferred<ByteArray>()
            full.setOnImageAvailableListener({ r ->
                r.acquireLatestImage()?.use { img ->
                    val buf = img.planes[0].buffer
                    jpeg.complete(ByteArray(buf.remaining()).also { buf.get(it) })
                }
            }, handler)

            val opened = CompletableDeferred<CameraDevice>()
            cm.openCamera(openId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { opened.complete(d) }
                override fun onDisconnected(d: CameraDevice) { d.close(); opened.completeExceptionally(IllegalStateException("disconnected")) }
                override fun onError(d: CameraDevice, error: Int) { d.close(); opened.completeExceptionally(IllegalStateException("camera error $error")) }
            })
            val dev = withTimeout(4000) { opened.await() }.also { device = it }
            onProgress(15)

            val smallOut = OutputConfiguration(small.surface).apply {
                physical?.let { setPhysicalCameraId(it) }
                addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_DEFAULT)
            }
            val fullOut = OutputConfiguration(full.surface).apply {
                physical?.let { setPhysicalCameraId(it) }
                addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }
            val configured = CompletableDeferred<CameraCaptureSession>()
            dev.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(smallOut, fullOut), executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) { configured.complete(s) }
                    override fun onConfigureFailed(s: CameraCaptureSession) { configured.completeExceptionally(IllegalStateException("this phone refused the full-resolution session")) }
                }))
            val ses = withTimeout(4000) { configured.await() }.also { session = it }
            onProgress(30)

            // Let auto-focus, auto-exposure and white balance settle in normal mode first.
            val settled = CompletableDeferred<Unit>()
            var frames = 0
            val preview = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(small.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }.build()
            ses.setRepeatingRequest(preview, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    frames++
                    val ae = res.get(CaptureResult.CONTROL_AE_STATE)
                    val af = res.get(CaptureResult.CONTROL_AF_STATE)
                    val aeOk = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                    val afOk = af == null || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                        af == CaptureResult.CONTROL_AF_STATE_INACTIVE
                    if ((aeOk && afOk && frames >= 8) || frames >= 45) settled.complete(Unit)
                }
            }, handler)
            withTimeout(3000) { settled.await() }
            onProgress(55)

            val still = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(full.surface)
                set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }.build()
            ses.stopRepeating()
            ses.capture(still, null, handler)
            val bytes = withTimeout(10_000) { jpeg.await() }
            onProgress(85)
            Log.i(TAG, "captured ${size.width}x${size.height} from camera ${t.id}: ${bytes.size / 1024} KB")
            return BitmapIO.saveOriginal(context, bytes, rotationDegrees, lensModel)
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { small.close() }
            runCatching { full.close() }
            thread.quitSafely()
        }
    }
}
