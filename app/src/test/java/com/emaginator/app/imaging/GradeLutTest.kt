package com.emaginator.app.imaging

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Tone curves and per-colour HSL inside [ColorLut]. */
class GradeLutTest {
    private val out = FloatArray(3)

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    private fun chroma(c: FloatArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))

    private fun hue(c: FloatArray): Float {
        val (r, g, b) = Triple(c[0], c[1], c[2])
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

    private fun hueDiff(a: Float, b: Float): Float { var d = a - b; while (d > 180f) d -= 360f; while (d < -180f) d += 360f; return d }

    private fun ColorLut.at(r: Float, g: Float, b: Float) = FloatArray(3).also { apply(r, g, b, it) }

    private fun curve(vararg p: Pair<Float, Float>) = ToneCurve(p.map { CurvePoint(it.first, it.second) })
    private val sCurve = curve(0f to 0f, 0.25f to 0.17f, 0.75f to 0.83f, 1f to 1f)

    @Test fun identityGradeIsExactNoOp() {
        val identityCurve = curve(0f to 0f, 0.3f to 0.3f, 0.7f to 0.7f, 1f to 1f)
        val grades = listOf(
            Grade.None,
            Grade(curves = Curves(identityCurve, identityCurve, identityCurve, identityCurve)),
            Grade(hsl = Hsl().with(HueBand.Blue, HslShift())),
        )
        for (adj in listOf(Adjustments.None, Looks.Natural.adjustments, Adjustments(exposure = 0.3f, contrast = 0.2f))) {
            val ref = ColorLut.build(adj).data
            for (g in grades) assertArrayEquals("$adj / $g", ref, ColorLut.build(adj, g).data, 0f)
        }
    }

    @Test fun masterSCurveRaisesContrastMonotonically() {
        val base = ColorLut.build(Adjustments.None)
        val lut = ColorLut.build(Adjustments.None, Grade(Curves(master = sCurve)))
        var prev = -1f
        for (i in 0..100) {
            val v = i / 100f
            val y = luma(lut.at(v, v, v))
            assertTrue("monotonic at $v ($prev -> $y)", y >= prev - 1e-4f)
            prev = y
        }
        assertTrue("shadows darker", luma(lut.at(0.2f, 0.2f, 0.2f)) < luma(base.at(0.2f, 0.2f, 0.2f)) - 0.02f)
        assertTrue("highlights brighter", luma(lut.at(0.8f, 0.8f, 0.8f)) > luma(base.at(0.8f, 0.8f, 0.8f)) + 0.02f)
        assertEquals("ends fixed", 0f, luma(lut.at(0f, 0f, 0f)), 0.005f)
        assertEquals("ends fixed", 1f, luma(lut.at(1f, 1f, 1f)), 0.005f)
        // Greys stay grey, and colours keep their hue (no big hue/saturation pull).
        val gr = lut.at(0.3f, 0.3f, 0.3f)
        assertEquals(gr[0], gr[2], 1e-4f)
        for (c in listOf(floatArrayOf(0.75f, 0.5f, 0.38f), floatArrayOf(0.3f, 0.45f, 0.7f), floatArrayOf(0.35f, 0.6f, 0.3f))) {
            val a = base.at(c[0], c[1], c[2]); val b = lut.at(c[0], c[1], c[2])
            assertTrue("hue kept for ${c.toList()}: ${hue(a)} -> ${hue(b)}", abs(hueDiff(hue(a), hue(b))) < 4f)
            val relA = chroma(a) / max(a[0], max(a[1], a[2])); val relB = chroma(b) / max(b[0], max(b[1], b[2]))
            assertTrue("saturation roughly kept for ${c.toList()}: $relA -> $relB", abs(relB - relA) < 0.12f)
        }
    }

    @Test fun redCurveOnlyChangesRed() {
        val base = ColorLut.build(Adjustments.None)
        val lut = ColorLut.build(Adjustments.None, Grade(Curves(red = curve(0f to 0f, 0.5f to 0.68f, 1f to 1f))))
        for (c in listOf(floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(0.3f, 0.6f, 0.2f), floatArrayOf(0.4f, 0.2f, 0.8f))) {
            val a = base.at(c[0], c[1], c[2]); val b = lut.at(c[0], c[1], c[2])
            assertTrue("red raised for ${c.toList()}", b[0] > a[0] + 0.05f)
            assertEquals("green same for ${c.toList()}", a[1], b[1], 2e-5f)
            assertEquals("blue same for ${c.toList()}", a[2], b[2], 2e-5f)
        }
    }

    @Test fun hslSaturationOnBlueGreysBlueOnly() {
        val base = ColorLut.build(Adjustments.None)
        val lut = ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(HueBand.Blue, HslShift(saturation = -1f))))
        val blue = lut.at(0.2f, 0.45f, 0.9f)
        assertTrue("blue greyed: ${blue.toList()}", chroma(blue) < 0.05f)
        assertEquals("blue keeps brightness", luma(base.at(0.2f, 0.45f, 0.9f)), luma(blue), 0.03f)
        for (c in listOf(floatArrayOf(0.8f, 0.2f, 0.2f), floatArrayOf(0.9f, 0.6f, 0.2f), floatArrayOf(0.5f, 0.5f, 0.5f))) {
            assertArrayEquals("unchanged ${c.toList()}", base.at(c[0], c[1], c[2]), lut.at(c[0], c[1], c[2]), 0f)
        }
        // Greys anywhere between cube nodes are untouched too (their nodes are at most one step off grey).
        for (i in 0..255) {
            val v = i / 255f
            assertArrayEquals("grey $i", base.at(v, v, v), lut.at(v, v, v), 0f)
        }
        // Boosting stays in gamut and does increase chroma.
        val boost = ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(HueBand.Blue, HslShift(saturation = 1f))))
        val bb = boost.at(0.4f, 0.5f, 0.7f)
        assertTrue("boost raises chroma", chroma(bb) > chroma(base.at(0.4f, 0.5f, 0.7f)) + 0.08f)
        assertTrue(bb.all { it in 0f..1f })
    }

    @Test fun hslWeightsSumToOne() {
        // The same shift on every band must act uniformly on every hue: saturation -1 everywhere = monochrome.
        var hsl = Hsl()
        for (b in HueBand.entries) hsl = hsl.with(b, HslShift(saturation = -1f))
        val lut = ColorLut.build(Adjustments.None, Grade(hsl = hsl))
        for (i in 0 until 72) {
            val c = hsvToRgb(i * 5f, 0.8f, 0.85f)
            val o = lut.at(c[0], c[1], c[2])
            assertTrue("hue ${i * 5}: ${o.toList()}", chroma(o) < 0.03f)
        }
    }

    @Test fun hslHueShiftMovesTheRightWay() {
        val base = ColorLut.build(Adjustments.None)
        for ((band, c) in listOf(HueBand.Red to floatArrayOf(0.8f, 0.2f, 0.2f), HueBand.Green to hsvToRgb(115f, 0.7f, 0.7f), HueBand.Blue to hsvToRgb(220f, 0.7f, 0.8f))) {
            val h0 = hue(base.at(c[0], c[1], c[2]))
            val up = hue(ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(band, HslShift(hue = 1f)))).at(c[0], c[1], c[2]))
            val down = hue(ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(band, HslShift(hue = -1f)))).at(c[0], c[1], c[2]))
            val du = hueDiff(up, h0); val dd = hueDiff(down, h0)
            assertTrue("$band +1 raises hue ($h0 -> $up)", du in 12f..45f)
            assertTrue("$band -1 lowers hue ($h0 -> $down)", dd in -45f..-12f)
        }
    }

    @Test fun hslLuminanceBrightensThatColourOnly() {
        val base = ColorLut.build(Adjustments.None)
        val up = ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(HueBand.Orange, HslShift(luminance = 1f))))
        val down = ColorLut.build(Adjustments.None, Grade(hsl = Hsl().with(HueBand.Orange, HslShift(luminance = -1f))))
        val c = hsvToRgb(30f, 0.7f, 0.6f)
        val a = base.at(c[0], c[1], c[2]); val u = up.at(c[0], c[1], c[2]); val d = down.at(c[0], c[1], c[2])
        assertTrue("brighter ${luma(a)} -> ${luma(u)}", luma(u) > luma(a) * 1.2f)
        assertTrue("darker ${luma(a)} -> ${luma(d)}", luma(d) < luma(a) * 0.85f)
        assertTrue("hue kept", abs(hueDiff(hue(u), hue(a))) < 3f && abs(hueDiff(hue(d), hue(a))) < 3f)
        assertArrayEquals("grey untouched", base.at(0.5f, 0.5f, 0.5f), up.at(0.5f, 0.5f, 0.5f), 0f)
        assertArrayEquals("blue untouched", base.at(0.2f, 0.4f, 0.9f), up.at(0.2f, 0.4f, 0.9f), 0f)
    }

    @Test fun hslHasNoSeamsAroundTheHueCircle() {
        var hsl = Hsl()
        HueBand.entries.forEachIndexed { k, b ->
            hsl = hsl.with(b, HslShift(hue = if (k % 2 == 0) 1f else -1f, saturation = if (k % 2 == 0) -0.8f else 1f, luminance = if (k % 3 == 0) 1f else -1f))
        }
        val lut = ColorLut.build(Adjustments.None, Grade(hsl = hsl))
        var prev = lut.at(hsvToRgb(0f, 0.75f, 0.8f)[0], hsvToRgb(0f, 0.75f, 0.8f)[1], hsvToRgb(0f, 0.75f, 0.8f)[2])
        for (i in 1..720) {
            val c = hsvToRgb(i * 0.5f, 0.75f, 0.8f)
            val o = lut.at(c[0], c[1], c[2])
            for (k in 0..2) {
                assertTrue("finite", o[k].isFinite() && o[k] in 0f..1f)
                assertTrue("step at hue ${i * 0.5f} ch$k: ${prev[k]} -> ${o[k]}", abs(o[k] - prev[k]) < 0.03f)
            }
            prev = o
        }
    }

    @Test fun buildStaysFastWithCurvesAndHsl() {
        var hsl = Hsl()
        for (b in HueBand.entries) hsl = hsl.with(b, HslShift(0.3f, -0.2f, 0.4f))
        val grade = Grade(Curves(sCurve, sCurve, curve(0f to 0.05f, 1f to 0.95f), sCurve), hsl)
        val adj = Looks.Natural.adjustments
        repeat(15) { ColorLut.build(adj, grade); ColorLut.build(adj) }
        val n = 20
        val t0 = System.nanoTime()
        repeat(n) { ColorLut.build(adj) }
        val t1 = System.nanoTime()
        repeat(n) { ColorLut.build(adj, grade) }
        val t2 = System.nanoTime()
        val plain = (t1 - t0) / n / 1e6; val graded = (t2 - t1) / n / 1e6
        println("ColorLut.build: plain %.2f ms, curves+HSL %.2f ms".format(plain, graded))
        assertTrue("graded build $graded ms", graded < 40.0)
    }

    private fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
        val c = v * s
        val hp = (h % 360f) / 60f
        val x = c * (1f - abs(hp % 2f - 1f))
        val (r, g, b) = when (hp.toInt()) {
            0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        val m = v - c
        return floatArrayOf(r + m, g + m, b + m)
    }
}
