package com.emaginator.app.imaging

import androidx.compose.runtime.Immutable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One point of a tone curve, both coordinates 0..1 (input → output, display-gamma values). */
@Immutable
data class CurvePoint(val x: Float, val y: Float)

/**
 * A tone curve through [points] (sorted by x, first at x = 0, last at x = 1), drawn as a smooth monotone
 * cubic (Fritsch–Carlson), so it never overshoots or folds back between points.
 */
@Immutable
data class ToneCurve(val points: List<CurvePoint> = IDENTITY) {
    val isIdentity get() = points.all { kotlin.math.abs(it.x - it.y) < 1e-4f }

    /** Output for input [x] (0..1). */
    fun eval(x: Float): Float {
        val p = points
        if (p.size < 2) return x
        val v = x.coerceIn(0f, 1f)
        if (v <= p.first().x) return p.first().y
        if (v >= p.last().x) return p.last().y
        var k = 0
        while (k < p.size - 2 && v > p[k + 1].x) k++
        val m = tangents
        val x0 = p[k].x; val x1 = p[k + 1].x
        val h = x1 - x0
        if (h <= 1e-6f) return p[k].y
        val t = (v - x0) / h
        val t2 = t * t; val t3 = t2 * t
        val y = (2 * t3 - 3 * t2 + 1) * p[k].y + (t3 - 2 * t2 + t) * h * m[k] +
            (-2 * t3 + 3 * t2) * p[k + 1].y + (t3 - t2) * h * m[k + 1]
        return y.coerceIn(0f, 1f)
    }

    /** Monotone-preserving tangents (Fritsch–Carlson). */
    private val tangents: FloatArray by lazy {
        val p = points
        val n = p.size
        val d = FloatArray(max(0, n - 1)) { i -> (p[i + 1].y - p[i].y) / max(1e-6f, p[i + 1].x - p[i].x) }
        val m = FloatArray(n)
        if (n < 2) return@lazy m
        m[0] = d[0]; m[n - 1] = d[n - 2]
        for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2f
        for (i in 0 until n - 1) {
            if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f; continue }
            val a = m[i] / d[i]; val b = m[i + 1] / d[i]
            val s = a * a + b * b
            if (s > 9f) {
                val t = 3f / sqrt(s)
                m[i] = t * a * d[i]; m[i + 1] = t * b * d[i]
            }
        }
        m
    }

    /** A copy with a point added at [x] on the current curve (kept sorted). */
    fun withPointAt(x: Float): ToneCurve {
        val nx = x.coerceIn(0.01f, 0.99f)
        if (points.any { kotlin.math.abs(it.x - nx) < 0.03f }) return this
        return ToneCurve((points + CurvePoint(nx, eval(nx))).sortedBy { it.x })
    }

    /** Moves point [i]; ends stay at x = 0 / x = 1 and inner points stay between their neighbours. */
    fun moved(i: Int, x: Float, y: Float): ToneCurve {
        if (i !in points.indices) return this
        val lo = if (i == 0) 0f else points[i - 1].x + 0.02f
        val hi = if (i == points.lastIndex) 1f else points[i + 1].x - 0.02f
        val nx = when (i) { 0 -> 0f; points.lastIndex -> 1f; else -> x.coerceIn(lo, max(lo, hi)) }
        return ToneCurve(points.toMutableList().also { it[i] = CurvePoint(nx, y.coerceIn(0f, 1f)) })
    }

    /** Removes an inner point (the end points can't be removed). */
    fun without(i: Int): ToneCurve =
        if (i <= 0 || i >= points.lastIndex) this else ToneCurve(points.filterIndexed { k, _ -> k != i })

    companion object {
        val IDENTITY = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
    }
}

/** Master (all channels) plus per-channel curves. The master curve is applied first. */
@Immutable
data class Curves(
    val master: ToneCurve = ToneCurve(),
    val red: ToneCurve = ToneCurve(),
    val green: ToneCurve = ToneCurve(),
    val blue: ToneCurve = ToneCurve(),
) {
    val isIdentity get() = master.isIdentity && red.isIdentity && green.isIdentity && blue.isIdentity
}

/** The eight colour ranges the HSL panel works on; [hue] is the centre in degrees. */
enum class HueBand(val label: String, val hue: Float, val swatch: Long) {
    Red("Red", 0f, 0xFFE5484D),
    Orange("Orange", 30f, 0xFFF76B15),
    Yellow("Yellow", 58f, 0xFFFFC53D),
    Green("Green", 115f, 0xFF46A758),
    Aqua("Aqua", 180f, 0xFF12A594),
    Blue("Blue", 220f, 0xFF0090FF),
    Purple("Purple", 275f, 0xFF8E4EC6),
    Magenta("Magenta", 320f, 0xFFD6409F),
}

/**
 * Shift for one colour range, each -1..1. [hue] moves the colour toward its neighbours (±30° at the
 * ends), [saturation] scales its chroma (-1 removes it, +1 doubles it), [luminance] darkens / brightens
 * it (about ±1 EV) without touching neutral greys.
 */
@Immutable
data class HslShift(val hue: Float = 0f, val saturation: Float = 0f, val luminance: Float = 0f) {
    val isIdentity get() = hue == 0f && saturation == 0f && luminance == 0f
}

@Immutable
data class Hsl(val bands: List<HslShift> = List(HueBand.entries.size) { HslShift() }) {
    val isIdentity get() = bands.all { it.isIdentity }
    operator fun get(b: HueBand) = bands.getOrElse(b.ordinal) { HslShift() }
    fun with(b: HueBand, s: HslShift) = Hsl(bands.toMutableList().also { while (it.size < HueBand.entries.size) it += HslShift(); it[b.ordinal] = s })
}

/**
 * Colour grading that goes into the colour table on top of [Adjustments]: tone curves, HSL and, last,
 * an optional 3D LUT ([lut], mixed in by its amount).
 */
@Immutable
data class Grade(val curves: Curves = Curves(), val hsl: Hsl = Hsl(), val lut: AppliedLut? = null) {
    val isIdentity get() = curves.isIdentity && hsl.isIdentity && (lut == null || lut.amount <= 0f)

    companion object { val None = Grade() }
}

/**
 * Where a local edit applies, in 0..1 coordinates of the edited (cropped) picture.
 * Every shape can be inverted (the edit then applies everywhere except the shape).
 */
@Immutable
sealed interface MaskShape {
    val invert: Boolean

    /**
     * Ellipse centred at ([cx], [cy]) with radii [rx], [ry] (fractions of width / height). Full strength
     * inside the inner (1 − [feather]) part of the ellipse, fading smoothly to nothing at its edge.
     */
    data class Radial(
        val cx: Float = 0.5f, val cy: Float = 0.5f, val rx: Float = 0.25f, val ry: Float = 0.25f,
        val feather: Float = 0.5f, override val invert: Boolean = false,
    ) : MaskShape

    /** Graduated filter: full strength on the ([x0], [y0]) side, fading to nothing at ([x1], [y1]). */
    data class Linear(
        val x0: Float = 0.5f, val y0: Float = 0.15f, val x1: Float = 0.5f, val y1: Float = 0.55f,
        override val invert: Boolean = false,
    ) : MaskShape

    /** The main subject found by on-device segmentation; inverted = the background. */
    data class Subject(override val invert: Boolean = false) : MaskShape

    companion object {
        /** Mask weight 0..1 at ([x], [y]) for the geometric shapes (Subject is sampled from its mask). */
        fun weight(s: MaskShape, x: Float, y: Float, aspect: Float): Float {
            val w = when (s) {
                is Radial -> {
                    val dx = (x - s.cx) / max(1e-4f, s.rx)
                    val dy = (y - s.cy) / max(1e-4f, s.ry)
                    val d = sqrt(dx * dx + dy * dy)
                    val inner = 1f - s.feather.coerceIn(0.01f, 1f)
                    1f - smooth(inner, 1f, d)
                }
                is Linear -> {
                    // Distance along the gradient direction, in pixel-proportional units ([aspect] = w / h).
                    val vx = (s.x1 - s.x0) * aspect; val vy = s.y1 - s.y0
                    val len2 = vx * vx + vy * vy
                    if (len2 < 1e-8f) 0f else {
                        val t = (((x - s.x0) * aspect) * vx + (y - s.y0) * vy) / len2
                        1f - smooth(0f, 1f, t)
                    }
                }
                is Subject -> 0f
            }
            return if (s.invert) 1f - w else w
        }

        private fun smooth(e0: Float, e1: Float, v: Float): Float {
            val t = ((v - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}

/**
 * An adjustment applied through a mask. Only the tonal / colour fields of [adj] are used:
 * exposure, contrast, highlights, shadows, whites, blacks, saturation, vibrance, warmth, tint, clarity.
 */
@Immutable
data class LocalEdit(val id: Int, val shape: MaskShape, val adj: Adjustments = Adjustments.None, val amount: Float = 1f) {
    /** The local controls only; anything else in [adj] is ignored. */
    val local: Adjustments get() = Adjustments(
        exposure = adj.exposure, contrast = adj.contrast, highlights = adj.highlights, shadows = adj.shadows,
        whites = adj.whites, blacks = adj.blacks, saturation = adj.saturation, vibrance = adj.vibrance,
        warmth = adj.warmth, tint = adj.tint, clarity = adj.clarity,
    )
    val isIdentity get() = local == Adjustments.None || amount <= 0f
}

internal fun clamp01(v: Float) = min(1f, max(0f, v))
