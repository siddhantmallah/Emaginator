package com.emaginator.app.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-frame night merge.
 *
 * Every frame is aligned to the first (coarse-to-fine translation search on luminance, refined to a
 * fraction of a pixel at full resolution and resampled bilinearly) and
 * averaged per pixel with ghost rejection: pixels that differ from the reference by more than
 * the expected noise (something moved) are left out. N frames cut noise by about √N, which is
 * what lets the night tone curve lift shadows hard without turning them to mush.
 */
object NightMerge {

    suspend fun merge(frames: List<ByteArray>, onProgress: (Int) -> Unit = {}): Bitmap? = withContext(Dispatchers.Default) {
        if (frames.isEmpty()) return@withContext null
        val opts = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (Build.VERSION.SDK_INT >= 26) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val canvas = BitmapFactory.decodeByteArray(frames[0], 0, frames[0].size, opts) ?: return@withContext null
        val w = canvas.width; val h = canvas.height; val n = w * h
        if (frames.size == 1) return@withContext canvas

        val px = IntArray(n)
        canvas.getPixels(px, 0, w, 0, 0, w, h)

        // Reference: luminance + running sums (2× weights so half-weights stay integral).
        val refL = ByteArray(n)
        val sr = ShortArray(n); val sg = ShortArray(n); val sb = ShortArray(n)
        val cnt = ByteArray(n)
        for (i in 0 until n) {
            val c = px[i]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            refL[i] = lum(r, g, b).toByte()
            sr[i] = (r * 2).toShort(); sg[i] = (g * 2).toShort(); sb[i] = (b * 2).toShort()
            cnt[i] = 2
        }
        val ref8 = downLuma(refL, w, h, 8)
        val ref2 = downLuma(refL, w, h, 2)
        onProgress(1)

        for (f in 1 until frames.size) {
            opts.inBitmap = canvas
            val frame = runCatching { BitmapFactory.decodeByteArray(frames[f], 0, frames[f].size, opts) }.getOrNull()
            if (frame == null || frame.width != w || frame.height != h) { onProgress(f + 1); continue }
            frame.getPixels(px, 0, w, 0, 0, w, h)

            val fL = ByteArray(n) { val c = px[it]; lum((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte() }
            val (sdx, sdy) = align(refL, ref8, ref2, fL, w, h)
            // The shift is fractional: each frame pixel is read bilinearly from its four neighbours, with
            // fixed-point weights (summing to 65536) that are the same for the whole frame.
            val ix = floor(sdx).toInt(); val iy = floor(sdy).toInt()
            val wx1 = ((sdx - ix) * 256f + 0.5f).toInt(); val wx0 = 256 - wx1
            val wy1 = ((sdy - iy) * 256f + 0.5f).toInt(); val wy0 = 256 - wy1
            val w00 = wx0 * wy0; val w10 = wx1 * wy0; val w01 = wx0 * wy1; val w11 = wx1 * wy1

            ImageEngine.parallelRows(h) { y0, y1 ->
                for (y in y0 until y1) {
                    val yy = y + iy
                    if (yy < 0 || yy >= h) continue
                    val r0 = yy * w
                    val r1 = min(yy + 1, h - 1) * w
                    for (x in 0 until w) {
                        val xx = x + ix
                        if (xx < 0 || xx >= w) continue
                        val xx1 = min(xx + 1, w - 1)
                        val j00 = r0 + xx; val j10 = r0 + xx1; val j01 = r1 + xx; val j11 = r1 + xx1
                        val i = y * w + x
                        val rl = refL[i].toInt() and 0xFF
                        val fl = (w00 * (fL[j00].toInt() and 0xFF) + w10 * (fL[j10].toInt() and 0xFF) +
                            w01 * (fL[j01].toInt() and 0xFF) + w11 * (fL[j11].toInt() and 0xFF) + 32768) shr 16
                        val d = abs(fl - rl)
                        // Expected noise grows with brightness (shot noise).
                        val t = 9 + rl / 9
                        val wgt = when { d <= t -> 2; d <= 2 * t -> 1; else -> 0 }
                        if (wgt == 0) continue
                        val c00 = px[j00]; val c10 = px[j10]; val c01 = px[j01]; val c11 = px[j11]
                        val r = (w00 * ((c00 shr 16) and 0xFF) + w10 * ((c10 shr 16) and 0xFF) +
                            w01 * ((c01 shr 16) and 0xFF) + w11 * ((c11 shr 16) and 0xFF) + 32768) shr 16
                        val g = (w00 * ((c00 shr 8) and 0xFF) + w10 * ((c10 shr 8) and 0xFF) +
                            w01 * ((c01 shr 8) and 0xFF) + w11 * ((c11 shr 8) and 0xFF) + 32768) shr 16
                        val b = (w00 * (c00 and 0xFF) + w10 * (c10 and 0xFF) +
                            w01 * (c01 and 0xFF) + w11 * (c11 and 0xFF) + 32768) shr 16
                        sr[i] = (sr[i] + r * wgt).toShort()
                        sg[i] = (sg[i] + g * wgt).toShort()
                        sb[i] = (sb[i] + b * wgt).toShort()
                        cnt[i] = (cnt[i] + wgt).toByte()
                    }
                }
            }
            onProgress(f + 1)
        }

        for (i in 0 until n) {
            val k = cnt[i].toInt()
            // The average carries sub-8-bit precision that the night tone lift would otherwise turn into
            // banding in dark skies; a little ordered noise when rounding keeps those gradients smooth.
            val d = BAYER[((i / w) and 3) * 4 + ((i % w) and 3)]
            val kf = k.toFloat()
            val r = (sr[i].toInt() / kf + d).toInt()
            val g = (sg[i].toInt() / kf + d).toInt()
            val b = (sb[i].toInt() / kf + d).toInt()
            px[i] = (0xFF shl 24) or (min(255, r) shl 16) or (min(255, g) shl 8) or min(255, b)
        }
        canvas.setPixels(px, 0, w, 0, 0, w, h)
        canvas
    }

    private fun lum(r: Int, g: Int, b: Int) = (r * 54 + g * 183 + b * 19) shr 8

    /** 4×4 ordered-dither thresholds in [0, 1): rounding offsets that average to 0.5 (plain rounding). */
    private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5).map { (it + 0.5f) / 16f }.toFloatArray()

    internal fun downLuma(l: ByteArray, w: Int, h: Int, f: Int): IntArray {
        val dw = w / f; val dh = h / f
        val out = IntArray(dw * dh)
        for (y in 0 until dh) for (x in 0 until dw) {
            var s = 0
            for (j in 0 until f) {
                val row = (y * f + j) * w + x * f
                for (i in 0 until f) s += l[row + i].toInt() and 0xFF
            }
            out[y * dw + x] = s / (f * f)
        }
        return out
    }

    /**
     * Shift (dx, dy) in pixels, fractional, such that frame pixel (x + dx, y + dy) shows what reference
     * pixel (x, y) does. Coarse to fine: ±14 px at 1/8 scale, ±5 at 1/2, then ±2 at full resolution with a
     * sub-pixel fit. Half scale alone is only good to ±1 px, which is enough to smear fine detail when averaged.
     * [ref8] and [ref2] are [refL] downscaled by 8 and 2 ([downLuma]).
     */
    internal fun align(refL: ByteArray, ref8: IntArray, ref2: IntArray, fL: ByteArray, w: Int, h: Int): Pair<Float, Float> {
        val f8 = downLuma(fL, w, h, 8)
        val (cx, cy) = search(ref8, f8, w / 8, h / 8, 0, 0, 14)
        val f2 = downLuma(fL, w, h, 2)
        val (fx, fy) = search(ref2, f2, w / 2, h / 2, cx * 4, cy * 4, 5)
        return refine(refL, fL, w, h, fx * 2, fy * 2, 2)
    }

    /**
     * Full-resolution refinement within ±[range] px of ([sx], [sy]). The cost is the mean squared difference
     * of 2×2-summed luma (summing tames per-pixel noise) on a sparse grid. Squared rather than absolute
     * difference because near its minimum it is close to a parabola, so a parabola through the best shift and
     * its two neighbours, per axis, gives the sub-pixel part.
     */
    internal fun refine(ref: ByteArray, img: ByteArray, w: Int, h: Int, sx: Int, sy: Int, range: Int): Pair<Float, Float> {
        val reach = range + 1 // the parabola also needs the neighbours of the best shift
        val margin = reach + max(abs(sx), abs(sy)) + 1
        val step = max(2, min(w, h) / 320)
        if (w - 2 * margin < 4 * step || h - 2 * margin < 4 * step) return sx.toFloat() to sy.toFloat()
        val side = 2 * reach + 1
        val cost = DoubleArray(side * side)
        for (oy in -reach..reach) for (ox in -reach..reach) {
            val dx = sx + ox; val dy = sy + oy
            var s = 0L; var c = 0
            var y = margin
            while (y < h - margin - 1) {
                val ry = y * w
                val iy = (y + dy) * w + dx
                var x = margin
                while (x < w - margin - 1) {
                    val a = (ref[ry + x].toInt() and 0xFF) + (ref[ry + x + 1].toInt() and 0xFF) +
                        (ref[ry + w + x].toInt() and 0xFF) + (ref[ry + w + x + 1].toInt() and 0xFF)
                    val j = iy + x
                    val b = (img[j].toInt() and 0xFF) + (img[j + 1].toInt() and 0xFF) +
                        (img[j + w].toInt() and 0xFF) + (img[j + w + 1].toInt() and 0xFF)
                    val d = a - b
                    s += d * d; c++
                    x += step
                }
                y += step
            }
            cost[(oy + reach) * side + ox + reach] = if (c > 0) s.toDouble() / c else Double.MAX_VALUE
        }
        fun at(ox: Int, oy: Int) = cost[(oy + reach) * side + ox + reach]
        var bx = 0; var by = 0; var best = Double.MAX_VALUE
        for (oy in -range..range) for (ox in -range..range) {
            if (at(ox, oy) < best) { best = at(ox, oy); bx = ox; by = oy }
        }
        // Fit a 2-D quadratic to the 3×3 costs around the best shift and take its minimum. Fitting each axis
        // on its own is biased whenever the scene has diagonal structure (the cost valley is then tilted).
        val gx = (at(bx + 1, by) - at(bx - 1, by)) / 2
        val gy = (at(bx, by + 1) - at(bx, by - 1)) / 2
        val hxx = at(bx + 1, by) + at(bx - 1, by) - 2 * best
        val hyy = at(bx, by + 1) + at(bx, by - 1) - 2 * best
        val hxy = (at(bx + 1, by + 1) - at(bx + 1, by - 1) - at(bx - 1, by + 1) + at(bx - 1, by - 1)) / 4
        val det = hxx * hyy - hxy * hxy
        var subX = 0.0; var subY = 0.0
        if (hxx > 0 && hyy > 0 && det > 1e-9 * hxx * hyy) {
            subX = (-(hyy * gx - hxy * gy) / det).coerceIn(-0.5, 0.5)
            subY = (-(hxx * gy - hxy * gx) / det).coerceIn(-0.5, 0.5)
        } else {
            // No clear 2-D minimum (e.g. a single straight edge): per-axis parabolas where they are curved.
            if (hxx > 0) subX = (-gx / hxx).coerceIn(-0.5, 0.5)
            if (hyy > 0) subY = (-gy / hyy).coerceIn(-0.5, 0.5)
        }
        return (sx + bx + subX.toFloat()) to (sy + by + subY.toFloat())
    }

    /** Best integer shift (frame→ref) within ±[range] around ([sx],[sy]), by mean absolute difference on a sparse grid. */
    private fun search(ref: IntArray, img: IntArray, w: Int, h: Int, sx: Int, sy: Int, range: Int): Pair<Int, Int> {
        var best = Long.MAX_VALUE; var bx = sx; var by = sy
        val margin = range + max(abs(sx), abs(sy)) + 1
        val step = max(1, min(w, h) / 160)
        for (dy in sy - range..sy + range) for (dx in sx - range..sx + range) {
            var s = 0L; var c = 0
            var y = margin
            while (y < h - margin) {
                var x = margin
                val ry = y * w; val iy = (y + dy) * w
                while (x < w - margin) {
                    s += abs(ref[ry + x] - img[iy + x + dx]); c++
                    x += step
                }
                y += step
            }
            if (c > 0) {
                val score = s * 1000 / c
                if (score < best) { best = score; bx = dx; by = dy }
            }
        }
        return bx to by
    }
}
