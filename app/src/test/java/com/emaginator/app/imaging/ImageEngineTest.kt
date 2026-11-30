package com.emaginator.app.imaging

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/** Per-pixel maths of [ImageEngine.render], on plain IntArrays (no android.graphics). */
class ImageEngineTest {

    private fun argb(r: Float, g: Float, b: Float): Int {
        fun q(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (q(r) shl 16) or (q(g) shl 8) or q(b)
    }

    private fun ch(c: Int, shift: Int) = ((c shr shift) and 0xFF) / 255f
    private fun luma(c: Int) = 0.2126f * ch(c, 16) + 0.7152f * ch(c, 8) + 0.0722f * ch(c, 0)

    private fun render(px: IntArray, w: Int, h: Int, adj: Adjustments): IntArray {
        val out = px.copyOf()
        runBlocking { ImageEngine.render(out, w, h, adj) }
        return out
    }

    private fun std(v: List<Float>): Float {
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toFloat()
    }

    /** No edits must mean no change, for every pixel. */
    @Test fun noneIsExactNoOp() {
        val rnd = Random(7)
        val w = 97; val h = 61
        val px = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
        assertArrayEquals(px, render(px, w, h, Adjustments.None))
        // Identity grade and no local edits, passed explicitly.
        val out = px.copyOf()
        runBlocking { ImageEngine.render(out, w, h, Adjustments.None, Grade.None, emptyList(), null) }
        assertArrayEquals(px, out)
    }

    /** Two flat colour fields (different brightness) with per-pixel colour noise. */
    private fun noisyColourFields(w: Int, h: Int, sigma: Float): IntArray {
        val rnd = Random(3)
        fun n() = (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) * 2f * sigma
        return IntArray(w * h) {
            val left = it % w < w / 2
            val (r, g, b) = if (left) Triple(0.75f, 0.45f, 0.35f) else Triple(0.18f, 0.26f, 0.52f)
            argb(r + n(), g + n(), b + n())
        }
    }

    @Test fun denoiseRemovesColourNoiseButKeepsColourEdges() {
        val w = 256; val h = 128
        val src = noisyColourFields(w, h, 0.03f)
        for (amount in listOf(0.12f, 1f)) {
            val out = render(src, w, h, Adjustments(denoise = amount))
            // Colour (r−y) spread inside the left field.
            fun crSpread(px: IntArray) = std((20 until h - 20).flatMap { y ->
                (20 until w / 2 - 20).map { x -> val c = px[y * w + x]; ch(c, 16) - luma(c) }
            })
            val before = crSpread(src)
            val after = crSpread(out)
            val want = if (amount >= 1f) 0.4f else 0.8f
            assertTrue("denoise $amount: colour noise $before -> $after", after < before * want)
            // Mean colour 3 px either side of the edge must stay put (no bleeding across it).
            for (x in listOf(w / 2 - 3, w / 2 + 2)) {
                for (shift in listOf(16, 0)) {
                    val a = (20 until h - 20).map { ch(src[it * w + x], shift) }.average()
                    val b = (20 until h - 20).map { ch(out[it * w + x], shift) }.average()
                    assertEquals("denoise $amount: edge colour at x=$x ch$shift", a, b, 0.02)
                }
            }
        }
    }

    @Test fun denoiseLowersLumaNoise() {
        val w = 128; val h = 128
        val rnd = Random(11)
        val src = IntArray(w * h) {
            val v = 0.4f + (rnd.nextFloat() + rnd.nextFloat() + rnd.nextFloat() - 1.5f) * 0.04f
            argb(v, v, v)
        }
        fun spread(px: IntArray) = std((8 until h - 8).flatMap { y -> (8 until w - 8).map { x -> luma(px[y * w + x]) } })
        val before = spread(src)
        val light = spread(render(src, w, h, Adjustments(denoise = 0.1f)))
        val strong = spread(render(src, w, h, Adjustments(denoise = 1f)))
        assertTrue("light $before -> $light", light < before * 0.95f)
        assertTrue("strong $before -> $strong", strong < before * 0.7f)
        assertTrue("strong < light", strong < light)
    }

    /** A soft vertical edge from dark to bright grey. */
    private fun edge(w: Int, h: Int, lo: Float, hi: Float): IntArray = IntArray(w * h) {
        val x = it % w
        val t = ((x - w / 2 + 1.5f) / 3f).coerceIn(0f, 1f)
        val v = lo + (hi - lo) * t
        argb(v, v, v)
    }

    @Test fun sharpeningSteepensEdgesWithoutHalos() {
        val w = 64; val h = 16
        val lo = 0.2f; val hi = 0.8f
        val src = edge(w, h, lo, hi)
        for (adj in listOf(Adjustments(sharpness = 1f), Adjustments(zoomSharpen = 1f), Adjustments(sharpness = 1f, zoomSharpen = 1f))) {
            val out = render(src, w, h, adj)
            val row = (0 until w).map { luma(out[8 * w + it]) }
            val srcRow = (0 until w).map { luma(src[8 * w + it]) }
            assertTrue("$adj: no dark halo, min ${row.min()}", row.min() > lo - 0.04f)
            assertTrue("$adj: no bright halo, max ${row.max()}", row.max() < hi + 0.04f)
            val slope = (1 until w).maxOf { abs(row[it] - row[it - 1]) }
            val srcSlope = (1 until w).maxOf { abs(srcRow[it] - srcRow[it - 1]) }
            assertTrue("$adj: edge got crisper ($srcSlope -> $slope)", slope > srcSlope * 1.15f)
        }
    }

    @Test fun sharpeningStillLiftsFineTexture() {
        val w = 64; val h = 64
        val rnd = Random(5)
        val src = IntArray(w * h) { val v = 0.45f + rnd.nextFloat() * 0.1f; argb(v, v, v) }
        fun spread(px: IntArray) = std((4 until h - 4).flatMap { y -> (4 until w - 4).map { x -> luma(px[y * w + x]) } })
        val out = render(src, w, h, Adjustments(sharpness = 0.6f))
        assertTrue("texture contrast ${spread(src)} -> ${spread(out)}", spread(out) > spread(src) * 1.1f)
    }

    @Test fun grainIsSmoothAndEven() {
        val scale = 4f
        val n = 256
        val v = FloatArray(n * n) { ImageEngine.grain(it % n, it / n, scale) }
        val all = v.toList()
        val s = std(all)
        assertEquals("zero mean", 0.0, all.average(), 0.02)
        // Same spread as before: (u1 + 0.6·u2) / 1.6 with uniform u has σ ≈ 0.21.
        assertEquals("spread", 0.21f, s, 0.05f)
        var equal = 0; var diff = 0.0
        for (y in 0 until n) for (x in 1 until n) {
            val d = abs(v[y * n + x] - v[y * n + x - 1])
            if (d == 0f) equal++
            diff += d
        }
        val pairs = n * (n - 1)
        assertTrue("no flat blocks ($equal equal neighbours)", equal < pairs / 50)
        assertTrue("smooth: mean step ${diff / pairs} vs spread $s", diff / pairs < 0.4 * s)
        // Spread is the same on lattice points and between them, so the lattice doesn't show.
        val onLattice = std((0 until n step 8).flatMap { y -> (0 until n step 8).map { x -> v[y * n + x] } })
        val midCell = std((2 until n step 8).flatMap { y -> (2 until n step 8).map { x -> v[y * n + x] } })
        assertEquals("even spread", onLattice, midCell, 0.2f * s)
    }
}
