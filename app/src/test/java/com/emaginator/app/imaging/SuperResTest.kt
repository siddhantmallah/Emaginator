package com.emaginator.app.imaging

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

class SuperResTest {

    /** Smooth value noise on a lattice of [cell] px (irregular, so alignment has a unique answer). */
    private fun noise(x: Double, y: Double, cell: Double, seed: Int): Double {
        fun h(i: Int, j: Int): Double {
            var v = i * 374761393 + j * 668265263 + seed * 1442695041
            v = (v xor (v ushr 13)) * 1274126177
            return ((v xor (v ushr 16)) and 0xFFFF) / 65535.0
        }
        val fx = x / cell; val fy = y / cell
        val i = floor(fx).toInt(); val j = floor(fy).toInt()
        val tx = fx - i; val ty = fy - j
        val sx = tx * tx * (3 - 2 * tx); val sy = ty * ty * (3 - 2 * ty)
        val a = h(i, j) + (h(i + 1, j) - h(i, j)) * sx
        val b = h(i, j + 1) + (h(i + 1, j + 1) - h(i, j + 1)) * sx
        return a + (b - a) * sy
    }

    /** A detailed, irregular scene: fine texture down to ~1.5 px plus larger shapes and fine stripes. */
    private fun scene(x: Double, y: Double): Double {
        val fine = noise(x, y, 1.6, 1)
        val mid = noise(x, y, 6.0, 2)
        val big = noise(x, y, 23.0, 3)
        val stripes = sin(x * 1.7 + y * 0.6) * 0.5 + 0.5
        return (20 + 90 * fine + 50 * mid + 60 * big + 30 * stripes).coerceIn(0.0, 255.0)
    }

    /** A low-resolution frame: each pixel averages the scene over its footprint (like a sensor), shifted. */
    private fun frame(w: Int, h: Int, dx: Double, dy: Double, moved: ((Double, Double) -> Double?)? = null): IntArray {
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0.0
            for (j in 0 until 4) for (i in 0 until 4) {
                val sx = x + dx + (i + 0.5) / 4 - 0.5
                val sy = y + dy + (j + 0.5) / 4 - 0.5
                s += moved?.invoke(sx, sy) ?: scene(sx, sy)
            }
            val v = (s / 16).toInt().coerceIn(0, 255)
            px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return px
    }

    /** Mean absolute error of an output grid against the scene sampled at the same positions. */
    private fun error(px: IntArray, ow: Int, oh: Int, scale: Double): Double {
        var e = 0.0; var n = 0
        for (y in 8 until oh - 8) for (x in 8 until ow - 8) {
            val truth = scene((x + 0.5) / scale - 0.5, (y + 0.5) / scale - 0.5)
            e += abs((px[y * ow + x] and 0xFF) - truth); n++
        }
        return e / n
    }

    private fun bilinearUp(src: IntArray, w: Int, h: Int, ow: Int, oh: Int): IntArray {
        val out = IntArray(ow * oh)
        for (y in 0 until oh) for (x in 0 until ow) {
            val u = ((x + 0.5) * w / ow - 0.5).coerceIn(0.0, w - 1.0); val v = ((y + 0.5) * h / oh - 0.5).coerceIn(0.0, h - 1.0)
            val x0 = u.toInt(); val y0 = v.toInt(); val x1 = minOf(x0 + 1, w - 1); val y1 = minOf(y0 + 1, h - 1)
            fun g(xx: Int, yy: Int) = (src[yy * w + xx] and 0xFF).toDouble()
            val a = g(x0, y0) + (g(x1, y0) - g(x0, y0)) * (u - x0)
            val b = g(x0, y1) + (g(x1, y1) - g(x0, y1)) * (u - x0)
            val c = (a + (b - a) * (v - y0)).toInt()
            out[y * ow + x] = (0xFF shl 24) or (c shl 16) or (c shl 8) or c
        }
        return out
    }

    private val offsets = listOf(0.0 to 0.0, 0.5 to 0.1, 0.2 to 0.55, 0.7 to 0.7, 1.35 to -0.4, -0.6 to 1.25)

    @Test fun mergedBurstHasMoreDetailThanUpscaledSingleFrame() = runBlocking {
        val w = 240; val h = 180
        val frames = offsets.map { (dx, dy) -> SuperRes.ArraySource(w, h, frame(w, h, dx, dy)) }
        val shifts = SuperRes.shiftsOf(frames)
        // Alignment recovers the hand movement to a fraction of a pixel.
        shifts.zip(offsets).forEach { (s, o) ->
            // Frame pixel x shows the scene at x + dx, i.e. the reference's content sits at x - dx.
            assertTrue("shift $s vs $o", abs(s.first + o.first) < 0.15 && abs(s.second + o.second) < 0.15)
        }
        val ow = (w * SuperRes.SCALE).toInt(); val oh = (h * SuperRes.SCALE).toInt()
        val out = IntArray(ow * oh)
        SuperRes.merge(frames, shifts, ow, oh, sink = { y0, rows, px -> System.arraycopy(px, 0, out, y0 * ow, rows * ow) })
        val sr = error(out, ow, oh, ow.toDouble() / w)
        val single = error(bilinearUp(frame(w, h, 0.0, 0.0), w, h, ow, oh), ow, oh, ow.toDouble() / w)
        println("super-res error $sr vs single-frame upscale $single")
        assertTrue("super-res ($sr) should beat a single upscaled frame ($single) by a clear margin", sr < single * 0.6)
    }

    @Test fun movingObjectDoesNotGhost() = runBlocking {
        val w = 200; val h = 150
        // In frame 3 a dark square appears that isn't in the reference: it must not show up in the result.
        val square = { x: Double, y: Double -> if (x in 80.0..110.0 && y in 60.0..90.0) 10.0 else null }
        val frames = offsets.mapIndexed { k, (dx, dy) -> SuperRes.ArraySource(w, h, frame(w, h, dx, dy, if (k == 3) square else null)) }
        val shifts = SuperRes.shiftsOf(frames)
        val ow = (w * SuperRes.SCALE).toInt(); val oh = (h * SuperRes.SCALE).toInt()
        val out = IntArray(ow * oh)
        SuperRes.merge(frames, shifts, ow, oh, sink = { y0, rows, px -> System.arraycopy(px, 0, out, y0 * ow, rows * ow) })
        // Inside the square's area the result should still match the scene, not darken toward the square.
        var e = 0.0; var n = 0
        for (y in (75 * SuperRes.SCALE).toInt() until (85 * SuperRes.SCALE).toInt()) for (x in (90 * SuperRes.SCALE).toInt() until (100 * SuperRes.SCALE).toInt()) {
            val truth = scene((x + 0.5) / SuperRes.SCALE - 0.5, (y + 0.5) / SuperRes.SCALE - 0.5)
            e += ((out[y * ow + x] and 0xFF) - truth); n++
        }
        val bias = e / n
        assertTrue("no dark ghost (mean bias $bias)", bias > -12)
    }
}
