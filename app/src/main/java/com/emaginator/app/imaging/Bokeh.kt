package com.emaginator.app.imaging

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Synthetic shallow depth of field.
 *
 *  1. On-device segmentation finds the subject (any object via ML Kit subject segmentation,
 *     falling back to people-only selfie segmentation when Play services can't provide it).
 *  2. The mask is edge-refined against the photo with a guided filter (keeps hair and fine edges).
 *  3. The background is blurred with normalised convolution so the subject never bleeds into it,
 *     bright points bloom into round bokeh discs, and blur grows with distance from the subject
 *     like a real focal fall-off.
 */
object Bokeh {
    private const val TAG = "EmgBokeh"
    private const val WORK_EDGE = 1280

    class Mask(val w: Int, val h: Int, val data: FloatArray) {
        val coverage: Float get() = data.average().toFloat()
    }

    /** f-number → blur strength 0..1 (f/1.4 ≈ 1). */
    fun strengthFor(fNumber: Float): Float = (1.4f / fNumber).pow(0.85f).coerceIn(0f, 1f)

    /**
     * The one subject to keep sharp. People come first (the person model is tuned for hair and
     * skin edges). Otherwise only the single main object, the one nearest the centre, is kept;
     * other salient things like desks, chairs and paintings stay in the background and get blurred.
     */
    suspend fun subjectMask(src: Bitmap): Mask? = withContext(Dispatchers.Default) {
        val small = scaleTo(src, 1024)
        val people = runCatching { selfie(small) }.onFailure { Log.w(TAG, "selfie segmentation failed", it) }.getOrNull()
        Log.i(TAG, "person mask coverage=${people?.coverage}")
        val mask = people?.takeIf { it.coverage in 0.03f..0.9f }
            ?: runCatching { mainSubject(small) }.onFailure { Log.w(TAG, "subject segmentation unavailable", it) }.getOrNull()
                ?.also { Log.i(TAG, "main subject coverage=${it.coverage}") }
                ?.takeIf { it.coverage in 0.01f..0.9f }
        if (small !== src) small.recycle()
        mask
    }

    private suspend fun mainSubject(bmp: Bitmap): Mask {
        val client = SubjectSegmentation.getClient(
            SubjectSegmenterOptions.Builder()
                .enableMultipleSubjects(SubjectSegmenterOptions.SubjectResultOptions.Builder().enableConfidenceMask().build())
                .build()
        )
        try {
            val res = client.process(InputImage.fromBitmap(bmp, 0)).await()
            val w = bmp.width; val h = bmp.height
            val cx = w / 2f; val cy = h * 0.45f
            val diag = sqrt((w * w + h * h).toFloat())
            // Biggest subject near the centre wins.
            val best = res.subjects.maxByOrNull { s ->
                val sx = s.startX + s.width / 2f; val sy = s.startY + s.height / 2f
                val d = sqrt((sx - cx) * (sx - cx) + (sy - cy) * (sy - cy)) / diag
                (s.width * s.height).toFloat() / (1f + 6f * d)
            } ?: error("no subject")
            val data = FloatArray(w * h)
            val fb = best.confidenceMask ?: error("no mask")
            fb.rewind()
            for (y in 0 until best.height) for (x in 0 until best.width) {
                val gx = best.startX + x; val gy = best.startY + y
                if (gx in 0 until w && gy in 0 until h) data[gy * w + gx] = fb.get(y * best.width + x)
            }
            Log.i(TAG, "subjects=${res.subjects.size}, kept one at ${best.startX},${best.startY} ${best.width}x${best.height}")
            return Mask(w, h, data)
        } finally { client.close() }
    }

    private suspend fun selfie(bmp: Bitmap): Mask {
        val client = Segmentation.getClient(
            SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build()
        )
        try {
            val m = client.process(InputImage.fromBitmap(bmp, 0)).await()
            val buf = m.buffer.asFloatBuffer()
            val data = FloatArray(m.width * m.height)
            buf.get(data)
            return Mask(m.width, m.height, data)
        } finally { client.close() }
    }

    /**
     * Renders the depth effect. [strength] 0..1 (see [strengthFor]).
     * Returns a new bitmap the size of [src].
     */
    suspend fun render(src: Bitmap, mask: Mask, strength: Float): Bitmap = withContext(Dispatchers.Default) {
        val t0 = System.currentTimeMillis()
        Log.i(TAG, "render ${src.width}x${src.height} strength=$strength coverage=${mask.coverage}")
        val small = scaleTo(src, WORK_EDGE)
        val w = small.width; val h = small.height; val n = w * h
        val px = PixelIO.read(small)
        if (small !== src) small.recycle()

        // Linear-light channels (blurring in linear light keeps highlights bright, like real optics).
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n); val luma = FloatArray(n)
        for (i in 0 until n) {
            val c = px[i]
            val rr = ((c shr 16) and 0xFF) / 255f; val gg = ((c shr 8) and 0xFF) / 255f; val bb = (c and 0xFF) / 255f
            val l = 0.2126f * rr + 0.7152f * gg + 0.0722f * bb
            luma[i] = l
            // Linear light; only the disc pass adds extra energy for highlights.
            r[i] = rr * rr; g[i] = gg * gg; b[i] = bb * bb
        }

        // Mask at working resolution, edge-refined.
        var m = resample(mask, w, h)
        m = guided(luma, m, w, h, radius = max(2, max(w, h) / 220), eps = 0.0008f)
        for (i in 0 until n) m[i] = smooth(0.35f, 0.65f, m[i])

        // Distance from the subject → blur ramps up away from it (focal plane fall-off).
        val dist = distanceFromSubject(m, w, h)
        val ramp = max(w, h) * 0.10f

        val R = (strength * max(w, h) * 0.034f).coerceAtLeast(1f)
        val wBg = FloatArray(n) { val v = 1f - m[it]; v * v }
        val far = blurWeighted(r, g, b, wBg, w, h, R)
        val near = blurWeighted(r, g, b, wBg, w, h, R * 0.35f)
        val discs = highlightDiscs(r, g, b, wBg, luma, w, h, R)

        val out = IntArray(n)
        for (i in 0 until n) {
            val t = smooth(0f, ramp, dist[i])
            var rr = near[0][i] + (far[0][i] - near[0][i]) * t + discs[0][i] * t
            var gg = near[1][i] + (far[1][i] - near[1][i]) * t + discs[1][i] * t
            var bb = near[2][i] + (far[2][i] - near[2][i]) * t + discs[2][i] * t
            // Back to display gamma; boosted highlight energy saturates into bright discs.
            rr = sqrt(rr.coerceIn(0f, 1f)); gg = sqrt(gg.coerceIn(0f, 1f)); bb = sqrt(bb.coerceIn(0f, 1f))
            out[i] = (0xFF shl 24) or (to8(rr) shl 16) or (to8(gg) shl 8) or to8(bb)
        }
        // Composite at full resolution: sharp subject over the lens blur, both upsampled on the fly
        // from the working-size arrays (no full-size intermediate copies, so big photos fit in memory).
        val fw = src.width; val fh = src.height
        val full = PixelIO.read(src)
        val sx = w.toFloat() / fw; val sy = h.toFloat() / fh
        ImageEngine.parallelRows(fh) { y0, y1 ->
            for (y in y0 until y1) {
                val my = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (h - 1).toFloat())
                val yA = my.toInt(); val yB = min(yA + 1, h - 1); val ty = my - yA
                for (x in 0 until fw) {
                    val mx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (w - 1).toFloat())
                    val xA = mx.toInt(); val xB = min(xA + 1, w - 1); val tx = mx - xA
                    val iAA = yA * w + xA; val iAB = yA * w + xB; val iBA = yB * w + xA; val iBB = yB * w + xB
                    val a = m[iAA] + (m[iAB] - m[iAA]) * tx
                    val c = m[iBA] + (m[iBB] - m[iBA]) * tx
                    val k = a + (c - a) * ty
                    val i = y * fw + x
                    if (k < 0.999f) full[i] = mix(bilerp(out[iAA], out[iAB], out[iBA], out[iBB], tx, ty), full[i], k)
                }
            }
        }
        PixelIO.create(full, fw, fh, like = src).also { Log.i(TAG, "render done in ${System.currentTimeMillis() - t0} ms") }
    }

    private fun bilerp(c00: Int, c10: Int, c01: Int, c11: Int, tx: Float, ty: Float): Int {
        fun ch(s: Int): Int {
            val a = ((c00 shr s) and 0xFF) + (((c10 shr s) and 0xFF) - ((c00 shr s) and 0xFF)) * tx
            val b = ((c01 shr s) and 0xFF) + (((c11 shr s) and 0xFF) - ((c01 shr s) and 0xFF)) * tx
            return (a + (b - a) * ty).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    // ------------------------------------------------------------------ helpers

    private fun mix(bg: Int, fg: Int, k: Float): Int {
        if (k >= 0.999f) return fg
        if (k <= 0.001f) return bg
        val r = (((bg shr 16) and 0xFF) * (1 - k) + ((fg shr 16) and 0xFF) * k).roundToInt()
        val g = (((bg shr 8) and 0xFF) * (1 - k) + ((fg shr 8) and 0xFF) * k).roundToInt()
        val b = ((bg and 0xFF) * (1 - k) + (fg and 0xFF) * k).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Normalised convolution: blur(colour·w) / blur(w). Gaussian via three box passes. */
    private fun blurWeighted(r: FloatArray, g: FloatArray, b: FloatArray, wt: FloatArray, w: Int, h: Int, radius: Float): Array<FloatArray> {
        val n = w * h
        val rw = FloatArray(n) { r[it] * wt[it] }
        val gw = FloatArray(n) { g[it] * wt[it] }
        val bw = FloatArray(n) { b[it] * wt[it] }
        val ww = wt.copyOf()
        val box = max(1, (radius / 1.7f).roundToInt())
        val tmp = FloatArray(max(w, h))
        for (arr in arrayOf(rw, gw, bw, ww)) repeat(3) { boxBlur(arr, w, h, box, tmp) }
        for (i in 0 until n) {
            val d = ww[i]
            if (d > 1e-4f) { rw[i] /= d; gw[i] /= d; bw[i] /= d }
            else { rw[i] = r[i]; gw[i] = g[i]; bw[i] = b[i] }
        }
        return arrayOf(rw, gw, bw)
    }

    /** Scatters round discs from bright background points — the classic "bokeh balls". */
    private fun highlightDiscs(
        r: FloatArray, g: FloatArray, b: FloatArray, wt: FloatArray, luma: FloatArray, w: Int, h: Int, radius: Float,
    ): Array<FloatArray> {
        val n = w * h
        val or = FloatArray(n); val og = FloatArray(n); val ob = FloatArray(n)
        val rad = radius.roundToInt()
        if (rad < 3) return arrayOf(or, og, ob)
        val area = (Math.PI * rad * rad).toFloat()
        val step = 2
        val offsets = ArrayList<Int>()
        for (dy in -rad..rad) for (dx in -rad..rad) if (dx * dx + dy * dy <= rad * rad) offsets += (dy shl 16) or (dx and 0xFFFF)
        var stamped = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = y * w + x
                val e = luma[i] - 0.82f
                if (e > 0f && wt[i] > 0.5f && stamped < 6000) {
                    stamped++
                    val k = e * 2.2f * step * step / area
                    val cr = r[i] * k; val cg = g[i] * k; val cb = b[i] * k
                    for (o in offsets) {
                        val dy = o shr 16; val dx = (o and 0xFFFF).toShort().toInt()
                        val xx = x + dx; val yy = y + dy
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                        val j = yy * w + xx
                        or[j] += cr; og[j] += cg; ob[j] += cb
                    }
                }
                x += step
            }
            y += step
        }
        return arrayOf(or, og, ob)
    }

    /** Two-pass chamfer distance (pixels) from the subject (mask > 0.5). */
    private fun distanceFromSubject(m: FloatArray, w: Int, h: Int): FloatArray {
        val inf = 1e9f
        val d = FloatArray(w * h) { if (m[it] > 0.5f) 0f else inf }
        val a = 1f; val diag = 1.4142f
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var v = d[i]
            if (x > 0) v = min(v, d[i - 1] + a)
            if (y > 0) {
                v = min(v, d[i - w] + a)
                if (x > 0) v = min(v, d[i - w - 1] + diag)
                if (x < w - 1) v = min(v, d[i - w + 1] + diag)
            }
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            var v = d[i]
            if (x < w - 1) v = min(v, d[i + 1] + a)
            if (y < h - 1) {
                v = min(v, d[i + w] + a)
                if (x < w - 1) v = min(v, d[i + w + 1] + diag)
                if (x > 0) v = min(v, d[i + w - 1] + diag)
            }
            d[i] = v
        }
        val maxD = (w + h).toFloat()
        for (i in d.indices) if (d[i] > maxD) d[i] = maxD
        return d
    }

    private fun resample(mask: Mask, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val sx = mask.w.toFloat() / w; val sy = mask.h.toFloat() / h
        for (y in 0 until h) {
            val my = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, (mask.h - 1).toFloat())
            val y0 = my.toInt(); val y1 = min(y0 + 1, mask.h - 1); val ty = my - y0
            for (x in 0 until w) {
                val mx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (mask.w - 1).toFloat())
                val x0 = mx.toInt(); val x1 = min(x0 + 1, mask.w - 1); val tx = mx - x0
                val a = mask.data[y0 * mask.w + x0] + (mask.data[y0 * mask.w + x1] - mask.data[y0 * mask.w + x0]) * tx
                val c = mask.data[y1 * mask.w + x0] + (mask.data[y1 * mask.w + x1] - mask.data[y1 * mask.w + x0]) * tx
                out[y * w + x] = a + (c - a) * ty
            }
        }
        return out
    }

    /** Guided filter: the mask follows the photo's real edges. */
    private fun guided(guide: FloatArray, p: FloatArray, w: Int, h: Int, radius: Int, eps: Float): FloatArray {
        val n = w * h
        val tmp = FloatArray(max(w, h))
        fun mean(a: FloatArray): FloatArray { val c = a.copyOf(); boxBlur(c, w, h, radius, tmp); return c }
        val mI = mean(guide)
        val mP = mean(p)
        val mIP = mean(FloatArray(n) { guide[it] * p[it] })
        val mII = mean(FloatArray(n) { guide[it] * guide[it] })
        val a = FloatArray(n); val b = FloatArray(n)
        for (i in 0 until n) {
            val cov = mIP[i] - mI[i] * mP[i]
            val v = mII[i] - mI[i] * mI[i]
            a[i] = cov / (v + eps)
            b[i] = mP[i] - a[i] * mI[i]
        }
        val ma = mean(a); val mb = mean(b)
        return FloatArray(n) { (ma[it] * guide[it] + mb[it]).coerceIn(0f, 1f) }
    }

    /** In-place separable box blur with running sums. */
    private fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int, tmp: FloatArray) {
        if (r < 1) return
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (k in -r..r) sum += a[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[x] = sum * inv
                sum += a[row + min(x + r + 1, w - 1)] - a[row + max(x - r, 0)]
            }
            System.arraycopy(tmp, 0, a, row, w)
        }
        for (x in 0 until w) {
            var sum = 0f
            for (k in -r..r) sum += a[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                tmp[y] = sum * inv
                sum += a[min(y + r + 1, h - 1) * w + x] - a[max(y - r, 0) * w + x]
            }
            for (y in 0 until h) a[y * w + x] = tmp[y]
        }
    }

    private fun scaleTo(src: Bitmap, edge: Int): Bitmap {
        val long = max(src.width, src.height)
        if (long <= edge) return src
        val s = edge.toFloat() / long
        return Bitmap.createScaledBitmap(src, max(1, (src.width * s).roundToInt()), max(1, (src.height * s).roundToInt()), true)
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun to8(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
}

/** Minimal Play-services Task → coroutine bridge. */
suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
