package com.emaginator.app.imaging

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Full image pipeline:
 *  detail (noise reduction + smart sharpening) → local tone (shadows/highlights/clarity, edge-aware)
 *  → colour LUT → vignette → grain.
 *
 * Runs on all CPU cores and is cancellable, so the editor can re-render while a slider moves.
 */
object ImageEngine {

    suspend fun process(
        src: Bitmap,
        adjustments: Adjustments,
        grade: Grade = Grade.None,
        locals: List<LocalEdit> = emptyList(),
        subject: Bokeh.Mask? = null,
    ): Bitmap = withContext(Dispatchers.Default) {
        val w = src.width
        val h = src.height
        val px = PixelIO.read(src)
        render(px, w, h, adjustments, grade, locals, subject)
        PixelIO.create(px, w, h, like = src)
    }

    /**
     * One local edit, ready to run: its own colour table (global + local controls, same grade) and, when it
     * changes shadows / highlights / clarity, its own tone-gain table and clarity amount.
     */
    private class LocalPass(
        val shape: MaskShape,
        val amount: Float,
        val lut: ColorLut,
        val tone: Boolean,
        val clarity: Float,
        val toneGain: FloatArray?,
        val subject: Bokeh.Mask?,
    ) {
        /** Mask weight × amount at pixel centre ([fx], [fy]) in 0..1 picture coordinates. */
        fun weight(fx: Float, fy: Float, aspect: Float): Float {
            val m = if (subject != null) {
                val v = sampleMask(subject, fx, fy)
                if (shape.invert) 1f - v else v
            } else MaskShape.weight(shape, fx, fy, aspect)
            return (m * amount).coerceIn(0f, 1f)
        }

        /** Bilinear sample in normalised coordinates, so a mask of any size covers the whole picture. */
        private fun sampleMask(mk: Bokeh.Mask, fx: Float, fy: Float): Float {
            val sx = (fx * mk.w - 0.5f).coerceIn(0f, (mk.w - 1).toFloat())
            val sy = (fy * mk.h - 0.5f).coerceIn(0f, (mk.h - 1).toFloat())
            val x0 = sx.toInt(); val y0 = sy.toInt()
            val x1 = min(x0 + 1, mk.w - 1); val y1 = min(y0 + 1, mk.h - 1)
            val tx = sx - x0; val ty = sy - y0
            val d = mk.data
            val a = d[y0 * mk.w + x0] + (d[y0 * mk.w + x1] - d[y0 * mk.w + x0]) * tx
            val b = d[y1 * mk.w + x0] + (d[y1 * mk.w + x1] - d[y1 * mk.w + x0]) * tx
            return (a + (b - a) * ty).coerceIn(0f, 1f)
        }
    }

    private fun localPasses(adj: Adjustments, grade: Grade, locals: List<LocalEdit>, subject: Bokeh.Mask?): Array<LocalPass> =
        locals.mapNotNull { e ->
            if (e.isIdentity) return@mapNotNull null
            val mk = if (e.shape is MaskShape.Subject) {
                // No subject found (or a malformed mask): a subject edit has nothing to apply to.
                if (subject == null || subject.w <= 0 || subject.h <= 0 || subject.data.size < subject.w * subject.h) {
                    return@mapNotNull null
                }
                subject
            } else null
            val combined = (adj + e.local).clamped()
            val tone = combined.shadows != adj.shadows || combined.highlights != adj.highlights ||
                combined.clarity != adj.clarity
            LocalPass(
                shape = e.shape,
                amount = e.amount.coerceIn(0f, 1f),
                lut = ColorLut.build(combined, grade),
                tone = tone,
                clarity = combined.clarity,
                toneGain = if (tone) buildToneGain(combined) else null,
                subject = mk,
            )
        }.toTypedArray()

    /**
     * The whole pipeline on non-premultiplied 0xAARRGGBB pixels, written back into [px] (opaque).
     * Kept free of android.graphics so the maths can be unit-tested on the JVM.
     *
     * Local edits: each one has its own colour table built from (global + local) controls; per pixel its
     * input is the global pre-table colour (re-toned with the combined shadows / highlights / clarity when
     * the edit changes those), and its output is mixed over the result by the mask weight, in list order.
     * That costs one extra table lookup per edit where its mask is non-zero, and no full-size buffers.
     */
    internal suspend fun render(
        px: IntArray,
        w: Int,
        h: Int,
        adjustments: Adjustments,
        grade: Grade = Grade.None,
        locals: List<LocalEdit> = emptyList(),
        subject: Bokeh.Mask? = null,
    ) {
        val adj = adjustments.clamped()

        val lut = ColorLut.build(adj, grade)
        val passes = localPasses(adj, grade, locals, subject)
        val localTone = passes.any { it.tone }
        val longEdge = max(w, h)
        val luma: FloatArray? = if (adj.needsDetail) computeLuma(px, w, h) else null
        // The base grid is also needed when only a local edit touches shadows / highlights / clarity. With the
        // global controls neutral its gain table is exactly 1 and the clarity term is skipped, so the global
        // result is unchanged by building it.
        val base: BaseGrid? = if (adj.needsLocal || localTone) BaseGrid.build(px, w, h) else null
        val denoise = adj.denoise
        // Colour noise lives at a coarser scale than luma noise (demosaicing and the ISP's own filtering smear
        // it into blotches), so it is cleaned on a low-resolution grid. A wider filter at the top of the slider.
        val chroma: ChromaGrid? = if (luma != null && denoise > 0.001f) {
            ChromaGrid.build(px, luma, w, h, radius = 2 + (denoise * 2.2f).toInt())
        } else null
        val toneGain = buildToneGain(adj)

        val sharpenAmt = adj.sharpness * 1.9f
        // Luma noise is cored in two bands: the finest detail (pixel-level grain) and the next octave down
        // (2–4 px mottling that fine coring alone leaves behind). The coarse band carries less noise, so a lower threshold.
        // The curve rises early: on a straight line the camera's 0.06–0.12 cored under one 8-bit level and did
        // nothing; now they clean ~1.5–2.5 levels of grain (light, edge-safe), while 1.0 is as strong as before.
        val curve = denoise.pow(0.6f)
        val denoiseT = curve * 0.035f
        val denoiseT2 = curve * 0.022f
        // Chroma: how far each pixel's colour may be pulled to the smoothed colour, and how many times the
        // photo's own measured colour noise a difference may be and still count as noise. Colour cleanup
        // leaves luma alone, so it can start firmly: camera values (0.06–0.12) take out about a quarter to a
        // third of the colour noise, the slider top nearly all of it plus faint colour texture.
        val chromaPull = min(1f, sqrt(denoise * 3f))
        val chromaK = 1.6f + 2.4f * denoise
        val soften = adj.soften
        val zoomAmt = adj.zoomSharpen * 2.4f
        val clarity = adj.clarity
        val halation = adj.halation
        val wide = longEdge > 2400
        val coarse = denoiseT2 > 0f || zoomAmt > 0f
        val cx = w / 2f
        val cy = h / 2f
        val vig = adj.vignette
        val grainAmt = adj.grain * 0.085f
        val grainScale = max(1f, longEdge / 1600f)
        val aspect = w / h.toFloat()
        val invW = 1f / w
        val invH = 1f / h

        parallelRows(h) { y0, y1 ->
            val rgb = FloatArray(3)
            val cs = FloatArray(2)
            for (y in y0 until y1) {
                val row = y * w
                val fy = (y + 0.5f) * invH
                for (x in 0 until w) {
                    val i = row + x
                    val c = px[i]
                    var r = ((c shr 16) and 0xFF) / 255f
                    var g = ((c shr 8) and 0xFF) / 255f
                    var b = (c and 0xFF) / 255f
                    val yv = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    var dY = 0f

                    if (luma != null) {
                        val li = luma[i]
                        val ys = if (wide) blur5(luma, w, h, x, y) else blur3(luma, w, h, x, y)
                        val yc = if (coarse) blur5(luma, w, h, x, y, 2) else ys
                        var d = li - ys
                        var dc = ys - yc
                        if (denoiseT > 0f) {
                            val nd = core(d, denoiseT)
                            dY += nd - d
                            d = nd
                            val ndc = core(dc, denoiseT2)
                            dY += ndc - dc
                            dc = ndc
                        }
                        if (chroma != null) {
                            // Pull the pixel's colour (r−y, b−y) toward the smoothed colour, but only by as much as
                            // the difference looks like noise: a big difference is real colour detail and is kept.
                            // Luma is untouched, so this cannot soften edges or texture.
                            chroma.sample(x, y, ys, cs)
                            val crP = r - yv
                            val cbP = b - yv
                            val er = cs[0] - crP
                            val eb = cs[1] - cbP
                            // The gate is the noise level measured at this brightness (shadows are noisier), and it
                            // closes steeply: differences under it are pulled almost fully, ones 2× over it hardly.
                            val t = chroma.noiseAt(yv) * chromaK
                            val q = (er * er + eb * eb) / (t * t)
                            val pull = chromaPull / (1f + q * q)
                            r = yv + crP + er * pull
                            b = yv + cbP + eb * pull
                            g = (yv - 0.2126f * r - 0.0722f * b) / 0.7152f
                        }
                        if (soften > 0f) {
                            // Uniformly scale the finest detail: calibrates an over-sharpened ISP down
                            // to the stock camera's level (detail, grain and edge strength together).
                            dY -= d * soften
                            d *= (1f - soften)
                        }
                        var sh = 0f
                        if (sharpenAmt > 0f) {
                            val mask = smooth(0.0025f, 0.014f, abs(d))
                            sh += d * sharpenAmt * mask
                        }
                        if (zoomAmt > 0f) {
                            // Enlarged crops carry their detail at ~2 px scale and at low contrast:
                            // wider kernel and a much lower noise gate than normal sharpening.
                            val dz = d + dc
                            val mask = smooth(0.0008f, 0.005f, abs(dz))
                            sh += dz * zoomAmt * mask
                        }
                        if (sh != 0f) dY += limitOvershoot(luma, w, h, x, y, li + dY, sh, zoomAmt > 0f)
                    }

                    // Detail-stage colour and luma delta, kept for local edits that re-tone the pixel.
                    val dRaw = dY
                    val rIn = r; val gIn = g; val bIn = b
                    var yb = 0f
                    var gain = 1f
                    if (base != null) {
                        yb = base.sample(x, y)
                        if (clarity != 0f) {
                            val mid = 4f * yv * (1f - yv)
                            dY += (yv - yb) * clarity * 0.95f * mid
                        }
                        gain = gainAt(toneGain, yb)
                    }

                    r = (r + dY) * gain
                    g = (g + dY) * gain
                    b = (b + dY) * gain

                    var glow = 0f
                    if (halation > 0f && base != null) {
                        // Film halation: light scattering back through the base glows red-orange around highlights.
                        glow = base.sampleGlow(x, y) * halation
                        r += glow * 0.55f; g += glow * 0.16f; b += glow * 0.04f
                    }

                    lut.apply(r, g, b, rgb)
                    val preR = r; val preG = g; val preB = b
                    r = rgb[0]; g = rgb[1]; b = rgb[2]

                    if (passes.isNotEmpty()) {
                        val fx = (x + 0.5f) * invW
                        for (k in passes.indices) {
                            val p = passes[k]
                            val m = p.weight(fx, fy, aspect)
                            if (m <= 0f) continue
                            if (p.tone && base != null) {
                                var dl = dRaw
                                if (p.clarity != 0f) dl += (yv - yb) * p.clarity * 0.95f * (4f * yv * (1f - yv))
                                val gl = gainAt(p.toneGain!!, yb)
                                p.lut.apply(
                                    (rIn + dl) * gl + glow * 0.55f,
                                    (gIn + dl) * gl + glow * 0.16f,
                                    (bIn + dl) * gl + glow * 0.04f,
                                    rgb,
                                )
                            } else {
                                p.lut.apply(preR, preG, preB, rgb)
                            }
                            r += (rgb[0] - r) * m; g += (rgb[1] - g) * m; b += (rgb[2] - b) * m
                        }
                    }

                    if (vig > 0f) {
                        val dx = (x - cx) / cx
                        val dyy = (y - cy) / cy
                        val rr = (dx * dx + dyy * dyy) * 0.5f
                        val f = 1f - vig * 0.7f * smooth(0.18f, 1.05f, rr)
                        r *= f; g *= f; b *= f
                    }
                    if (grainAmt > 0f) {
                        val n = grain(x, y, grainScale)
                        val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        val amp = grainAmt * (0.35f + 2.6f * l * (1f - l))
                        r += n * amp; g += n * amp; b += n * amp
                    }

                    px[i] = (0xFF shl 24) or
                        (to8(r) shl 16) or (to8(g) shl 8) or to8(b)
                }
            }
        }
    }

    /** Soft coring: differences well under [t] (noise) shrink towards 0, larger ones (detail) pass almost unchanged. */
    private fun core(d: Float, t: Float): Float {
        val d2 = d * d
        return d * (d2 / (d2 + t * t))
    }

    /**
     * The part of sharpening [sh] to apply to a pixel whose luma is now [y0].
     *
     * Halos are overshoot: an edge pixel pushed brighter than anything around it, or darker. So the
     * result may only go a small margin past the local 3×3 min/max (zoom sharpening, which works at
     * ~2 px, also looks 2 px out), and approaches that margin softly so peaks don't flatten into plateaus.
     * Within the range the full sharpening goes through, which is what makes the edge itself steeper.
     */
    private fun limitOvershoot(l: FloatArray, w: Int, h: Int, x: Int, y: Int, y0: Float, sh: Float, wide: Boolean): Float {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        val xa = max(x - 1, 0); val xb = min(x + 1, w - 1)
        for (yy in max(y - 1, 0)..min(y + 1, h - 1)) {
            val o = yy * w
            for (xx in xa..xb) {
                val v = l[o + xx]
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
        }
        if (wide) {
            for (j in -1..1) for (k in -1..1) {
                if (j == 0 && k == 0) continue
                val v = l[(y + 2 * j).coerceIn(0, h - 1) * w + (x + 2 * k).coerceIn(0, w - 1)]
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
        }
        // A little overshoot reads as crispness; a halo starts where it becomes a visible band.
        val m = 0.006f + 0.05f * (hi - lo)
        val top = max(hi, y0)
        val bot = min(lo, y0)
        val t = y0 + sh
        val out = when {
            t > top -> { val o = t - top; top + o * m / (o + m) }
            t < bot -> { val o = bot - t; bot - o * m / (o + m) }
            else -> t
        }
        return out - y0
    }

    /**
     * Film grain: two octaves of smooth value noise (random values on a lattice, interpolated with a
     * smoothstep), so grains are soft round clumps of about [scale] px rather than square blocks.
     * Zero-mean, with the same spread as one uniform random value per pixel.
     */
    internal fun grain(x: Int, y: Int, scale: Float): Float =
        (valueNoise(x, y, scale, 0) + 0.6f * valueNoise(x, y, scale * 2f, 1)) / 1.6f

    private fun valueNoise(x: Int, y: Int, scale: Float, seed: Int): Float {
        val fx = x / scale
        val fy = y / scale
        val ix = fx.toInt(); val iy = fy.toInt()
        val sx = fade(fx - ix); val sy = fade(fy - iy)
        val ox = ix + seed * 7919; val oy = iy + seed * 6271
        val n0 = (hash(ox, oy) - 0.5f) * (1f - sx) + (hash(ox + 1, oy) - 0.5f) * sx
        val n1 = (hash(ox, oy + 1) - 0.5f) * (1f - sx) + (hash(ox + 1, oy + 1) - 0.5f) * sx
        val n = n0 * (1f - sy) + n1 * sy
        // Interpolating averages the lattice values, which lowers the spread between lattice points
        // (to half, mid-cell). Dividing by the weights' norm keeps it even everywhere, so the lattice
        // can't show through as a pattern of stronger and weaker grain.
        val norm = sqrt(((1f - sx) * (1f - sx) + sx * sx) * ((1f - sy) * (1f - sy) + sy * sy))
        return n / norm
    }

    private fun fade(t: Float) = t * t * (3f - 2f * t)

    /** [buildToneGain] table read at base luminance [yb], linearly interpolated. */
    private fun gainAt(t: FloatArray, yb: Float): Float {
        val gi = yb.coerceIn(0f, 1f) * 255f
        val i0 = gi.toInt()
        return t[i0] + (t[i0 + 1] - t[i0]) * (gi - i0)
    }

    /** Local shadow/highlight gain as a function of the smoothed (base) luminance. */
    private fun buildToneGain(a: Adjustments): FloatArray {
        val shadows = a.shadows + 0.12f * a.natural
        val highlights = a.highlights - 0.06f * a.natural
        val t = FloatArray(257)
        for (i in 0..256) {
            val yb = min(i, 255) / 255f
            val sm = 1f - smooth(0.0f, 0.6f, yb)
            val hm = smooth(0.42f, 1.0f, yb)
            // Shadows lift is gentler right at black to keep depth.
            val shadowEv = shadows * 1.15f * sm * smooth(0f, 0.06f, yb + 0.02f)
            val highEv = highlights * 0.85f * hm
            t[i] = 2f.pow(shadowEv + highEv)
        }
        return t
    }

    private fun computeLuma(px: IntArray, w: Int, h: Int): FloatArray {
        val l = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            l[i] = (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
        }
        return l
    }

    private fun blur3(l: FloatArray, w: Int, h: Int, x: Int, y: Int): Float {
        val x0 = max(x - 1, 0); val x2 = min(x + 1, w - 1)
        val y0 = max(y - 1, 0) * w; val y1 = y * w; val y2 = min(y + 1, h - 1) * w
        return (l[y0 + x0] + 2 * l[y0 + x] + l[y0 + x2] +
            2 * l[y1 + x0] + 4 * l[y1 + x] + 2 * l[y1 + x2] +
            l[y2 + x0] + 2 * l[y2 + x] + l[y2 + x2]) / 16f
    }

    private val K5 = floatArrayOf(1f, 4f, 6f, 4f, 1f)

    /** 5-tap binomial blur; [step] > 1 spreads the taps for a wider (dilated) kernel. */
    private fun blur5(l: FloatArray, w: Int, h: Int, x: Int, y: Int, step: Int = 1): Float {
        var sum = 0f
        for (j in -2..2) {
            val yy = (y + j * step).coerceIn(0, h - 1) * w
            val kj = K5[j + 2]
            var rs = 0f
            for (k in -2..2) rs += K5[k + 2] * l[yy + (x + k * step).coerceIn(0, w - 1)]
            sum += rs * kj
        }
        return sum / 256f
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    private fun to8(v: Float): Int = (v * 255f + 0.5f).toInt().coerceIn(0, 255)

    internal suspend fun parallelRows(h: Int, block: (Int, Int) -> Unit) = coroutineScope {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val chunk = max(1, ceil(h / (threads * 4f)).toInt())
        (0 until h step chunk).map { y0 ->
            async(Dispatchers.Default) {
                ensureActive()
                block(y0, min(h, y0 + chunk))
            }
        }.awaitAll()
    }
}

/**
 * Low-resolution, edge-aware (self-guided filter) luminance base used for local tone mapping.
 * Being edge-aware keeps shadow lifting and clarity free of halos around strong edges.
 */
internal class BaseGrid private constructor(
    private val gw: Int,
    private val gh: Int,
    private val data: FloatArray,
    private val factor: Float,
    private val glow: FloatArray,
) {
    fun sample(x: Int, y: Int): Float = bilinear(data, x, y)

    /** Soft, wide blur of the brightest highlights (for halation). */
    fun sampleGlow(x: Int, y: Int): Float = bilinear(glow, x, y)

    private fun bilinear(data: FloatArray, x: Int, y: Int): Float {
        val fx = ((x + 0.5f) / factor - 0.5f).coerceIn(0f, (gw - 1).toFloat())
        val fy = ((y + 0.5f) / factor - 0.5f).coerceIn(0f, (gh - 1).toFloat())
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, gw - 1); val y1 = min(y0 + 1, gh - 1)
        val tx = fx - x0; val ty = fy - y0
        val a = data[y0 * gw + x0] + (data[y0 * gw + x1] - data[y0 * gw + x0]) * tx
        val b = data[y1 * gw + x0] + (data[y1 * gw + x1] - data[y1 * gw + x0]) * tx
        return a + (b - a) * ty
    }

    companion object {
        fun build(px: IntArray, w: Int, h: Int): BaseGrid {
            val factor = max(1f, max(w, h) / 256f)
            val gw = max(1, ceil(w / factor).toInt())
            val gh = max(1, ceil(h / factor).toInt())
            val sum = FloatArray(gw * gh)
            val cnt = IntArray(gw * gh)
            for (y in 0 until h) {
                val gy = min((y / factor).toInt(), gh - 1) * gw
                val row = y * w
                for (x in 0 until w) {
                    val c = px[row + x]
                    val l = (0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)) / 255f
                    val gi = gy + min((x / factor).toInt(), gw - 1)
                    sum[gi] += l
                    cnt[gi]++
                }
            }
            val img = FloatArray(gw * gh) { if (cnt[it] > 0) sum[it] / cnt[it] else 0f }
            val r = max(2, max(gw, gh) / 40)
            val hot = FloatArray(img.size) { val v = ((img[it] - 0.70f) / 0.30f).coerceIn(0f, 1f); v * v }
            val gr = max(2, max(gw, gh) / 60)
            val glow = box(box(hot, gw, gh, gr), gw, gh, gr * 2)
            return BaseGrid(gw, gh, guided(img, gw, gh, r, 0.010f), factor, glow)
        }

        private fun guided(i: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
            val ii = FloatArray(i.size) { i[it] * i[it] }
            val meanI = box(i, w, h, r)
            val meanII = box(ii, w, h, r)
            val a = FloatArray(i.size)
            val b = FloatArray(i.size)
            for (k in i.indices) {
                val v = meanII[k] - meanI[k] * meanI[k]
                a[k] = v / (v + eps)
                b[k] = meanI[k] - a[k] * meanI[k]
            }
            val ma = box(a, w, h, r)
            val mb = box(b, w, h, r)
            return FloatArray(i.size) { ma[it] * i[it] + mb[it] }
        }

        private fun box(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
            val sat = DoubleArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var rowSum = 0.0
                for (x in 0 until w) {
                    rowSum += src[y * w + x]
                    sat[(y + 1) * (w + 1) + x + 1] = sat[y * (w + 1) + x + 1] + rowSum
                }
            }
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val y0 = max(0, y - r); val y1 = min(h, y + r + 1)
                for (x in 0 until w) {
                    val x0 = max(0, x - r); val x1 = min(w, x + r + 1)
                    val s = sat[y1 * (w + 1) + x1] - sat[y0 * (w + 1) + x1] - sat[y1 * (w + 1) + x0] + sat[y0 * (w + 1) + x0]
                    out[y * w + x] = (s / ((y1 - y0) * (x1 - x0))).toFloat()
                }
            }
            return out
        }
    }
}

/**
 * Low-resolution, luma-guided colour for chroma noise reduction.
 *
 * Colour (r−y, b−y) is averaged into cells of a few pixels, then smoothed by a guided filter that
 * uses luma as its guide: where luma is flat the colour is averaged out (that is where blotches show),
 * where luma has an edge the colour may change with it, so it doesn't bleed across objects. Only the
 * filter's per-cell linear model (colour = a·luma + b) is kept, and at sampling time it is applied to
 * the full-resolution luma ("fast guided filter"), which puts colour edges back on the pixel grid.
 *
 * Memory: seven grid-sized arrays at peak, four kept; the grid is capped near 0.4 M cells.
 */
internal class ChromaGrid private constructor(
    private val gw: Int,
    private val gh: Int,
    private val factor: Int,
    private val aR: FloatArray,
    private val bR: FloatArray,
    private val aB: FloatArray,
    private val bB: FloatArray,
) {
    /** Typical colour-noise size (σ of r−y, b−y) per brightness band; see [measureNoise]. */
    private val noise = FloatArray(NOISE_BANDS)

    /** Colour-noise σ at luma [y], interpolated between bands. */
    fun noiseAt(y: Float): Float {
        val f = (y.coerceIn(0f, 1f) * NOISE_BANDS - 0.5f).coerceIn(0f, NOISE_BANDS - 1f)
        val i = min(f.toInt(), NOISE_BANDS - 2)
        return noise[i] + (noise[i + 1] - noise[i]) * (f - i)
    }

    /**
     * Measures how far pixel colour strays from the smoothed colour, per brightness band, on a sparse sample.
     * Most of a photo is smooth surfaces, so the lower part of that distribution is noise; edges and colour
     * texture sit in the upper tail and are left out by taking the 35th percentile. For 2-D Gaussian noise
     * that percentile is 0.93σ. This makes the gate follow the photo: a clean daylight shot is barely
     * touched, a noisy night shot gets a wide gate, without anyone retuning the slider values.
     */
    private fun measureNoise(px: IntArray, luma: FloatArray, w: Int, h: Int) {
        val bins = 256
        val maxD = 0.25f
        val hist = IntArray(NOISE_BANDS * bins)
        val stride = max(1, sqrt(w.toDouble() * h / 250_000.0).toInt())
        val cs = FloatArray(2)
        var y = stride / 2
        while (y < h) {
            var x = (y / stride and 1) * (stride / 2)
            while (x < w) {
                val i = y * w + x
                val c = px[i]
                val r = ((c shr 16) and 0xFF) / 255f
                val b = (c and 0xFF) / 255f
                val l = luma[i]
                sample(x, y, l, cs)
                val er = cs[0] - (r - l)
                val eb = cs[1] - (b - l)
                val d = sqrt(er * er + eb * eb)
                val band = min((l * NOISE_BANDS).toInt(), NOISE_BANDS - 1).coerceAtLeast(0)
                hist[band * bins + min(bins - 1, (d / maxD * bins).toInt())]++
                x += stride
            }
            y += stride
        }
        val total = IntArray(NOISE_BANDS) { band -> (0 until bins).sumOf { hist[band * bins + it] } }
        val valid = BooleanArray(NOISE_BANDS)
        for (band in 0 until NOISE_BANDS) {
            if (total[band] < 64) continue
            val target = total[band] * 0.35f
            var acc = 0
            var k = 0
            while (k < bins - 1 && acc + hist[band * bins + k] < target) { acc += hist[band * bins + k]; k++ }
            // Interpolate inside the bin so the estimate isn't quantised to the bin width.
            val inBin = (target - acc) / max(1, hist[band * bins + k])
            noise[band] = (k + inBin) / bins * maxD / 0.93f
            valid[band] = true
        }
        // Bands with too few pixels borrow from the nearest measured one (none measured: the floor below).
        for (band in 0 until NOISE_BANDS) {
            if (valid[band]) continue
            var best = -1
            for (o in 1 until NOISE_BANDS) {
                if (band - o >= 0 && valid[band - o]) { best = band - o; break }
                if (band + o < NOISE_BANDS && valid[band + o]) { best = band + o; break }
            }
            noise[band] = if (best >= 0) noise[best] else 0f
        }
        // A floor keeps the gate from closing completely on very clean (or synthetic) images. The ceiling is
        // above the colour noise of even a dim phone JPEG; a photo filled edge to edge with fine colour
        // texture would otherwise read as one big noise sample and lose that texture.
        for (band in 0 until NOISE_BANDS) noise[band] = noise[band].coerceIn(0.002f, 0.035f)
    }
    /** Smoothed (r−y, b−y) at pixel ([x], [y]) for local luma [guide], written to [out]. */
    fun sample(x: Int, y: Int, guide: Float, out: FloatArray) {
        val fx = ((x + 0.5f) / factor - 0.5f).coerceIn(0f, (gw - 1).toFloat())
        val fy = ((y + 0.5f) / factor - 0.5f).coerceIn(0f, (gh - 1).toFloat())
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(x0 + 1, gw - 1); val y1 = min(y0 + 1, gh - 1)
        val tx = fx - x0; val ty = fy - y0
        val i00 = y0 * gw + x0; val i10 = y0 * gw + x1
        val i01 = y1 * gw + x0; val i11 = y1 * gw + x1
        val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty; val w11 = tx * ty
        out[0] = (aR[i00] * w00 + aR[i10] * w10 + aR[i01] * w01 + aR[i11] * w11) * guide +
            bR[i00] * w00 + bR[i10] * w10 + bR[i01] * w01 + bR[i11] * w11
        out[1] = (aB[i00] * w00 + aB[i10] * w10 + aB[i01] * w01 + aB[i11] * w11) * guide +
            bB[i00] * w00 + bB[i10] * w10 + bB[i01] * w01 + bB[i11] * w11
    }

    companion object {
        private const val NOISE_BANDS = 8

        /** Cell size: 1/4 scale, coarser on big photos so the grid stays near 0.4 M cells (~11 MB at peak). */
        fun cellSize(w: Int, h: Int): Int = max(4, ceil(sqrt(w.toDouble() * h / 400_000.0)).toInt())

        /**
         * [luma] is the full-resolution luma of [px], 0..1 (the same values the guide is sampled with).
         * [eps] is the luma variance below which a window counts as flat: well above the noise left in a
         * cell average, well below any real edge, so colour that changes with an edge keeps ~95% of its step.
         */
        suspend fun build(px: IntArray, luma: FloatArray, w: Int, h: Int, radius: Int, eps: Float = 0.0005f): ChromaGrid {
            val f = cellSize(w, h)
            val gw = (w + f - 1) / f
            val gh = (h + f - 1) / f
            val n = gw * gh
            val lum = FloatArray(n)
            val cR = FloatArray(n)
            val cB = FloatArray(n)
            // Each task owns whole grid rows, so no two tasks write the same cell.
            ImageEngine.parallelRows(gh) { gy0, gy1 ->
                for (gy in gy0 until gy1) {
                    val o = gy * gw
                    val ya = gy * f
                    val yb = min(h, ya + f)
                    for (y in ya until yb) {
                        val row = y * w
                        for (x in 0 until w) {
                            val c = px[row + x]
                            val r = ((c shr 16) and 0xFF).toFloat()
                            val g = ((c shr 8) and 0xFF).toFloat()
                            val b = (c and 0xFF).toFloat()
                            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                            val k = o + x / f
                            lum[k] += l; cR[k] += r - l; cB[k] += b - l
                        }
                    }
                    for (gx in 0 until gw) {
                        val cw = min(w, (gx + 1) * f) - gx * f
                        val inv = 1f / (255f * cw * (yb - ya))
                        lum[o + gx] *= inv; cR[o + gx] *= inv; cB[o + gx] *= inv
                    }
                }
            }

            val line = FloatArray(max(gw, gh))
            val meanI = lum.copyOf().also { box(it, gw, gh, radius, line) }
            val varI = FloatArray(n) { lum[it] * lum[it] }.also { box(it, gw, gh, radius, line) }
            for (k in 0 until n) varI[k] = max(0f, varI[k] - meanI[k] * meanI[k])

            // Guided filter, per channel: p becomes a, the returned array is b.
            fun solve(p: FloatArray): FloatArray {
                val meanP = p.copyOf().also { box(it, gw, gh, radius, line) }
                for (k in 0 until n) p[k] *= lum[k]
                box(p, gw, gh, radius, line)
                for (k in 0 until n) {
                    val a = (p[k] - meanI[k] * meanP[k]) / (varI[k] + eps)
                    p[k] = a
                    meanP[k] -= a * meanI[k]
                }
                box(p, gw, gh, radius, line)
                box(meanP, gw, gh, radius, line)
                return meanP
            }
            val bR = solve(cR)
            val bB = solve(cB)
            return ChromaGrid(gw, gh, f, cR, bR, cB, bB).also { it.measureNoise(px, luma, w, h) }
        }

        /** In-place box mean of radius [r] (clipped at the borders), separable with running sums. */
        private fun box(a: FloatArray, w: Int, h: Int, r: Int, line: FloatArray) {
            runningMean(a, 0, 1, w, h, w, r, line)
            runningMean(a, 0, w, 1, w, h, r, line)
        }

        /** Box-means [lines] lines of [len] samples each, the k-th line starting at k*[lineStride], samples [step] apart. */
        private fun runningMean(a: FloatArray, start: Int, step: Int, lineStride: Int, lines: Int, len: Int, r: Int, line: FloatArray) {
            for (k in 0 until lines) {
                val o = start + k * lineStride
                for (t in 0 until len) line[t] = a[o + t * step]
                var s = 0.0
                var lo = 0
                var hi = -1
                for (t in 0 until len) {
                    val nh = min(len - 1, t + r)
                    while (hi < nh) { hi++; s += line[hi] }
                    val nl = max(0, t - r)
                    while (lo < nl) { s -= line[lo]; lo++ }
                    a[o + t * step] = (s / (hi - lo + 1)).toFloat()
                }
            }
        }
    }
}
