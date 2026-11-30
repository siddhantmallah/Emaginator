package com.emaginator.app.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Crop rectangle in normalized (0..1) coordinates of the rotated/straightened image. */
@Immutable
data class NRect(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
    val isFull get() = left <= 0.0005f && top <= 0.0005f && right >= 0.9995f && bottom >= 0.9995f

    companion object { val Full = NRect() }
}

@Immutable
data class Geometry(
    val quarterTurns: Int = 0,      // clockwise 90° steps
    val flipH: Boolean = false,
    val straighten: Float = 0f,     // degrees, -45..45
    val crop: NRect = NRect.Full,
) {
    val isIdentity get() = quarterTurns % 4 == 0 && !flipH && straighten == 0f && crop.isFull
    val orientationOnly get() = copy(crop = NRect.Full)
}

object GeometryOps {

    /** Rotation, flip and straighten (no crop). */
    fun orient(src: Bitmap, g: Geometry): Bitmap {
        var bmp = src
        val turns = ((g.quarterTurns % 4) + 4) % 4
        if (turns != 0 || g.flipH) {
            val m = Matrix()
            if (g.flipH) m.postScale(-1f, 1f)
            if (turns != 0) m.postRotate(90f * turns)
            bmp = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        }
        if (g.straighten != 0f) {
            val straight = straighten(bmp, g.straighten)
            if (bmp !== src) bmp.recycle()
            bmp = straight
        }
        return bmp
    }

    fun crop(src: Bitmap, r: NRect): Bitmap {
        if (r.isFull) return src
        val x = (r.left * src.width).roundToInt().coerceIn(0, src.width - 1)
        val y = (r.top * src.height).roundToInt().coerceIn(0, src.height - 1)
        val w = (r.width * src.width).roundToInt().coerceIn(1, src.width - x)
        val h = (r.height * src.height).roundToInt().coerceIn(1, src.height - y)
        return Bitmap.createBitmap(src, x, y, w, h)
    }

    fun apply(src: Bitmap, g: Geometry): Bitmap {
        val oriented = orient(src, g)
        val cropped = crop(oriented, g.crop)
        if (cropped !== oriented && oriented !== src) oriented.recycle()
        return cropped
    }

    /** Rotate around the centre and scale up just enough that no empty corners show. */
    private fun straighten(src: Bitmap, degrees: Float): Bitmap {
        val w = src.width.toFloat(); val h = src.height.toFloat()
        val rad = Math.toRadians(abs(degrees).toDouble())
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        val scale = max((w * c + h * s) / w, (w * s + h * c) / h)
        // Same colour space as the source, so wide-gamut photos aren't squeezed into sRGB here.
        val cs = PixelIO.colorSpaceOf(src)
        val cfg = src.config ?: Bitmap.Config.ARGB_8888
        val out = if (cs != null && Build.VERSION.SDK_INT >= 26) Bitmap.createBitmap(src.width, src.height, cfg, src.hasAlpha(), cs)
        else Bitmap.createBitmap(src.width, src.height, cfg)
        val m = Matrix().apply {
            postTranslate(-w / 2f, -h / 2f)
            postRotate(degrees)
            postScale(scale, scale)
            postTranslate(w / 2f, h / 2f)
        }
        Canvas(out).drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        // Keep the Ultra HDR gain map aligned with the straightened picture.
        if (Build.VERSION.SDK_INT >= 34 && src.hasGainmap()) {
            val gm = src.gainmap
            if (gm != null) runCatching { out.gainmap = PixelIO.withContents(gm, straighten(gm.gainmapContents, degrees)) }
        }
        return out
    }

    /** Centered crop to an aspect ratio (width / height). */
    fun centerCrop(src: Bitmap, ratio: Float): Bitmap {
        val cur = src.width.toFloat() / src.height
        return if (abs(cur - ratio) < 0.01f) src
        else if (cur > ratio) {
            val nw = (src.height * ratio).roundToInt()
            Bitmap.createBitmap(src, (src.width - nw) / 2, 0, nw, src.height)
        } else {
            val nh = (src.width / ratio).roundToInt()
            Bitmap.createBitmap(src, 0, (src.height - nh) / 2, src.width, nh)
        }
    }
}
