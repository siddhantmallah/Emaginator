package com.emaginator.app.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ColorLutTest {
    private val out = FloatArray(3)

    private fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

    @Test fun neutralIsNearIdentity() {
        val lut = ColorLut.build(Adjustments.None)
        for (v in listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f)) {
            lut.apply(v, v, v, out)
            out.forEach { assertEquals("grey $v", v, it, 0.02f) }
        }
        lut.apply(0.8f, 0.3f, 0.2f, out)
        assertEquals(0.8f, out[0], 0.03f); assertEquals(0.3f, out[1], 0.03f); assertEquals(0.2f, out[2], 0.03f)
    }

    /** No edits must mean no change: every 8-bit value comes back as itself, white stays 255. */
    @Test fun neutralIsExactIdentityIn8Bit() {
        val lut = ColorLut.build(Adjustments.None)
        for (i in 0..255) {
            val v = i / 255f
            lut.apply(v, v, v, out)
            out.forEach { assertEquals("grey $i", i, (it * 255f + 0.5f).toInt()) }
        }
        for (r in 0..8) for (g in 0..8) for (b in 0..8) {
            val c = floatArrayOf(minOf(r * 32, 255) / 255f, minOf(g * 32, 255) / 255f, minOf(b * 32, 255) / 255f)
            lut.apply(c[0], c[1], c[2], out)
            for (k in 0..2) assertEquals("rgb $r,$g,$b ch$k", (c[k] * 255f + 0.5f).toInt(), (out[k] * 255f + 0.5f).toInt())
        }
    }

    @Test fun whiteStaysWhiteWithLooksAndExposure() {
        for (adj in listOf(Looks.Natural.adjustments, Adjustments(exposure = 0.5f), Adjustments(exposure = 1f))) {
            val lut = ColorLut.build(adj)
            lut.apply(1f, 1f, 1f, out)
            assertTrue("white for $adj: ${out.toList()}", luma(out[0], out[1], out[2]) > 0.985f)
        }
    }

    @Test fun shoulderIsSmoothAndHitsWhiteAtPeak() {
        for (peak in listOf(1.05f, 1.5f, 4f)) {
            assertEquals(1f, ColorLut.shoulderForTest(peak, 0.9f, peak), 1e-4f)
            var prev = 0.9f
            for (i in 1..50) {
                val x = 0.9f + (peak - 0.9f) * i / 50f
                val y = ColorLut.shoulderForTest(x, 0.9f, peak)
                assertTrue("monotonic at $x", y >= prev - 1e-6f)
                prev = y
            }
        }
    }

    @Test fun everyLookIsFiniteInRangeAndMonotonic() {
        for (look in Looks.all) {
            val lut = ColorLut.build(look.adjustments)
            // X-Ray is a negative: its ramp must run the other way.
            val sign = if (look.adjustments.xray > 0f) -1f else 1f
            var prev = -1f
            for (i in 0..20) {
                val v = i / 20f
                lut.apply(v, v, v, out)
                out.forEach { assertTrue("${look.id} finite", it.isFinite() && it in 0f..1f) }
                val y = luma(out[0], out[1], out[2]) * sign
                if (i > 0) assertTrue("${look.id} grey ramp monotonic at $v ($prev -> $y)", y >= prev - 0.002f)
                prev = y
            }
            for (r in 0..4) for (g in 0..4) for (b in 0..4) {
                lut.apply(r / 4f, g / 4f, b / 4f, out)
                out.forEach { assertTrue("${look.id} rgb finite", it.isFinite() && it in 0f..1f) }
            }
        }
    }

    @Test fun naturalLookIsGentle() {
        val lut = ColorLut.build(Looks.Natural.adjustments)
        lut.apply(0.5f, 0.5f, 0.5f, out)
        // Mid grey stays close to mid grey (slightly warm is fine).
        assertTrue(abs(luma(out[0], out[1], out[2]) - 0.5f) < 0.06f)
        assertTrue("slightly warm", out[0] >= out[2])
    }

    @Test fun monoRemovesColour() {
        val lut = ColorLut.build(Looks.Mono.adjustments)
        lut.apply(0.9f, 0.2f, 0.1f, out)
        assertEquals(out[0], out[1], 0.01f); assertEquals(out[1], out[2], 0.01f)
    }

    @Test fun exposureBrightensAndShadowsDontClip() {
        val base = ColorLut.build(Adjustments.None)
        val bright = ColorLut.build(Adjustments(exposure = 0.5f))
        base.apply(0.3f, 0.3f, 0.3f, out); val a = out[1]
        bright.apply(0.3f, 0.3f, 0.3f, out); val b = out[1]
        assertTrue("exposure +1EV brightens ($a -> $b)", b > a + 0.08f)
        bright.apply(1f, 1f, 1f, out)
        assertTrue(out.all { it <= 1f })
    }
}
