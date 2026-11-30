package com.emaginator.app.imaging

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pixel access that keeps the photo's own colour space.
 *
 * `Bitmap.getPixels`/`setPixels` always convert to sRGB, which clips Display P3 photos. Reading the
 * raw buffer instead hands the pipeline the encoded values as they are, and [create] tags the result
 * with the same colour space, so wide-gamut photos stay wide-gamut.
 */
object PixelIO {

    /** Non-premultiplied 0xAARRGGBB values in the bitmap's own colour space. */
    fun read(src: Bitmap): IntArray {
        val w = src.width; val h = src.height
        val out = IntArray(w * h)
        if (src.config != Bitmap.Config.ARGB_8888 || src.rowBytes != w * 4) {
            src.getPixels(out, 0, w, 0, 0, w, h)
            return out
        }
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        src.copyPixelsToBuffer(buf)
        buf.rewind()
        buf.asIntBuffer().get(out)
        // Memory order is R,G,B,A; as a little-endian int that is 0xAABBGGRR.
        for (i in out.indices) {
            val c = out[i]
            out[i] = (c and 0xFF00FF00.toInt()) or ((c and 0xFF) shl 16) or ((c shr 16) and 0xFF)
        }
        if (src.hasAlpha()) unpremultiply(out)
        return out
    }

    /**
     * A new opaque ARGB_8888 bitmap holding [px] (0xAARRGGBB, same colour space as [like]).
     * [px] is reordered in place to avoid a second full-size copy, so don't use it afterwards.
     */
    fun create(px: IntArray, w: Int, h: Int, like: Bitmap?): Bitmap {
        val cs = colorSpaceOf(like)
        val out = if (cs != null && Build.VERSION.SDK_INT >= 26) {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, cs)
        } else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (i in px.indices) {
            val c = px[i] or 0xFF000000.toInt()
            px[i] = (c and 0xFF00FF00.toInt()) or ((c and 0xFF) shl 16) or ((c shr 16) and 0xFF)
        }
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        buf.asIntBuffer().put(px)
        buf.rewind()
        out.copyPixelsFromBuffer(buf)
        return out
    }

    /** Colour space to carry over, or null when it is plain sRGB (or unknown). */
    fun colorSpaceOf(b: Bitmap?): ColorSpace? {
        if (b == null || Build.VERSION.SDK_INT < 26) return null
        val cs = b.colorSpace ?: return null
        return if (cs == ColorSpace.get(ColorSpace.Named.SRGB)) null else cs
    }

    private fun unpremultiply(px: IntArray) {
        for (i in px.indices) {
            val c = px[i]
            val a = (c ushr 24) and 0xFF
            if (a == 255) continue
            if (a == 0) { px[i] = 0; continue }
            val r = ((c shr 16) and 0xFF) * 255 / a
            val g = ((c shr 8) and 0xFF) * 255 / a
            val b = (c and 0xFF) * 255 / a
            px[i] = (a shl 24) or (minOf(r, 255) shl 16) or (minOf(g, 255) shl 8) or minOf(b, 255)
        }
    }

    // ------------------------------------------------------------------ Ultra HDR gain maps

    fun gainmapOf(b: Bitmap): Any? = if (Build.VERSION.SDK_INT >= 34 && b.hasGainmap()) b.gainmap else null

    /** Re-attaches a gain map taken from the source (geometry transforms on API 34+ keep it aligned). */
    fun attachGainmap(target: Bitmap, gainmap: Any?) {
        if (Build.VERSION.SDK_INT >= 34 && gainmap is Gainmap) target.gainmap = gainmap
    }

    /** A copy of [g] whose contents are replaced by [contents] (all HDR parameters kept). */
    @RequiresApi(34)
    fun withContents(g: Gainmap, contents: Bitmap): Gainmap = Gainmap(contents).also { n ->
        val mn = g.ratioMin; val mx = g.ratioMax; val ga = g.gamma
        val es = g.epsilonSdr; val eh = g.epsilonHdr
        n.setRatioMin(mn[0], mn[1], mn[2])
        n.setRatioMax(mx[0], mx[1], mx[2])
        n.setGamma(ga[0], ga[1], ga[2])
        n.setEpsilonSdr(es[0], es[1], es[2])
        n.setEpsilonHdr(eh[0], eh[1], eh[2])
        n.displayRatioForFullHdr = g.displayRatioForFullHdr
        n.minDisplayRatioForHdrTransition = g.minDisplayRatioForHdrTransition
    }
}
