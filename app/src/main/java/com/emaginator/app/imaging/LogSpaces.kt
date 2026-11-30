package com.emaginator.app.imaging

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/** The colour encoding an imported LUT expects at its input. LUT outputs are always display Rec.709 / sRGB. */
enum class LutInput(val label: String) {
    Rec709("Rec.709 / sRGB"),
    LogC3("LogC3 · AWG3"),
    LogC4("LogC4 · AWG4"),
    Log3G10("Log3G10 · RWG"),
    SLog3("S-Log3 · S-Gamut3.Cine"),
}

/**
 * Display sRGB → camera log encodings, so a phone picture can be fed to a LUT built for log footage.
 *
 * Chain: sRGB EOTF (display white 1.0 = scene-linear 1.0, so 18 % grey stays 0.18) → 3×3 matrix from
 * linear Rec.709 to the camera gamut → the camera's published log curve. All gamuts here are D65, so
 * the matrix maps white to white with no chromatic adaptation.
 *
 * The RGB→XYZ matrices are derived at init from each gamut's published primaries / white point (the
 * standard SMPTE RP 177 construction); tests compare them with the vendors' published matrices.
 */
object LogSpaces {

    /** Published CIE xy chromaticities of R, G, B and the white point. */
    class Primaries(
        val rx: Double, val ry: Double, val gx: Double, val gy: Double,
        val bx: Double, val by: Double, val wx: Double = 0.3127, val wy: Double = 0.3290,
    )

    /** ITU-R BT.709 / IEC 61966-2-1 sRGB. */
    val REC709 = Primaries(0.64, 0.33, 0.30, 0.60, 0.15, 0.06)
    /** ARRI Wide Gamut 3 (ALEXA LogC3 colour space). */
    val AWG3 = Primaries(0.6840, 0.3130, 0.2210, 0.8480, 0.0861, -0.1020)
    /** ARRI Wide Gamut 4. */
    val AWG4 = Primaries(0.7347, 0.2653, 0.1424, 0.8576, 0.0991, -0.0308)
    /** REDWideGamutRGB. */
    val RWG = Primaries(0.780308, 0.304253, 0.121595, 1.493994, 0.095612, -0.084589)
    /** Sony S-Gamut3.Cine. */
    val SGAMUT3_CINE = Primaries(0.766, 0.275, 0.225, 0.800, 0.089, -0.087)

    fun primaries(input: LutInput): Primaries = when (input) {
        LutInput.Rec709 -> REC709
        LutInput.LogC3 -> AWG3
        LutInput.LogC4 -> AWG4
        LutInput.Log3G10 -> RWG
        LutInput.SLog3 -> SGAMUT3_CINE
    }

    /** Row-major 3×3 RGB→XYZ for [p] (white Y = 1). */
    fun rgbToXyz(p: Primaries): DoubleArray {
        // Columns are the primaries' XYZ (Y = 1), scaled so that RGB (1,1,1) lands on the white point.
        val m = doubleArrayOf(
            p.rx / p.ry, p.gx / p.gy, p.bx / p.by,
            1.0, 1.0, 1.0,
            (1 - p.rx - p.ry) / p.ry, (1 - p.gx - p.gy) / p.gy, (1 - p.bx - p.by) / p.by,
        )
        val w = doubleArrayOf(p.wx / p.wy, 1.0, (1 - p.wx - p.wy) / p.wy)
        val s = mulVec(invert3(m), w)
        return DoubleArray(9) { m[it] * s[it % 3] }
    }

    /** Row-major linear Rec.709 → linear [input] gamut: inv(target→XYZ) · (Rec.709→XYZ). */
    fun matrixFrom709(input: LutInput): DoubleArray =
        if (input == LutInput.Rec709) doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        else mul3(invert3(rgbToXyz(primaries(input))), rgbToXyz(REC709))

    private val from709: Array<FloatArray> = Array(LutInput.entries.size) { i ->
        val m = matrixFrom709(LutInput.entries[i]); FloatArray(9) { m[it].toFloat() }
    }
    private val to709: Array<FloatArray> = Array(LutInput.entries.size) { i ->
        val m = invert3(matrixFrom709(LutInput.entries[i])); FloatArray(9) { m[it].toFloat() }
    }

    // ---- sRGB transfer ----

    fun srgbToLinear(v: Float): Float = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    fun linearToSrgb(v: Float): Float = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f

    // ---- ARRI LogC3, EI 800 ----
    private const val C3_CUT = 0.010591f
    private const val C3_A = 5.555556f
    private const val C3_B = 0.052272f
    private const val C3_C = 0.247190f
    private const val C3_D = 0.385537f
    private const val C3_E = 5.367655f
    private const val C3_F = 0.092809f

    fun logC3(x: Float): Float = if (x > C3_CUT) C3_C * log10(C3_A * x + C3_B) + C3_D else C3_E * x + C3_F
    fun logC3Inverse(t: Float): Float =
        if (t > C3_E * C3_CUT + C3_F) (10f.pow((t - C3_D) / C3_C) - C3_B) / C3_A else (t - C3_F) / C3_E

    // ---- ARRI LogC4 ----
    private const val C4_A = (262144.0 - 16.0) / 117.45
    private const val C4_B = (1023.0 - 95.0) / 1023.0
    private const val C4_C = 95.0 / 1023.0
    private val C4_S = (7.0 * ln(2.0) * 2.0.pow(7.0 - 14.0 * C4_C / C4_B)) / (C4_A * C4_B)
    private val C4_T = (2.0.pow(14.0 * (-C4_C / C4_B) + 6.0) - 64.0) / C4_A
    private const val INV_LN2 = 1.4426950408889634

    fun logC4(x: Float): Float {
        val v = x.toDouble()
        return (if (v >= C4_T) (ln(C4_A * v + 64.0) * INV_LN2 - 6.0) / 14.0 * C4_B + C4_C else (v - C4_T) / C4_S).toFloat()
    }
    fun logC4Inverse(e: Float): Float {
        val v = e.toDouble()
        return (if (v >= 0.0) (2.0.pow(14.0 * (v - C4_C) / C4_B + 6.0) - 64.0) / C4_A else v * C4_S + C4_T).toFloat()
    }

    // ---- RED Log3G10 (IPP2, v2) ----
    private const val R_A = 0.224282f
    private const val R_B = 155.975327f
    private const val R_C = 0.01f
    private const val R_G = 15.1927f

    fun log3G10(x: Float): Float { val v = x + R_C; return if (v < 0f) v * R_G else R_A * log10(v * R_B + 1f) }
    fun log3G10Inverse(t: Float): Float = (if (t < 0f) t / R_G else (10f.pow(t / R_A) - 1f) / R_B) - R_C

    // ---- Sony S-Log3 ----
    fun sLog3(x: Float): Float =
        if (x >= 0.01125f) (420f + log10((x + 0.01f) / 0.19f) * 261.5f) / 1023f
        else (x * (171.2102946929f - 95f) / 0.01125f + 95f) / 1023f
    fun sLog3Inverse(t: Float): Float =
        if (t >= 171.2102946929f / 1023f) 10f.pow((t * 1023f - 420f) / 261.5f) * 0.19f - 0.01f
        else (t * 1023f - 95f) * 0.01125f / (171.2102946929f - 95f)

    /** Scene-linear → code value for [input]'s curve (Rec709 → sRGB OETF). */
    fun curve(input: LutInput, x: Float): Float = when (input) {
        LutInput.Rec709 -> linearToSrgb(x)
        LutInput.LogC3 -> logC3(x)
        LutInput.LogC4 -> logC4(x)
        LutInput.Log3G10 -> log3G10(x)
        LutInput.SLog3 -> sLog3(x)
    }

    fun curveInverse(input: LutInput, v: Float): Float = when (input) {
        LutInput.Rec709 -> srgbToLinear(v)
        LutInput.LogC3 -> logC3Inverse(v)
        LutInput.LogC4 -> logC4Inverse(v)
        LutInput.Log3G10 -> log3G10Inverse(v)
        LutInput.SLog3 -> sLog3Inverse(v)
    }

    /** Display sRGB → [input] code values. Rec709 is a pass-through. */
    fun encode(input: LutInput, r: Float, g: Float, b: Float, out: FloatArray) = Encoder.of(input).encode(r, g, b, out)

    /** Inverse of [encode]: [input] code values → display sRGB (unclamped). */
    fun decode(input: LutInput, r: Float, g: Float, b: Float, out: FloatArray) {
        if (input == LutInput.Rec709) { out[0] = r; out[1] = g; out[2] = b; return }
        val m = to709[input.ordinal]
        val lr = curveInverse(input, r); val lg = curveInverse(input, g); val lb = curveInverse(input, b)
        out[0] = linearToSrgb(m[0] * lr + m[1] * lg + m[2] * lb)
        out[1] = linearToSrgb(m[3] * lr + m[4] * lg + m[5] * lb)
        out[2] = linearToSrgb(m[6] * lr + m[7] * lg + m[8] * lb)
    }

    /**
     * The fast display → log path used per cube node by [ColorLut.build]: a tabulated sRGB EOTF
     * (interpolation error < 1e-7), the precomputed matrix, then the curve evaluated directly.
     */
    class Encoder private constructor(val input: LutInput) {
        private val m = from709[input.ordinal]

        fun encode(r: Float, g: Float, b: Float, out: FloatArray) {
            if (input == LutInput.Rec709) { out[0] = r; out[1] = g; out[2] = b; return }
            val lr = eotf(r); val lg = eotf(g); val lb = eotf(b)
            out[0] = curve(input, m[0] * lr + m[1] * lg + m[2] * lb)
            out[1] = curve(input, m[3] * lr + m[4] * lg + m[5] * lb)
            out[2] = curve(input, m[6] * lr + m[7] * lg + m[8] * lb)
        }

        companion object {
            private val all = LutInput.entries.map { Encoder(it) }
            fun of(input: LutInput): Encoder = all[input.ordinal]
        }
    }

    private const val EOTF_SIZE = 4096
    private val EOTF = FloatArray(EOTF_SIZE + 2) { srgbToLinear(min(it, EOTF_SIZE) / EOTF_SIZE.toFloat()) }

    /** sRGB EOTF; exact formula outside 0..1, table inside. */
    private fun eotf(v: Float): Float {
        if (!(v > 0f)) return if (v < 0f) v / 12.92f else 0f
        if (v >= 1f) return srgbToLinear(v)
        val f = v * EOTF_SIZE
        val i = f.toInt()
        return EOTF[i] + (EOTF[i + 1] - EOTF[i]) * (f - i)
    }

    // ---- 3×3 helpers (row-major) ----

    fun mul3(a: DoubleArray, b: DoubleArray): DoubleArray = DoubleArray(9) { k ->
        val i = k / 3; val j = k % 3
        a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j]
    }

    fun mulVec(a: DoubleArray, v: DoubleArray): DoubleArray = DoubleArray(3) { i ->
        a[i * 3] * v[0] + a[i * 3 + 1] * v[1] + a[i * 3 + 2] * v[2]
    }

    fun invert3(m: DoubleArray): DoubleArray {
        val (a, b, c) = Triple(m[0], m[1], m[2])
        val (d, e, f) = Triple(m[3], m[4], m[5])
        val (g, h, i) = Triple(m[6], m[7], m[8])
        val A = e * i - f * h; val B = -(d * i - f * g); val C = d * h - e * g
        val det = a * A + b * B + c * C
        require(kotlin.math.abs(det) > 1e-12) { "Singular matrix" }
        val inv = doubleArrayOf(
            A, -(b * i - c * h), b * f - c * e,
            B, a * i - c * g, -(a * f - c * d),
            C, -(a * h - b * g), a * e - b * d,
        )
        return DoubleArray(9) { inv[it] / det }
    }
}
