package com.emaginator.app.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Multi-frame super-resolution: a short hand-held burst, each frame shifted by a fraction of a pixel by
 * natural hand movement, merged onto a grid [SCALE]× larger. Every output pixel gathers the nearby
 * samples of every frame, weighted by how close each sample's true position lies (so frames that happened
 * to land between the reference's pixels add real detail), and samples that disagree with the reference
 * (something moved) are down-weighted. A light unsharp pass restores the crispness the gathering kernel
 * softens. Frames are read in horizontal strips, so the Java heap stays small even at 24 MP.
 */
object SuperRes {
    const val SCALE = 1.4f
    const val FRAMES = 6
    private const val TAG = "EmgSuperRes"
    /** Spread of each sample, in input pixels: small keeps detail, too small leaves gaps on the finer grid. */
    internal var SIGMA = 0.33f
    private const val BAND = 192
    /** Unsharp amount after merging (the gathering kernel and the sensor footprint both soften). */
    internal var SHARPEN = 1.3f
    internal var SHARPEN_LIMIT = 22f

    /** Rows of 0xAARRGGBB pixels, read on demand. */
    interface Source {
        val width: Int
        val height: Int
        /** Fills [out] with rows [y0, y1) (clamped to the image by the caller). */
        fun read(y0: Int, y1: Int, out: IntArray)
    }

    class ArraySource(override val width: Int, override val height: Int, private val px: IntArray) : Source {
        override fun read(y0: Int, y1: Int, out: IntArray) = System.arraycopy(px, y0 * width, out, 0, (y1 - y0) * width)
    }

    class BitmapSource(private val bmp: Bitmap) : Source {
        override val width get() = bmp.width
        override val height get() = bmp.height
        override fun read(y0: Int, y1: Int, out: IntArray) = bmp.getPixels(out, 0, width, 0, y0, width, y1 - y0)
    }

    /**
     * Merges [frames] (frame 0 is the reference; [shifts] from [NightMerge.align], frame k's pixel
     * (x + dx, y + dy) shows the reference's (x, y)) onto an [outW]×[outH] grid. Finished rows are handed
     * to [sink] (y0, rowCount, pixels) in no particular order.
     */
    internal suspend fun merge(
        frames: List<Source>, shifts: List<Pair<Float, Float>>, outW: Int, outH: Int,
        sink: suspend (Int, Int, IntArray) -> Unit, onProgress: (Int) -> Unit = {},
    ) = coroutineScope {
        val w = frames[0].width; val h = frames[0].height
        val sx = w.toFloat() / outW; val sy = h.toFloat() / outH
        val inv2s2 = 1f / (2f * SIGMA * SIGMA)
        val bands = (0 until outH step BAND).toList()
        var done = 0
        val progressLock = Mutex()
        // A few strips at a time keeps memory flat while using every core.
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        bands.chunked(threads).forEach { group ->
            group.map { by0 ->
                async(Dispatchers.Default) {
                    ensureActive()
                    val by1 = min(outH, by0 + BAND)
                    // Compute one extra row above and below for the sharpening pass.
                    val cy0 = max(0, by0 - 1); val cy1 = min(outH, by1 + 1)
                    val rows = cy1 - cy0
                    val acc = IntArray(outW * rows)
                    // Input rows each frame needs for this strip.
                    val refY0 = (cy0 + 0.5f) * sy - 0.5f; val refY1 = (cy1 - 0.5f) * sy - 0.5f
                    val bufs = frames.mapIndexed { k, f ->
                        val dy = shifts[k].second
                        val r0 = (floor(refY0 + dy).toInt() - 1).coerceIn(0, h - 1)
                        val r1 = (ceil(refY1 + dy).toInt() + 2).coerceIn(r0 + 1, h)
                        val buf = IntArray((r1 - r0) * w)
                        f.read(r0, r1, buf)
                        Triple(buf, r0, r1)
                    }
                    val refBuf = bufs[0]
                    for (oy in cy0 until cy1) {
                        val y = (oy + 0.5f) * sy - 0.5f
                        for (ox in 0 until outW) {
                            val x = (ox + 0.5f) * sx - 0.5f
                            // Reference value here (bilinear), to judge whether other frames agree.
                            val refLuma = lumaAt(refBuf.first, refBuf.second, refBuf.third, w, x, y)
                            val tol = 10f + refLuma / 14f
                            var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                            for (k in frames.indices) {
                                val (buf, r0, r1) = bufs[k]
                                val u = x + shifts[k].first; val v = y + shifts[k].second
                                val i0 = floor(u).toInt(); val j0 = floor(v).toInt()
                                for (j in j0..j0 + 1) {
                                    if (j < r0 || j >= r1) continue
                                    val dv = j - v
                                    val row = (j - r0) * w
                                    for (i in i0..i0 + 1) {
                                        if (i < 0 || i >= w) continue
                                        val du = i - u
                                        var wt = exp(-(du * du + dv * dv) * inv2s2)
                                        val c = buf[row + i]
                                        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                                        if (k > 0) {
                                            // Robustness: fade out samples that don't match the reference (motion).
                                            val diff = abs((r * 54 + g * 183 + b * 19 shr 8) - refLuma)
                                            if (diff > tol) wt *= max(0f, 1f - (diff - tol) / (2f * tol))
                                        }
                                        if (wt <= 1e-4f) continue
                                        sr += r * wt; sg += g * wt; sb += b * wt; sw += wt
                                    }
                                }
                            }
                            acc[(oy - cy0) * outW + ox] = if (sw > 0f) {
                                (0xFF shl 24) or (clamp8(sr / sw) shl 16) or (clamp8(sg / sw) shl 8) or clamp8(sb / sw)
                            } else 0xFF000000.toInt()
                        }
                    }
                    val out = sharpen(acc, outW, rows, cy0, by0, by1)
                    sink(by0, by1 - by0, out)
                    progressLock.withLock { done++; onProgress(done * 100 / bands.size) }
                }
            }.awaitAll()
        }
    }

    private fun lumaAt(buf: IntArray, r0: Int, r1: Int, w: Int, x: Float, y: Float): Float {
        val xi = x.coerceIn(0f, (w - 1).toFloat()); val yi = y.coerceIn(r0.toFloat(), (r1 - 1).toFloat())
        val x0 = xi.toInt(); val y0 = yi.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, r1 - 1)
        val tx = xi - x0; val ty = yi - y0
        fun l(xx: Int, yy: Int): Float { val c = buf[(yy - r0) * w + xx]; return (((c shr 16) and 0xFF) * 54 + ((c shr 8) and 0xFF) * 183 + (c and 0xFF) * 19 shr 8).toFloat() }
        val a = l(x0, y0) + (l(x1, y0) - l(x0, y0)) * tx
        val b = l(x0, y1) + (l(x1, y1) - l(x0, y1)) * tx
        return a + (b - a) * ty
    }

    /** Gentle 3×3 unsharp mask on luma, rows [by0, by1) of a strip computed from [cy0] (one spare row each side). */
    private fun sharpen(acc: IntArray, w: Int, rows: Int, cy0: Int, by0: Int, by1: Int): IntArray {
        val out = IntArray(w * (by1 - by0))
        val amount = SHARPEN
        for (oy in by0 until by1) {
            val r = oy - cy0
            val ru = max(0, r - 1); val rd = min(rows - 1, r + 1)
            for (x in 0 until w) {
                val c = acc[r * w + x]
                val xl = max(0, x - 1); val xr = min(w - 1, x + 1)
                fun lum(i: Int): Int { val p = acc[i]; return ((p shr 16) and 0xFF) * 54 + ((p shr 8) and 0xFF) * 183 + (p and 0xFF) * 19 shr 8 }
                val centre = lum(r * w + x)
                val blur = (lum(ru * w + x) + lum(rd * w + x) + lum(r * w + xl) + lum(r * w + xr) + 4 * centre) / 8f
                // Limited so strong edges don't get halos.
                val d = ((centre - blur) * amount).coerceIn(-SHARPEN_LIMIT, SHARPEN_LIMIT)
                out[(oy - by0) * w + x] = (0xFF shl 24) or
                    (clamp8(((c shr 16) and 0xFF) + d) shl 16) or (clamp8(((c shr 8) and 0xFF) + d) shl 8) or clamp8((c and 0xFF) + d)
            }
        }
        return out
    }

    private fun clamp8(v: Float): Int = (v + 0.5f).toInt().coerceIn(0, 255)

    /** Luma of a whole frame, read in strips (one byte per pixel, for alignment). */
    private fun luma(src: Source): ByteArray {
        val w = src.width; val h = src.height
        val out = ByteArray(w * h)
        val buf = IntArray(w * 256)
        var y = 0
        while (y < h) {
            val y1 = min(h, y + 256)
            src.read(y, y1, buf)
            for (i in 0 until (y1 - y) * w) {
                val c = buf[i]
                out[y * w + i] = ((((c shr 16) and 0xFF) * 54 + ((c shr 8) and 0xFF) * 183 + (c and 0xFF) * 19) shr 8).toByte()
            }
            y = y1
        }
        return out
    }

    /** Shift of each frame relative to frame 0 (frame 0 gets (0, 0)). */
    internal fun shiftsOf(frames: List<Source>): List<Pair<Float, Float>> {
        val w = frames[0].width; val h = frames[0].height
        val refL = luma(frames[0])
        val ref8 = NightMerge.downLuma(refL, w, h, 8)
        val ref2 = NightMerge.downLuma(refL, w, h, 2)
        return listOf(0f to 0f) + frames.drop(1).map { f -> NightMerge.align(refL, ref8, ref2, luma(f), w, h) }
    }

    /**
     * Decodes the burst JPEGs, aligns and merges them. Returns the [SCALE]× bitmap (sensor orientation),
     * or null when the burst was unusable. [onProgress] 0..100.
     */
    suspend fun develop(jpegs: List<ByteArray>, onProgress: (Int) -> Unit): Bitmap? = withContext(Dispatchers.Default) {
        val t0 = System.currentTimeMillis()
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (Build.VERSION.SDK_INT >= 26) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val bitmaps = jpegs.mapNotNull { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size, opts) }.getOrNull() }
        val first = bitmaps.firstOrNull() ?: return@withContext null
        val frames = bitmaps.filter { it.width == first.width && it.height == first.height }.map { BitmapSource(it) }
        onProgress(10)
        try {
            val shifts = shiftsOf(frames)
            // Frames that moved a lot (a shake mid-burst) would only add blur; keep the ones near the reference.
            val keep = frames.indices.filter { k -> abs(shifts[k].first) < 40 && abs(shifts[k].second) < 40 }
            Log.i(TAG, "shifts=${shifts.map { "%.2f,%.2f".format(it.first, it.second) }} kept=${keep.size}/${frames.size}")
            onProgress(25)
            val outW = (first.width * SCALE).roundToInt(); val outH = (first.height * SCALE).roundToInt()
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val writeLock = Mutex()
            merge(keep.map { frames[it] }, keep.map { shifts[it] }, outW, outH,
                sink = { y0, rows, px -> writeLock.withLock { out.setPixels(px, 0, outW, 0, y0, outW, rows) } },
                onProgress = { p -> onProgress(25 + p * 70 / 100) })
            Log.i(TAG, "merged ${keep.size} frames to ${outW}x$outH in ${System.currentTimeMillis() - t0} ms")
            out
        } finally {
            bitmaps.forEach { it.recycle() }
        }
    }
}
