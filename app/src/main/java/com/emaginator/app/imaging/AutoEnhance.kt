package com.emaginator.app.imaging

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Scene analysis → a set of corrective adjustments.
 * Looks at the luminance histogram, colour cast, saturation and sharpness of the image
 * and returns the edits a careful retoucher would make first.
 */
object AutoEnhance {

    data class Analysis(
        val p01: Float, val p50: Float, val p99: Float, val mean: Float, val std: Float,
        val darkFrac: Float, val clipFrac: Float, val meanSat: Float,
        val castWarm: Float, val castTint: Float, val sharpness: Float,
    )

    suspend fun analyze(src: Bitmap): Analysis = withContext(Dispatchers.Default) {
        val small = scaleForAnalysis(src, 512)
        val w = small.width; val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()

        val hist = IntArray(256)
        val luma = FloatArray(px.size)
        var sum = 0.0; var sumSq = 0.0; var satSum = 0.0
        var gr = 0.0; var gg = 0.0; var gb = 0.0; var gn = 0
        for (i in px.indices) {
            val c = px[i]
            val r = ((c shr 16) and 0xFF) / 255f
            val g = ((c shr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
            luma[i] = y
            hist[min(255, (y * 255f).toInt())]++
            sum += y; sumSq += y * y
            val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
            val s = if (mx > 0f) (mx - mn) / mx else 0f
            satSum += s
            // Grey-world on near-neutral midtones estimates the colour cast.
            if (y in 0.18f..0.85f && s < 0.35f) { gr += r; gg += g; gb += b; gn++ }
        }
        val n = px.size.toFloat()
        fun pct(p: Float): Float {
            val target = (n * p).toInt()
            var acc = 0
            for (i in 0 until 256) { acc += hist[i]; if (acc >= target) return i / 255f }
            return 1f
        }
        val mean = (sum / n).toFloat()
        val std = sqrt(max(0.0, sumSq / n - (sum / n) * (sum / n))).toFloat()
        var dark = 0; for (i in 0 until 38) dark += hist[i]
        var clip = 0; for (i in 248 until 256) clip += hist[i]

        var castWarm = 0f; var castTint = 0f
        if (gn > px.size / 50) {
            val ar = (gr / gn).toFloat(); val ag = (gg / gn).toFloat(); val ab = (gb / gn).toFloat()
            castWarm = (ar - ab) / max(0.05f, (ar + ab) / 2f)          // >0 = too warm
            castTint = ((ar + ab) / 2f - ag) / max(0.05f, ag)            // >0 = too magenta
        }

        // Mean absolute Laplacian ≈ how much fine detail/edge energy the image carries.
        var lap = 0.0; var lc = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val v = 4 * luma[i] - luma[i - 1] - luma[i + 1] - luma[i - w] - luma[i + w]
            lap += abs(v); lc++
        }
        Analysis(
            p01 = pct(0.01f), p50 = pct(0.5f), p99 = pct(0.99f), mean = mean, std = std,
            darkFrac = dark / n, clipFrac = clip / n, meanSat = (satSum / n).toFloat(),
            castWarm = castWarm, castTint = castTint,
            sharpness = if (lc > 0) (lap / lc).toFloat() else 0.05f,
        )
    }

    /** Full auto-enhance (exposure, tone, colour, detail). */
    fun enhance(a: Analysis): Adjustments = tone(a) + smartSharpen(a)

    /** Exposure, tone and colour correction only. */
    fun tone(a: Analysis): Adjustments {
        val targetMid = 0.46f
        val ev = (ln(targetMid / max(a.p50, 0.03f)) / ln(2f)).coerceIn(-1.2f, 1.6f)
        val exposure = (ev * 0.5f * 0.55f).coerceIn(-0.45f, 0.6f)
        val shadows = (a.darkFrac * 1.8f + if (a.p50 < 0.3f) 0.15f else 0f).coerceIn(0f, 0.55f)
        val highlights = -(a.clipFrac * 14f + if (a.p99 > 0.97f) 0.15f else 0f).coerceIn(0f, 0.6f)
        val blacks = if (a.p01 > 0.05f) -((a.p01 - 0.05f) * 3.5f).coerceIn(0f, 0.45f) else 0f
        val whites = if (a.p99 < 0.9f) ((0.9f - a.p99) * 2.4f).coerceIn(0f, 0.45f) else 0f
        val contrast = when {
            a.std < 0.16f -> ((0.16f - a.std) * 2.5f).coerceIn(0f, 0.3f)
            a.std > 0.30f -> -((a.std - 0.30f) * 1.5f).coerceIn(0f, 0.2f)
            else -> 0.05f
        }
        val vibrance = when {
            a.meanSat < 0.18f -> 0.32f
            a.meanSat < 0.3f -> 0.18f
            else -> 0.06f
        }
        val warmth = (-a.castWarm * 0.55f).coerceIn(-0.35f, 0.35f)
        val tint = (-a.castTint * 0.7f).coerceIn(-0.3f, 0.3f)
        val clarity = if (a.std < 0.18f) 0.22f else 0.14f
        return Adjustments(
            exposure = exposure, contrast = contrast, highlights = highlights, shadows = shadows,
            whites = whites, blacks = blacks, vibrance = vibrance, warmth = warmth, tint = tint,
            clarity = clarity, natural = 0.6f,
        )
    }

    /** Sharpening + noise reduction tuned to how soft and how dark (noisy) the image is. */
    fun smartSharpen(a: Analysis): Adjustments {
        // Typical crisp phone photo at 512px ≈ 0.06–0.09 Laplacian energy.
        val softness = ((0.075f - a.sharpness) / 0.05f).coerceIn(0f, 1f)
        val sharp = 0.28f + 0.5f * softness
        val denoise = when {
            a.mean < 0.18f -> 0.45f
            a.mean < 0.3f -> 0.25f
            else -> 0.1f
        }
        return Adjustments(sharpness = sharp, denoise = denoise, clarity = 0.04f * softness)
    }

    /** Lighter correction used on every camera capture: fixes the scene, keeps the photographer's intent. */
    fun forCapture(a: Analysis): Adjustments = enhance(a) * 0.55f + Adjustments(sharpness = 0.1f)

    private fun scaleForAnalysis(src: Bitmap, maxEdge: Int): Bitmap {
        val long = max(src.width, src.height)
        if (long <= maxEdge) return src
        val s = maxEdge.toFloat() / long
        return Bitmap.createScaledBitmap(src, max(1, (src.width * s).toInt()), max(1, (src.height * s).toInt()), true)
    }
}
