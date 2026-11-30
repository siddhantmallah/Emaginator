package com.emaginator.app.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The per-pixel colour science, baked into a 33³ 3D LUT.
 *
 * Baking means the exact same transform drives the live camera preview (sampled by an AGSL
 * shader on Android 13+) and full-resolution processing on the CPU, so what you see is what you get.
 */
class ColorLut private constructor(val data: FloatArray) {

    /** Trilinear lookup. Inputs and outputs are 0..1 sRGB. */
    fun apply(r: Float, g: Float, b: Float, out: FloatArray) {
        val fr = r.coerceIn(0f, 1f) * M
        val fg = g.coerceIn(0f, 1f) * M
        val fb = b.coerceIn(0f, 1f) * M
        val r0 = min(fr.toInt(), M - 1); val g0 = min(fg.toInt(), M - 1); val b0 = min(fb.toInt(), M - 1)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        for (c in 0 until 3) {
            val c000 = data[idx(r0, g0, b0) + c]; val c100 = data[idx(r0 + 1, g0, b0) + c]
            val c010 = data[idx(r0, g0 + 1, b0) + c]; val c110 = data[idx(r0 + 1, g0 + 1, b0) + c]
            val c001 = data[idx(r0, g0, b0 + 1) + c]; val c101 = data[idx(r0 + 1, g0, b0 + 1) + c]
            val c011 = data[idx(r0, g0 + 1, b0 + 1) + c]; val c111 = data[idx(r0 + 1, g0 + 1, b0 + 1) + c]
            val x00 = c000 + (c100 - c000) * dr; val x10 = c010 + (c110 - c010) * dr
            val x01 = c001 + (c101 - c001) * dr; val x11 = c011 + (c111 - c011) * dr
            val y0 = x00 + (x10 - x00) * dg; val y1 = x01 + (x11 - x01) * dg
            out[c] = y0 + (y1 - y0) * db
        }
    }

    /**
     * Lays the cube out as a (N*N) x N strip: x = b * N + r, y = g.
     * Sampled with linear filtering by the preview shader.
     */
    fun toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(N * N, N, Bitmap.Config.ARGB_8888)
        val px = IntArray(N * N * N)
        for (b in 0 until N) for (g in 0 until N) for (r in 0 until N) {
            val i = idx(r, g, b)
            val ri = (data[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (data[i + 1] * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (data[i + 2] * 255f + 0.5f).toInt().coerceIn(0, 255)
            px[g * N * N + b * N + r] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        bmp.setPixels(px, 0, N * N, 0, 0, N * N, N)
        return bmp
    }

    companion object {
        const val N = 33
        private const val M = N - 1
        private fun idx(r: Int, g: Int, b: Int) = ((b * N + g) * N + r) * 3

        fun build(adj: Adjustments, grade: Grade = Grade.None): ColorLut {
            val a = adj.clamped()
            val p = Params(a, grade)
            val data = FloatArray(N * N * N * 3)
            val out = FloatArray(3)
            // Only N distinct input levels per channel: linearise them once instead of per node.
            val lin = FloatArray(N) { toLinear(it / M.toFloat()) }
            // Optional 3D LUT, applied last: encode the graded colour into the LUT's input space, sample, mix.
            val lut = grade.lut?.takeIf { it.amount > 0f }
            val cube = lut?.cube
            val enc = lut?.let { LogSpaces.Encoder.of(it.input) }
            val amount = lut?.amount?.coerceIn(0f, 1f) ?: 0f
            val tmp = FloatArray(3)
            for (b in 0 until N) for (g in 0 until N) for (r in 0 until N) {
                transform(lin[r], lin[g], lin[b], p, out)
                if (cube != null) {
                    enc!!.encode(out[0], out[1], out[2], tmp)
                    cube.sample(tmp[0], tmp[1], tmp[2], tmp)
                    for (c in 0 until 3) out[c] = (out[c] + (tmp[c] - out[c]) * amount).coerceIn(0f, 1f)
                }
                val i = idx(r, g, b)
                data[i] = out[0]; data[i + 1] = out[1]; data[i + 2] = out[2]
            }
            return ColorLut(data)
        }

        /** Pre-derived constants so the cube build is cheap. */
        private class Params(val a: Adjustments, grade: Grade) {
            // Curve tables; null = identity, skipped entirely so an untouched curve is an exact no-op.
            val master = grade.curves.master.table()
            val curveR = grade.curves.red.table()
            val curveG = grade.curves.green.table()
            val curveB = grade.curves.blue.table()

            /** HSL shifts as (hue, saturation, luminance) per [HueBand], or null when HSL is untouched. */
            val hsl: FloatArray? = if (grade.hsl.isIdentity) null else FloatArray(BANDS * 3).also { t ->
                for (band in HueBand.entries) {
                    val s = grade.hsl[band]
                    t[band.ordinal * 3] = s.hue.coerceIn(-1f, 1f)
                    t[band.ordinal * 3 + 1] = s.saturation.coerceIn(-1f, 1f)
                    t[band.ordinal * 3 + 2] = s.luminance.coerceIn(-1f, 1f)
                }
            }

            val n = a.natural
            val warm = a.warmth + 0.035f * n
            val wr = 1f + 0.20f * warm + 0.04f * a.tint
            val wg = 1f - 0.09f * a.tint
            val wb = 1f - 0.20f * warm + 0.04f * a.tint
            val wNorm = 1f / (0.2126f * wr + 0.7152f * wg + 0.0722f * wb)
            val expGain = 2f.pow(a.exposure * 2f)
            /** Largest linear value a channel can reach after white balance and exposure. */
            val peak = max(wr, max(wg, wb)) * wNorm * expGain
            val blackPoint = -0.09f * a.blacks
            val whitePoint = 1f - 0.12f * a.whites
            val gammaC = 1f + (a.contrast + 0.08f * n) * 0.85f
            val fade = a.fade
            val sat = 1f + a.saturation
            val vib = a.vibrance + 0.02f * n
            val mono = a.mono
            val mr = 0.2126f + (0.70f - 0.2126f) * a.monoFilter
            val mg = 0.7152f + (0.27f - 0.7152f) * a.monoFilter
            val mb = 1f - mr - mg
        }

        private fun toLinear(c: Float): Float =
            if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

        private fun toGamma(c: Float): Float {
            val x = max(c, 0f)
            return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
        }

        /**
         * A [ToneCurve] sampled into [CURVE_SIZE] + 1 entries so the cube build never runs the spline per node.
         * Outside 0..1 (step 4 can overshoot a little) it continues with slope 1, so nothing is clipped here.
         */
        private class CurveTable(c: ToneCurve) {
            private val t = FloatArray(CURVE_SIZE + 1) { c.eval(it / CURVE_SIZE.toFloat()) }

            fun eval(x: Float): Float {
                if (x <= 0f) return t[0] + x
                if (x >= 1f) return t[CURVE_SIZE] + (x - 1f)
                val f = x * CURVE_SIZE
                val i = min(f.toInt(), CURVE_SIZE - 1)
                return t[i] + (t[i + 1] - t[i]) * (f - i)
            }
        }

        private const val CURVE_SIZE = 1024
        private fun ToneCurve.table(): CurveTable? = if (isIdentity) null else CurveTable(this)

        private val BANDS = HueBand.entries.size
        /** Largest HSL hue rotation: 30° in radians. */
        private const val HSL_MAX_HUE = 0.5235988f
        private const val LN2 = 0.6931472f
        /** Chroma below which HSL does nothing: a little over one cube step (1 / (N − 1)). */
        private const val HSL_GATE0 = 0.036f

        /** Band centre hues in ascending order, closed with the first band again at +360°. */
        private val BAND_HUES = FloatArray(BANDS + 1) { if (it < BANDS) HueBand.entries[it].hue else HueBand.entries[0].hue + 360f }

        private fun smoothstep(e0: Float, e1: Float, v: Float): Float {
            val t = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        /**
         * Smooth shoulder: identity below [t], maps [t, peak] onto [t, 1] with slope 1 at [t] (no kink)
         * and exactly 1 at [peak]. Monotonic for any peak > t.
         */
        internal fun shoulderForTest(x: Float, t: Float, peak: Float) = shoulder(x, t, peak)

        private fun shoulder(x: Float, t: Float, peak: Float): Float {
            if (x <= t) return x
            if (peak <= 1f) return min(x, 1f)
            val k = (peak - t) / (1f - t)            // > 1: how much the top has to be squeezed
            val u = ((x - t) / (peak - t)).coerceIn(0f, 1f)
            return t + (1f - t) * (1f - (1f - u).pow(k))
        }

        /** Pivoted contrast curve; g > 1 adds contrast, g < 1 flattens. Endpoints fixed, monotonic. */
        private fun contrastCurve(x: Float, g: Float): Float {
            val p = 0.46f
            val v = x.coerceIn(0f, 1f)
            return if (v < p) p * (v / p).pow(g) else 1f - (1f - p) * ((1f - v) / (1f - p)).pow(g)
        }

        private fun bell(h: Float, center: Float, width: Float): Float {
            var d = abs(h - center)
            if (d > 180f) d = 360f - d
            if (d >= width) return 0f
            val t = d / width
            return 0.5f + 0.5f * cos(t * Math.PI.toFloat())
        }

        /** The colour transform for one node; inputs are already linear-light (see [build]). */
        private fun transform(rLin: Float, gLin: Float, bLin: Float, p: Params, out: FloatArray) {
            val a = p.a
            // 1. White balance + exposure in linear light.
            var r = rLin * p.wr * p.wNorm * p.expGain
            var g = gLin * p.wg * p.wNorm * p.expGain
            var b = bLin * p.wb * p.wNorm * p.expGain

            // 2. Film-like highlight roll-off instead of a hard clip. It only compresses the range that
            //    exposure / white balance push past 1, so the brightest possible input still lands on pure
            //    white, and with nothing pushed past 1 it does nothing at all (neutral stays neutral).
            val m = max(r, max(g, b))
            if (p.peak > 1f) {
                val t = 0.90f - 0.05f * p.n
                if (m > t) {
                    val s = shoulder(m, t, p.peak) / m
                    r *= s; g *= s; b *= s
                }
            }

            // 3. Back to display gamma.
            r = toGamma(r); g = toGamma(g); b = toGamma(b)

            // 4. Tone curve on luma (levels → contrast), applied hue-preserving.
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            var y1 = (y - p.blackPoint) / (p.whitePoint - p.blackPoint)
            y1 = contrastCurve(y1, p.gammaC)
            val ratio = if (y > 1e-4f) y1 / y else 1f
            val mixR = 0.5f * (r * ratio) + 0.5f * (r + y1 - y)
            val mixG = 0.5f * (g * ratio) + 0.5f * (g + y1 - y)
            val mixB = 0.5f * (b * ratio) + 0.5f * (b + y1 - y)
            r = mixR; g = mixG; b = mixB

            // 4b. Tone curves (display gamma, after levels/contrast so the curve edits what the user sees).
            //     The master curve runs on luma and is applied like step 4: brightness moves by the curve while
            //     chroma scales by the mean of 1 and the brightness ratio. Applying it to R, G and B separately
            //     (the Photoshop way) would make an S-curve visibly boost saturation and pull hues (skin toward
            //     red/yellow); a pure ratio would over-saturate lifted colours and amplify colour noise near
            //     black. The small offset in the ratio keeps near-black pixels from being blown up when the
            //     curve lifts the blacks. The per-channel curves then act on each channel on purpose.
            val mc = p.master
            if (mc != null) {
                val yc = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val yo = mc.eval(yc)
                val s = 0.5f + 0.5f * (max(yo, 0f) + 0.02f) / (max(yc, 0f) + 0.02f)
                r = yo + (r - yc) * s; g = yo + (g - yc) * s; b = yo + (b - yc) * s
            }
            p.curveR?.let { r = it.eval(r) }
            p.curveG?.let { g = it.eval(g) }
            p.curveB?.let { b = it.eval(b) }

            // 5. Hue-aware colour: natural rendering, vibrance, saturation, per-colour HSL.
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val chroma = mx - mn
            var hue = 0f
            if (chroma > 1e-5f) {
                hue = when (mx) {
                    r -> 60f * (((g - b) / chroma) % 6f)
                    g -> 60f * ((b - r) / chroma + 2f)
                    else -> 60f * ((r - g) / chroma + 4f)
                }
                if (hue < 0f) hue += 360f
            }
            val skin = bell(hue, 25f, 28f)
            val green = bell(hue, 105f, 45f)
            val yellow = bell(hue, 58f, 16f)
            val blue = bell(hue, 218f, 35f)
            val red = bell(hue, 355f, 18f)
            val n = p.n

            var yl = 0.2126f * r + 0.7152f * g + 0.0722f * b
            var dr = r - yl; var dg = g - yl; var db = b - yl

            // Per-colour HSL. The pixel's hue falls between two neighbouring band centres; their shifts are
            // cross-faded with a smoothstep of the position between them, so every hue gets weights that sum
            // to exactly 1, a band centre gets its own band only, and there are no seams. The result is gated
            // by chroma so neutrals (whose hue is just noise) are never touched: hue and saturation fade in
            // quickly (both scale with chroma anyway), luminance over a wider range.
            var hslAngle = 0f
            var hslSat = 1f
            var hslGain = 1f
            val bands = p.hsl
            if (bands != null && chroma > 1e-5f) {
                var i = 0
                while (i < BANDS - 1 && hue >= BAND_HUES[i + 1]) i++
                val j = (i + 1) % BANDS
                val s = smoothstep(BAND_HUES[i], BAND_HUES[i + 1], hue)
                val bh = bands[i * 3] + (bands[j * 3] - bands[i * 3]) * s
                val bs = bands[i * 3 + 1] + (bands[j * 3 + 1] - bands[i * 3 + 1]) * s
                val bl = bands[i * 3 + 2] + (bands[j * 3 + 2] - bands[i * 3 + 2]) * s
                // The gates start just above one cube step of chroma (1/32): a grey pixel only interpolates
                // nodes on or one step off the grey axis, so greys come out exactly as without HSL.
                val gateHs = smoothstep(HSL_GATE0, 0.09f, chroma)
                val gateL = smoothstep(HSL_GATE0, 0.25f, chroma)
                hslAngle = bh * gateHs * HSL_MAX_HUE
                hslSat = 1f + bs * gateHs
                // ±1 EV in linear light; scaling gamma-encoded RGB by k scales linear light by ~k^2.4,
                // and scaling all three channels together keeps the hue.
                if (bl != 0f) hslGain = exp(bl * gateL * (LN2 / 2.4f))
            }

            // Natural: calmer greens, cleaner yellows, deeper blues, smooth skin.
            val hueShift = n * (5f * green - 2f * skin) * (Math.PI.toFloat() / 180f) + hslAngle
            if (hueShift != 0f && chroma > 1e-5f) {
                // Rodrigues rotation around the grey axis.
                val k = 0.57735026f
                val c = cos(hueShift); val s = sin(hueShift)
                val dot = k * (dr + dg + db)
                val cxR = k * (db - dg); val cxG = k * (dr - db); val cxB = k * (dg - dr)
                val nr = dr * c + cxR * s + k * dot * (1 - c)
                val ng = dg * c + cxG * s + k * dot * (1 - c)
                val nb = db * c + cxB * s + k * dot * (1 - c)
                dr = nr; dg = ng; db = nb
            }
            val naturalSat = 1f + n * (-0.12f * green - 0.06f * yellow + 0.10f * blue - 0.05f * skin + 0.04f * red)
            yl += n * (0.025f * skin - 0.045f * blue - 0.015f * green) * min(1f, chroma * 3f)

            val satNow = min(1f, chroma * 1.6f)
            val vib = p.vib * (1f - satNow) * (1f - 0.65f * skin)
            var satTotal = max(0f, p.sat * (1f + vib) * naturalSat)
            if (hslSat < 1f) {
                satTotal *= hslSat
            } else if (hslSat > 1f && satTotal > 0f) {
                // Gamut-safe boost: the extra saturation approaches, but never passes, the largest scale that
                // keeps every channel inside 0..1, with a soft knee so nothing flattens into a plateau.
                var kMax = Float.MAX_VALUE
                if (dr > 1e-6f) kMax = min(kMax, (1f - yl) / dr) else if (dr < -1e-6f) kMax = min(kMax, -yl / dr)
                if (dg > 1e-6f) kMax = min(kMax, (1f - yl) / dg) else if (dg < -1e-6f) kMax = min(kMax, -yl / dg)
                if (db > 1e-6f) kMax = min(kMax, (1f - yl) / db) else if (db < -1e-6f) kMax = min(kMax, -yl / db)
                val want = satTotal * (hslSat - 1f)
                val room = kMax - satTotal
                if (room > 0f) satTotal += if (room > 1e6f) want else room * (1f - exp(-want / room))
            }
            r = (yl + dr * satTotal) * hslGain; g = (yl + dg * satTotal) * hslGain; b = (yl + db * satTotal) * hslGain

            // 6. Monochrome with optional red filter.
            if (p.mono > 0f) {
                val mY = (p.mr * r + p.mg * g + p.mb * b)
                r += (mY - r) * p.mono; g += (mY - g) * p.mono; b += (mY - b) * p.mono
            }

            // 6b. X-ray: inverted luminance rendered like a radiograph on a light box.
            if (p.a.xray > 0f) {
                val yx = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                var v = 1f - yx
                v = v * v * (3f - 2f * v)          // punchier mid-tones
                v = v.pow(0.85f)
                val xr = v * 0.62f + v * v * 0.25f
                val xg = v * 0.86f + v * v * 0.12f
                val xb = v * 1.0f
                val k = p.a.xray
                r += (xr - r) * k; g += (xg - g) * k; b += (xb - b) * k
            }

            // 7. Fade: lifted blacks, softened whites.
            if (p.fade > 0f) {
                val k = 1f - 0.14f * p.fade; val o = 0.075f * p.fade
                r = r * k + o; g = g * k + o; b = b * k + o
            }

            // 8. Gamut-safe clip: desaturate toward luma rather than clipping channels.
            val y2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val hi = max(r, max(g, b))
            if (hi > 1f && y2 < 1f) {
                val s = (1f - y2) / (hi - y2)
                r = y2 + (r - y2) * s; g = y2 + (g - y2) * s; b = y2 + (b - y2) * s
            }
            val lo = min(r, min(g, b))
            if (lo < 0f && y2 > 0f) {
                val s = y2 / (y2 - lo)
                r = y2 + (r - y2) * s; g = y2 + (g - y2) * s; b = y2 + (b - y2) * s
            }
            out[0] = r.coerceIn(0f, 1f); out[1] = g.coerceIn(0f, 1f); out[2] = b.coerceIn(0f, 1f)
        }

        @Suppress("unused")
        private fun len(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
    }
}
