package com.emaginator.app.imaging

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Frame alignment of [NightMerge] on synthetic, sub-pixel-shifted luma. */
class NightMergeTest {
    private val w = 640
    private val h = 480

    private class Blob(val x: Float, val y: Float, val s: Float, val a: Float)

    private val blobs = Random(42).let { r ->
        List(40) { Blob(r.nextFloat() * w, r.nextFloat() * h, 4f + r.nextFloat() * 26f, (r.nextFloat() - 0.5f) * 90f) }
    }

    /** A continuous scene: a few waves plus blobs of many sizes (so every search scale has something to lock on to). */
    private fun scene(x: Float, y: Float): Float {
        var v = 120f + 30f * sin(x * 0.043f + y * 0.017f) + 18f * sin(x * 0.011f - y * 0.029f + 1f) + 10f * cos(0.19f * x + 0.23f * y)
        for (b in blobs) {
            val dx = x - b.x; val dy = y - b.y
            v += b.a * exp(-(dx * dx + dy * dy) / (2f * b.s * b.s))
        }
        return v
    }

    private fun frame(sx: Float, sy: Float, noise: Float, seed: Int): ByteArray {
        val rnd = Random(seed)
        return ByteArray(w * h) {
            val v = scene(it % w - sx, it / w - sy) + (rnd.nextFloat() - 0.5f) * 2f * noise
            (v + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }

    @Test fun alignsToSubPixelAccuracy() {
        val ref = frame(0f, 0f, 3f, 1)
        val ref8 = NightMerge.downLuma(ref, w, h, 8)
        val ref2 = NightMerge.downLuma(ref, w, h, 2)
        val shifts = listOf(5.3f to -3.6f, -12.75f to 7.25f, 0.5f to 0f, 1f to 2f, -0.3f to -0.8f)
        for ((i, s) in shifts.withIndex()) {
            val img = frame(s.first, s.second, 3f, 10 + i)
            val (dx, dy) = NightMerge.align(ref, ref8, ref2, img, w, h)
            assertEquals("dx for $s", s.first, dx, 0.2f)
            assertEquals("dy for $s", s.second, dy, 0.2f)
        }
    }
}
