package com.emaginator.app.ui.camera

import android.hardware.camera2.CameraCharacteristics
import android.util.Log
import android.util.SizeF
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class LensKind(val label: String) { UltraWide("Ultra wide"), Wide("Wide"), Tele("Telephoto"), Front("Front") }

/** One physical lens/sensor module on the phone. */
@Immutable
data class Lens(
    val kind: LensKind,
    val eqFocalMm: Float,          // 35 mm equivalent
    val aperture: Float?,
    val minFocusCm: Float?,        // closest focus distance, null = fixed focus
    val megapixels: Float?,
    /** Zoom ratio that selects this lens on the default (logical) camera, if reachable that way. */
    val zoomRatio: Float?,
    /** Camera id that opens this lens directly, if the phone exposes it. */
    val directId: String?,
) {
    val focalLabel get() = "${eqFocalMm.roundToInt()} mm"
    val description: String
        get() = buildString {
            append(kind.label); append(" · "); append(focalLabel)
            aperture?.let { append(" · f/"); append(String.format(java.util.Locale.US, "%.1f", it)) }
        }
}

/** A zoom stop on the dial, e.g. 0.6× (ultra wide), 1×, 2× (sensor crop), 3×, 5×, 10×. */
@Immutable
data class ZoomStop(val ratio: Float, val label: String, val lens: Lens?, val useDirectId: String? = null)

@Immutable
data class LensSet(
    val lenses: List<Lens>,
    val stops: List<ZoomStop>,
    val macroLens: Lens?,
    val mainEqFocal: Float,
    /** A camera with no colour/IR-cut filter (NIR or monochrome sensor), if the phone exposes one. */
    val infraredId: String? = null,
) {
    companion object { val Empty = LensSet(emptyList(), emptyList(), null, 24f) }
}

@OptIn(ExperimentalCamera2Interop::class)
object LensCatalog {
    private const val TAG = "EmgLens"
    private const val FULL_FRAME_DIAG = 43.27f

    private class Raw(
        val id: String, val facing: Int?, val focal: Float?, val sensor: SizeF?, val mfdDiopter: Float?,
        val aperture: Float?, val pixels: Float?, val zoomMin: Float, val zoomMax: Float, val physicalIds: Set<String>,
    ) {
        val eq: Float? get() {
            val f = focal ?: return null; val s = sensor ?: return null
            val diag = sqrt(s.width * s.width + s.height * s.height)
            return if (diag > 0f) f * FULL_FRAME_DIAG / diag else null
        }
    }

    private fun raw(info: CameraInfo): Raw? = runCatching {
        val c = Camera2CameraInfo.from(info)
        val zr = c.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val px = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        Raw(
            id = c.cameraId,
            facing = c.getCameraCharacteristic(CameraCharacteristics.LENS_FACING),
            focal = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull(),
            sensor = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE),
            mfdDiopter = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
            aperture = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.minOrNull(),
            pixels = px?.let { it.width * it.height / 1_000_000f },
            zoomMin = zr?.lower ?: 1f,
            zoomMax = zr?.upper ?: (info.zoomState.value?.maxZoomRatio ?: 1f),
            physicalIds = runCatching { info.physicalCameraInfos.map { Camera2CameraInfo.from(it).cameraId }.toSet() }.getOrDefault(emptySet()),
        )
    }.getOrNull()

    fun discover(provider: ProcessCameraProvider, front: Boolean): LensSet {
        val wantFacing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val infos = provider.availableCameraInfos
        val defaultInfo = runCatching { selector.filter(infos).firstOrNull() }.getOrNull() ?: return LensSet.Empty
        val def = raw(defaultInfo) ?: return LensSet.Empty
        val mainEq = def.eq ?: 24f

        // Physical modules behind the default logical camera.
        val physical = runCatching { defaultInfo.physicalCameraInfos.mapNotNull { raw(it) } }.getOrDefault(emptyList())
        // Other cameras the phone lets apps open directly.
        val standalone = infos.filter { it != defaultInfo }.mapNotNull { raw(it) }.filter { it.facing == wantFacing }

        Log.i(TAG, "default=${def.id} eq=${def.eq} zoom=${def.zoomMin}-${def.zoomMax} phys=${def.physicalIds}")
        physical.forEach { Log.i(TAG, "  physical ${it.id} eq=${it.eq} f=${it.focal} mfd=${it.mfdDiopter} ap=${it.aperture}") }
        standalone.forEach { Log.i(TAG, "  standalone ${it.id} eq=${it.eq} f=${it.focal} mfd=${it.mfdDiopter} zoom=${it.zoomMin}-${it.zoomMax}") }

        val lenses = mutableListOf<Lens>()
        fun addLens(r: Raw, viaZoom: Boolean, directId: String?) {
            val eq = r.eq ?: return
            val ratio = eq / mainEq
            val existing = lenses.indexOfFirst { abs(it.eqFocalMm - eq) / eq < 0.04f }
            val kind = when {
                front -> LensKind.Front
                ratio < 0.85f -> LensKind.UltraWide
                ratio < 1.6f -> LensKind.Wide
                else -> LensKind.Tele
            }
            val zoom = if (viaZoom) stopRatio(ratio, def.zoomMin, def.zoomMax) else null
            val lens = Lens(
                kind, eq, r.aperture,
                r.mfdDiopter?.takeIf { it > 0f }?.let { 100f / it },
                r.pixels, zoom, directId,
            )
            if (existing >= 0) {
                val old = lenses[existing]
                lenses[existing] = old.copy(
                    zoomRatio = old.zoomRatio ?: lens.zoomRatio,
                    directId = old.directId ?: lens.directId,
                    minFocusCm = listOfNotNull(old.minFocusCm, lens.minFocusCm).minOrNull(),
                )
            } else lenses += lens
        }

        // The default camera itself is the 1× lens.
        addLens(def, viaZoom = true, directId = def.id)
        physical.forEach { addLens(it, viaZoom = true, directId = null) }
        standalone.forEach { r ->
            val eq = r.eq ?: return@forEach
            val ratio = eq / mainEq
            val reachable = ratio >= def.zoomMin - 0.05f && ratio <= def.zoomMax
            // Without physical-id info, assume the logical camera reaches lenses inside its zoom range.
            addLens(r, viaZoom = reachable && (physical.isEmpty() || physical.any { p -> p.eq?.let { abs(it - eq) / eq < 0.04f } == true }), directId = r.id)
        }
        // If the logical camera zooms below 1× but no ultra-wide was reported, it still has one.
        if (!front && def.zoomMin < 0.95f && lenses.none { it.kind == LensKind.UltraWide }) {
            lenses += Lens(LensKind.UltraWide, mainEq * def.zoomMin, null, null, null, def.zoomMin, null)
        }
        lenses.sortBy { it.eqFocalMm }

        val stops = buildStops(lenses, def, mainEq)
        val macro = if (front) null else lenses.filter { it.minFocusCm != null }.minByOrNull { it.minFocusCm!! }
        Log.i(TAG, "lenses=${lenses.map { "${it.kind}:${it.focalLabel} z=${it.zoomRatio} id=${it.directId} mfd=${it.minFocusCm}cm" }}")
        Log.i(TAG, "stops=${stops.map { it.label }} macro=${macro?.description}")
        val ir = infos.firstNotNullOfOrNull { info ->
            runCatching {
                val c = Camera2CameraInfo.from(info)
                val cfa = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
                // 5 = MONO, 6 = NIR (Android 10+ constants)
                if (cfa == 5 || cfa == 6) c.cameraId else null
            }.getOrNull()
        }
        Log.i(TAG, "infrared/mono sensor: ${ir ?: "none"}")
        return LensSet(lenses, stops, macro, mainEq, ir)
    }

    /** Snap to the ratios phone makers switch lenses at (0.6, 3, 5…), within the camera's range. */
    private fun stopRatio(ratio: Float, min: Float, max: Float): Float? {
        val r = if (ratio < 1f) (ratio * 10f).roundToInt() / 10f else (ratio * 2f).roundToInt() / 2f
        if (r < min - 0.05f || r > max + 0.01f) return null
        return r.coerceIn(min, max)
    }

    private fun buildStops(lenses: List<Lens>, def: Raw, mainEq: Float): List<ZoomStop> {
        val stops = mutableListOf<ZoomStop>()
        lenses.forEach { l ->
            when {
                l.zoomRatio != null -> stops += ZoomStop(l.zoomRatio, fmt(l.zoomRatio), l)
                l.directId != null -> {
                    val r = l.eqFocalMm / mainEq
                    stops += ZoomStop(r, fmt(if (r < 1f) (r * 10).roundToInt() / 10f else (r * 2).roundToInt() / 2f), l, useDirectId = l.directId)
                }
            }
        }
        // Sensor-crop 2× from a high-resolution main camera when no lens covers it.
        val main = lenses.firstOrNull { it.kind == LensKind.Wide || it.kind == LensKind.Front }
        if (def.zoomMax >= 2f && stops.none { it.ratio in 1.5f..2.6f }) stops += ZoomStop(2f, "2", main)
        if (def.zoomMax >= 9.9f && stops.none { it.ratio >= 8f }) stops += ZoomStop(10f, "10", null)
        if (stops.none { abs(it.ratio - 1f) < 0.05f }) stops += ZoomStop(1f, "1", main)
        return stops.distinctBy { it.label }.sortedBy { it.ratio }
    }

    fun fmt(z: Float): String {
        val r = (z * 10f).roundToInt() / 10f
        return when {
            r < 1f -> "." + (r * 10).roundToInt()
            r % 1f == 0f -> r.toInt().toString()
            else -> r.toString()
        }
    }

    fun directSelector(id: String) = CameraSelector.Builder()
        .addCameraFilter { list -> list.filter { runCatching { Camera2CameraInfo.from(it).cameraId == id }.getOrDefault(false) } }
        .build()
}
