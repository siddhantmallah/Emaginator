package com.emaginator.app.imaging

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The app's own cinema-style looks, generated procedurally into Rec.709-in / Rec.709-out cubes.
 * All formulas are original; they work on display-gamma values (perceptually even steps) and share the
 * same building blocks: a monotone tone curve on luma applied hue-preserving, chroma-gated hue moves,
 * saturation with skin protection, zero-luma split toning, and a gamut-safe finish.
 */
object CinemaLooks {

    class CinemaLook internal constructor(val key: String, val name: String, val description: String, internal val fn: (FloatArray) -> Unit)

    val all: List<CinemaLook> = listOf(
        CinemaLook("cine_neutral", "Cine Neutral", "Filmic toe and shoulder, gently desaturated highlights") { c ->
            tone(c) { y -> 0.012f + (0.975f - 0.012f) * sCurve(y, 1.14f, 0.46f) }
            val y = luma(c)
            saturate(c, 0.97f * (1f - 0.35f * smooth(0.62f, 1f, y)) * (1f - 0.12f * (1f - smooth(0f, 0.18f, y))))
            finish(c)
        },
        CinemaLook("teal_orange", "Teal & Orange", "Cool teal shadows and backgrounds, warm skin and highlights") { c ->
            tone(c) { y -> 0.01f + (0.98f - 0.01f) * sCurve(y, 1.1f, 0.46f) }
            val h = hue(c); val gate = smooth(0.02f, 0.12f, chroma(c))
            val skin = bell(h, 30f, 32f)
            val cool = bell(h, 185f, 90f)
            // Greens / cyans / blues are pulled toward teal; skin hues are gathered around a healthy orange.
            rotate(c, gate * (cool * hueDiff(188f, h) * 0.35f + skin * hueDiff(28f, h) * 0.25f))
            saturate(c, 1.03f + 0.14f * cool * gate - 0.03f * skin * gate)
            val y = luma(c)
            tint(c, -0.035f, 0.012f, 0.035f, shadows(y))
            tint(c, 0.035f, 0.008f, -0.04f, highlights(y))
            finish(c)
        },
        CinemaLook("bleach_bypass", "Bleach Bypass", "Silvery, low saturation, hard contrast") { c ->
            val h = hue(c); val skin = bell(h, 28f, 30f) * smooth(0.02f, 0.12f, chroma(c))
            saturate(c, 0.48f + 0.1f * skin)
            tone(c) { y -> 0.015f + (0.985f - 0.015f) * sCurve(y, 1.38f, 0.45f) }
            val y = luma(c)
            saturate(c, 1f - 0.3f * smooth(0.6f, 1f, y))
            tint(c, -0.006f, 0f, 0.01f, shadows(y))
            finish(c)
        },
        CinemaLook("print_film", "Print Film", "Warm, dense and rich, like a projection print") { c ->
            tone(c) { y -> 0.018f + (0.97f - 0.018f) * sCurve(y, 1.2f, 0.45f) }
            val h = hue(c); val gate = smooth(0.02f, 0.12f, chroma(c))
            val red = bell(h, 2f, 24f); val yellow = bell(h, 60f, 24f); val green = bell(h, 120f, 40f)
            val blue = bell(h, 225f, 40f); val skin = bell(h, 28f, 30f)
            rotate(c, gate * (-6f * yellow - 7f * green - 9f * blue + skin * hueDiff(26f, h) * 0.2f))
            saturate(c, 1.08f + gate * (0.12f * red - 0.12f * green - 0.06f * skin))
            val y = luma(c)
            tint(c, 0.008f, 0.001f, -0.012f, 1f)
            tint(c, -0.012f, 0.006f, 0.014f, shadows(y))
            tint(c, 0.03f, 0.012f, -0.035f, highlights(y))
            finish(c)
        },
        CinemaLook("cool_night", "Cool Night", "Darker, blue-cool and quiet, faces kept natural") { c ->
            tone(c) { y -> 0.008f + (0.99f - 0.008f) * sCurve(y.pow(1.3f), 1.05f, 0.4f) }
            val h = hue(c); val gate = smooth(0.02f, 0.12f, chroma(c))
            val skin = bell(h, 28f, 30f); val green = bell(h, 120f, 50f); val yellow = bell(h, 60f, 22f)
            rotate(c, gate * 14f * green)
            saturate(c, 0.72f + gate * (0.16f * skin - 0.12f * yellow))
            val y = luma(c)
            // Faces get only a little of the blue, so they read as lit by the night rather than turned purple.
            val keep = 1f - 0.75f * skin * gate
            tint(c, -0.004f, 0f, 0.008f, keep)
            tint(c, -0.022f, -0.004f, 0.045f, shadows(y) * keep)
            tint(c, -0.008f, 0.004f, 0.01f, highlights(y) * keep)
            finish(c)
        },
        CinemaLook("soft_pastel", "Soft Pastel", "Airy and light, lifted blacks, gentle muted colour") { c ->
            tone(c) { y -> 0.07f + (0.965f - 0.07f) * sCurve(y.pow(0.9f), 0.85f, 0.5f) }
            val h = hue(c); val skin = bell(h, 28f, 30f) * smooth(0.02f, 0.12f, chroma(c))
            saturate(c, 0.74f + 0.12f * skin)
            val y = luma(c)
            tint(c, 0.008f, -0.005f, 0.015f, shadows(y))
            tint(c, 0.025f, 0.008f, -0.012f, highlights(y))
            finish(c)
        },
    )

    fun look(key: String): CinemaLook? = all.firstOrNull { it.key == key }

    /** Renders [key] into a cube of [size]³, or null for an unknown key. */
    fun build(key: String, size: Int = ColorLut.N): CubeLut? {
        val look = look(key) ?: return null
        val m = (size - 1).toFloat()
        val d = FloatArray(size * size * size * 3)
        val c = FloatArray(3)
        var i = 0
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            c[0] = r / m; c[1] = g / m; c[2] = b / m
            look.fn(c)
            d[i++] = c[0]; d[i++] = c[1]; d[i++] = c[2]
        }
        return CubeLut(look.name, size, d)
    }

    // ---- building blocks ----

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    private fun chroma(c: FloatArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))

    private fun smooth(e0: Float, e1: Float, v: Float): Float {
        val t = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Pivoted power S-curve: endpoints and [p] fixed, g > 1 adds contrast with a soft toe and shoulder. */
    private fun sCurve(x: Float, g: Float, p: Float): Float {
        val v = x.coerceIn(0f, 1f)
        return if (v < p) p * (v / p).pow(g) else 1f - (1f - p) * ((1f - v) / (1f - p)).pow(g)
    }

    /** Moves luma along [f] (monotone), scaling chroma by the mean of 1 and the brightness ratio. */
    private inline fun tone(c: FloatArray, f: (Float) -> Float) {
        val y = luma(c)
        val y1 = f(y)
        val s = 0.5f + 0.5f * (max(y1, 0f) + 0.02f) / (max(y, 0f) + 0.02f)
        for (k in 0..2) c[k] = y1 + (c[k] - y) * s
    }

    private fun saturate(c: FloatArray, k: Float) {
        val y = luma(c)
        for (i in 0..2) c[i] = y + (c[i] - y) * k
    }

    private fun hue(c: FloatArray): Float {
        val r = c[0]; val g = c[1]; val b = c[2]
        val mx = max(r, max(g, b)); val ch = chroma(c)
        if (ch < 1e-5f) return 0f
        var h = when (mx) {
            r -> 60f * (((g - b) / ch) % 6f)
            g -> 60f * ((b - r) / ch + 2f)
            else -> 60f * ((r - g) / ch + 4f)
        }
        if (h < 0f) h += 360f
        return h
    }

    /** Signed shortest angle from [from] to [to], degrees. */
    private fun hueDiff(to: Float, from: Float): Float {
        var d = to - from
        while (d > 180f) d -= 360f
        while (d < -180f) d += 360f
        return d
    }

    private fun bell(h: Float, center: Float, width: Float): Float {
        var d = abs(h - center)
        if (d > 180f) d = 360f - d
        if (d >= width) return 0f
        return 0.5f + 0.5f * cos(d / width * Math.PI.toFloat())
    }

    /** Rotates hue by [deg] (positive = toward higher hue) around the grey axis; luma-neutral greys untouched. */
    private fun rotate(c: FloatArray, deg: Float) {
        if (abs(deg) < 1e-4f) return
        val a = deg * (Math.PI.toFloat() / 180f)
        val m = (c[0] + c[1] + c[2]) / 3f
        val dr = c[0] - m; val dg = c[1] - m; val db = c[2] - m
        val k = 0.57735026f
        val co = cos(a); val si = sin(a)
        val y0 = luma(c)
        c[0] = m + dr * co + k * (db - dg) * si
        c[1] = m + dg * co + k * (dr - db) * si
        c[2] = m + db * co + k * (dg - dr) * si
        // Keep brightness where it was.
        val dy = y0 - luma(c)
        for (i in 0..2) c[i] += dy
    }

    private fun shadows(y: Float) = 1f - smooth(0.08f, 0.55f, y)
    /** Highlight weight; it fades out again just below white so the brightest whites stay neutral. */
    private fun highlights(y: Float) = smooth(0.5f, 0.9f, y) * (1f - smooth(0.93f, 0.985f, y))

    /** Adds the zero-luma part of (tr, tg, tb) × [w], faded out toward black and white so they stay neutral. */
    private fun tint(c: FloatArray, tr: Float, tg: Float, tb: Float, w: Float) {
        val y = luma(c)
        val room = min(1f, 8f * max(0f, min(y, 1f - y)))
        val ty = 0.2126f * tr + 0.7152f * tg + 0.0722f * tb
        val k = w * room
        c[0] += (tr - ty) * k; c[1] += (tg - ty) * k; c[2] += (tb - ty) * k
    }

    /** Gamut-safe finish: desaturate toward luma instead of clipping channels, then clamp. */
    private fun finish(c: FloatArray) {
        var r = c[0]; var g = c[1]; var b = c[2]
        val y = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
        val hi = max(r, max(g, b))
        if (hi > 1f && y < 1f) { val s = (1f - y) / (hi - y); r = y + (r - y) * s; g = y + (g - y) * s; b = y + (b - y) * s }
        val lo = min(r, min(g, b))
        if (lo < 0f && y > 0f) { val s = y / (y - lo); r = y + (r - y) * s; g = y + (g - y) * s; b = y + (b - y) * s }
        c[0] = r.coerceIn(0f, 1f); c[1] = g.coerceIn(0f, 1f); c[2] = b.coerceIn(0f, 1f)
    }
}
