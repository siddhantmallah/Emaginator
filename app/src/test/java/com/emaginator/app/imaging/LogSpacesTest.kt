package com.emaginator.app.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class LogSpacesTest {

    // ---- Published matrices (vendor white papers / IEC 61966-2-1), used only as independent references ----

    private val awg3ToXyz = doubleArrayOf(0.638008, 0.214704, 0.097744, 0.291954, 0.823841, -0.115795, 0.002798, -0.067034, 1.153294)
    private val awg4ToXyz = doubleArrayOf(0.704858, 0.129760, 0.115837, 0.254524, 0.781478, -0.036002, 0.0, 0.0, 1.089058)
    private val rwgToXyz = doubleArrayOf(0.735275, 0.068609, 0.146571, 0.286694, 0.842979, -0.129673, -0.079681, -0.347343, 1.516082)
    private val sg3cToXyz = doubleArrayOf(
        0.5990839208, 0.2489255161, 0.1024464902, 0.2150758201, 0.8850685017, -0.1001443219, -0.0320658495, -0.0276583907, 1.1487819910,
    )
    /** IEC 61966-2-1 (sRGB), 4 decimals. */
    private val srgbToXyz = doubleArrayOf(0.4124, 0.3576, 0.1805, 0.2126, 0.7152, 0.0722, 0.0193, 0.1192, 0.9505)
    private val xyzToSrgb = doubleArrayOf(3.2404542, -1.5371385, -0.4985314, -0.9692660, 1.8760108, 0.0415560, 0.0556434, -0.2040259, 1.0572252)
    /** ARRI's published AWG3 → Rec.709 matrix. */
    private val awg3To709 = doubleArrayOf(1.617523, -0.537287, -0.080237, -0.070573, 1.334613, -0.264040, -0.021102, -0.226954, 1.248056)

    private fun assertMatrix(msg: String, want: DoubleArray, got: DoubleArray, tol: Double) {
        for (i in 0 until 9) assertTrue("$msg [$i]: want ${want[i]} got ${got[i]}", abs(want[i] - got[i]) < tol)
    }

    @Test fun logCurveReferenceValues() {
        assertEquals(0.391007f, LogSpaces.logC3(0.18f), 2e-4f)
        assertEquals(0.278396f, LogSpaces.logC4(0.18f), 3e-4f)
        assertEquals(0.333333f, LogSpaces.log3G10(0.18f), 2e-4f)
        assertEquals(420f / 1023f, LogSpaces.sLog3(0.18f), 1e-5f)
        // Black points / anchors.
        assertEquals(0.092809f, LogSpaces.logC3(0f), 1e-6f)
        assertEquals(95f / 1023f, LogSpaces.sLog3(0f), 1e-6f)
        assertEquals(0f, LogSpaces.log3G10(-0.01f), 1e-6f)
        assertEquals(0f, LogSpaces.logC4(LogSpaces.logC4Inverse(0f)), 1e-6f)
        // Continuity at the linear/log joins.
        assertEquals(LogSpaces.logC3(0.010591f), LogSpaces.logC3(0.0105911f), 1e-4f)
        assertEquals(LogSpaces.sLog3(0.0112499f), LogSpaces.sLog3(0.01125f), 1e-4f)
        // Inverses.
        for (input in LutInput.entries) for (x in listOf(-0.005f, 0f, 0.002f, 0.01f, 0.05f, 0.18f, 0.5f, 1f, 4f)) {
            if (input == LutInput.Rec709 && x < 0f) continue
            val back = LogSpaces.curveInverse(input, LogSpaces.curve(input, x))
            assertEquals("$input $x", x, back, 1e-4f * max(1f, x))
        }
    }

    @Test fun derivedMatricesMatchPublished() {
        assertMatrix("sRGB", srgbToXyz, LogSpaces.rgbToXyz(LogSpaces.REC709), 1e-4)
        assertMatrix("AWG3", awg3ToXyz, LogSpaces.rgbToXyz(LogSpaces.AWG3), 2e-5)
        assertMatrix("AWG4", awg4ToXyz, LogSpaces.rgbToXyz(LogSpaces.AWG4), 2e-5)
        assertMatrix("RWG", rwgToXyz, LogSpaces.rgbToXyz(LogSpaces.RWG), 2e-5)
        assertMatrix("SG3C", sg3cToXyz, LogSpaces.rgbToXyz(LogSpaces.SGAMUT3_CINE), 2e-5)
        assertMatrix("AWG3->709", awg3To709, LogSpaces.invert3(LogSpaces.matrixFrom709(LutInput.LogC3)), 1e-3)
    }

    @Test fun whiteAndGreyStayNeutralInEveryGamut() {
        val out = FloatArray(3)
        for (input in LutInput.entries) {
            val m = LogSpaces.matrixFrom709(input)
            for (row in 0..2) assertEquals("$input row $row sums to 1", 1.0, m[row * 3] + m[row * 3 + 1] + m[row * 3 + 2], 1e-9)
            for (v in listOf(0f, 0.18f, 0.4613561f, 1f)) {
                LogSpaces.encode(input, v, v, v, out)
                assertEquals("$input $v", out[0], out[1], 1e-5f); assertEquals("$input $v", out[1], out[2], 1e-5f)
            }
        }
        // Display 18 % grey lands on each curve's published mid-grey code value.
        val grey = LogSpaces.linearToSrgb(0.18f)
        LogSpaces.encode(LutInput.LogC3, grey, grey, grey, out); assertEquals(0.391f, out[1], 1e-3f)
        LogSpaces.encode(LutInput.LogC4, grey, grey, grey, out); assertEquals(0.278f, out[1], 1e-3f)
        LogSpaces.encode(LutInput.Log3G10, grey, grey, grey, out); assertEquals(0.333f, out[1], 1e-3f)
        LogSpaces.encode(LutInput.SLog3, grey, grey, grey, out); assertEquals(0.4106f, out[1], 1e-3f)
    }

    @Test fun encodeDecodeRoundTrip() {
        val a = FloatArray(3); val b = FloatArray(3)
        for (input in LutInput.entries) for (r in 0..6) for (g in 0..6) for (bl in 0..6) {
            val c = floatArrayOf(r / 6f, g / 6f, bl / 6f)
            LogSpaces.encode(input, c[0], c[1], c[2], a)
            LogSpaces.decode(input, a[0], a[1], a[2], b)
            for (k in 0..2) assertEquals("$input ${c.toList()}", c[k], b[k], 2e-4f)
        }
    }

    /**
     * Synthesises a "camera log → Rec.709" LUT from the vendors' published matrices and our curve inverses
     * (log decode → camera RGB → XYZ → sRGB → sRGB OETF), the way a real conversion LUT is built. Applying it
     * with the matching [LutInput] must give back the original picture: this proves the whole chain.
     */
    private fun synthLut(input: LutInput, toXyz: DoubleArray, size: Int, clamp: Boolean = false): CubeLut {
        val m = LogSpaces.mul3(xyzToSrgb, toXyz)
        val d = FloatArray(size * size * size * 3)
        var i = 0
        val s = (size - 1).toFloat()
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            val lr = LogSpaces.curveInverse(input, r / s).toDouble()
            val lg = LogSpaces.curveInverse(input, g / s).toDouble()
            val lb = LogSpaces.curveInverse(input, b / s).toDouble()
            for (k in 0..2) {
                val lin = (m[k * 3] * lr + m[k * 3 + 1] * lg + m[k * 3 + 2] * lb).toFloat()
                d[i++] = if (clamp) oetf(lin).coerceIn(0f, 1f) else oetf(lin)
            }
        }
        return CubeLut("$input to Rec709", size, d)
    }

    private fun oetf(x: Float) = if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f

    private class Stats { var max = 0f; var sum = 0.0; var n = 0; var worst = ""
        fun add(d: Float, at: String) { if (d > max) { max = d; worst = at }; sum += d; n++ }
        override fun toString() = "max %.2f/255 (at %s), mean %.3f/255".format(max * 255, worst, sum / max(1, n) * 255)
    }

    /** Error stats of [lut] against the plain table: (interior colours, grey ramp, dark colours). */
    private fun roundTrip(lut: ColorLut, satLimit: Float): Triple<Stats, Stats, Stats> {
        val ref = ColorLut.build(Adjustments.None)
        val interior = Stats(); val grey = Stats(); val dark = Stats()
        val out = FloatArray(3); val e = FloatArray(3)
        for (r in 0..24) for (g in 0..24) for (b in 0..24) {
            val c = floatArrayOf(r / 24f, g / 24f, b / 24f)
            val lo = min(c[0], min(c[1], c[2])); val hi = max(c[0], max(c[1], c[2]))
            lut.apply(c[0], c[1], c[2], out); ref.apply(c[0], c[1], c[2], e)
            val at = "%.2f,%.2f,%.2f".format(c[0], c[1], c[2])
            for (k in 0..2) {
                val d = abs(out[k] - e[k])
                // Colours up to HSV saturation [satLimit], away from black.
                if (hi >= 0.1f && (hi - lo) / hi <= satLimit) interior.add(d, at)
                if (hi < 0.1f) dark.add(d, at)
            }
        }
        for (i in 0..255) {
            val v = i / 255f
            lut.apply(v, v, v, out)
            for (k in 0..2) grey.add(abs(out[k] - v), "$i")
        }
        return Triple(interior, grey, dark)
    }

    private val cameraCases get() = listOf(LutInput.LogC3 to awg3ToXyz, LutInput.LogC4 to awg4ToXyz, LutInput.Log3G10 to rwgToXyz, LutInput.SLog3 to sg3cToXyz)

    /**
     * The exact chain, no LUT resolution involved: our encode followed by a decode built only from the vendors'
     * published matrices (camera RGB → XYZ → sRGB) returns the input.
     */
    @Test fun encodeInvertsThePublishedDecodeChain() {
        val enc = FloatArray(3)
        for ((input, toXyz) in cameraCases) {
            val m = LogSpaces.mul3(xyzToSrgb, toXyz)
            var worst = 0f
            for (r in 0..10) for (g in 0..10) for (b in 0..10) {
                val c = floatArrayOf(r / 10f, g / 10f, b / 10f)
                LogSpaces.encode(input, c[0], c[1], c[2], enc)
                val l = DoubleArray(3) { LogSpaces.curveInverse(input, enc[it]).toDouble() }
                for (k in 0..2) {
                    val back = oetf((m[k * 3] * l[0] + m[k * 3 + 1] * l[1] + m[k * 3 + 2] * l[2]).toFloat())
                    worst = max(worst, abs(back - c[k]))
                }
            }
            println("Exact chain $input: max error %.3f/255".format(worst * 255))
            assertTrue("$input chain error ${worst * 255}/255", worst < 0.25f / 255f)
        }
    }

    /**
     * A synthesised camera-log → Rec.709 LUT (built the way a vendor would, from the published matrices) applied
     * with the matching input gives back the picture. This exercises the real path (ColorLut.build → encode →
     * tetrahedral sample). The exact chain is proven above; what remains here is LUT resolution: a log-input cube
     * spaces its nodes ~0.4 stop apart, so strongly saturated colours (whose neighbouring nodes fall outside
     * Rec.709) and deep shadows interpolate less accurately. That is inherent to any 33³/65³ log LUT, so the
     * tight bounds are on the grey ramp and low-saturation colours (skin, skies, neutrals). Clipped LUTs (as
     * shipped by vendors) are printed for information only.
     */
    @Test fun cameraLutRoundTripReproducesTheInput() {
        val failures = mutableListOf<String>()
        for (size in listOf(33, 65)) for ((input, xyz) in cameraCases) for (clamp in listOf(false, true)) {
            val lut = ColorLut.build(Adjustments.None, Grade(lut = AppliedLut("t", "t", input, 1f, synthLut(input, xyz, size, clamp))))
            val (low, grey, dark) = roundTrip(lut, 0.3f)
            val all = roundTrip(lut, 1f).first
            println("Round trip $input $size³ ${if (clamp) "clipped" else "extended"}: sat<=0.3 $low | grey $grey | dark $dark | all $all")
            if (clamp) continue
            if (size == 65) {
                if (low.max >= 1f / 255f) failures += "$input $size³ low-sat $low"
                if (grey.max >= 1f / 255f) failures += "$input $size³ grey $grey"
                if (dark.max >= 2f / 255f) failures += "$input $size³ dark $dark"
                if (all.sum / all.n >= 1.5 / 255) failures += "$input $size³ all mean $all"
            } else {
                if (low.max >= 6f / 255f || low.sum / low.n >= 0.4 / 255) failures += "$input $size³ low-sat $low"
                if (grey.max >= 3f / 255f || grey.sum / grey.n >= 0.4 / 255) failures += "$input $size³ grey $grey"
            }
        }
        assertTrue(failures.joinToString("; "), failures.isEmpty())
    }

    @Test fun buildWithLogLutStaysFast() {
        val applied = AppliedLut("t", "t", LutInput.LogC4, 0.8f, synthLut(LutInput.LogC4, awg4ToXyz, 33))
        val grade = Grade(lut = applied)
        val adj = Looks.Natural.adjustments
        repeat(20) { ColorLut.build(adj, grade); ColorLut.build(adj) }
        val n = 30
        val t0 = System.nanoTime(); repeat(n) { ColorLut.build(adj) }
        val t1 = System.nanoTime(); repeat(n) { ColorLut.build(adj, grade) }
        val t2 = System.nanoTime()
        val plain = (t1 - t0) / n / 1e6; val withLut = (t2 - t1) / n / 1e6
        println("ColorLut.build: plain %.2f ms, with LogC4 LUT %.2f ms".format(plain, withLut))
        assertTrue("build with LUT $withLut ms", withLut < 40.0)
    }
}
