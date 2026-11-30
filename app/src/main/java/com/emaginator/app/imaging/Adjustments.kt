package com.emaginator.app.imaging

import androidx.compose.runtime.Immutable

/**
 * Every tonal / colour / detail control the engine understands.
 * All values are 0 at neutral. Bipolar controls run -1..1, unipolar ones 0..1.
 */
@Immutable
data class Adjustments(
    val exposure: Float = 0f,     // -1..1  (±2 EV)
    val contrast: Float = 0f,     // -1..1
    val highlights: Float = 0f,   // -1..1  (negative recovers)
    val shadows: Float = 0f,      // -1..1  (positive lifts)
    val whites: Float = 0f,       // -1..1
    val blacks: Float = 0f,       // -1..1
    val saturation: Float = 0f,   // -1..1
    val vibrance: Float = 0f,     // -1..1
    val warmth: Float = 0f,       // -1..1
    val tint: Float = 0f,         // -1..1  (positive = magenta)
    val clarity: Float = 0f,      // -1..1
    val sharpness: Float = 0f,    //  0..1
    val denoise: Float = 0f,      //  0..1
    val vignette: Float = 0f,     //  0..1
    val grain: Float = 0f,        //  0..1
    val fade: Float = 0f,         //  0..1
    val natural: Float = 0f,      //  0..1  natural colour rendering strength
    val mono: Float = 0f,         //  0..1
    val monoFilter: Float = 0f,   //  0..1  (0 neutral, 1 red filter)
    val halation: Float = 0f,     //  0..1  film highlight glow
    val xray: Float = 0f,         //  0..1  radiograph effect (inverted, cyan, structural)
    val soften: Float = 0f,       //  0..1  scales fine detail down (calibrates over-sharpened ISP output)
    val zoomSharpen: Float = 0f,  //  0..1  wide-radius sharpening for enlarged digital-zoom crops
) {
    operator fun plus(o: Adjustments) = Adjustments(
        exposure + o.exposure, contrast + o.contrast, highlights + o.highlights, shadows + o.shadows,
        whites + o.whites, blacks + o.blacks, saturation + o.saturation, vibrance + o.vibrance,
        warmth + o.warmth, tint + o.tint, clarity + o.clarity, sharpness + o.sharpness,
        denoise + o.denoise, vignette + o.vignette, grain + o.grain, fade + o.fade,
        natural + o.natural, mono + o.mono, monoFilter + o.monoFilter, halation + o.halation, xray + o.xray,
        soften + o.soften, zoomSharpen + o.zoomSharpen,
    )

    operator fun times(k: Float) = Adjustments(
        exposure * k, contrast * k, highlights * k, shadows * k, whites * k, blacks * k,
        saturation * k, vibrance * k, warmth * k, tint * k, clarity * k, sharpness * k,
        denoise * k, vignette * k, grain * k, fade * k, natural * k, mono * k, monoFilter, halation * k, xray * k,
        soften * k, zoomSharpen * k,
    )

    /** Clamp everything into the range the engine expects. */
    fun clamped() = Adjustments(
        exposure.c(), contrast.c(), highlights.c(), shadows.c(), whites.c(), blacks.c(),
        saturation.c(), vibrance.c(), warmth.c(), tint.c(), clarity.c(), sharpness.u(),
        denoise.u(), vignette.u(), grain.u(), fade.u(), natural.u(), mono.u(), monoFilter.u(), halation.u(), xray.u(),
        soften.u(), zoomSharpen.u(),
    )

    val needsDetail get() = sharpness > 0.001f || denoise > 0.001f || soften > 0.001f || zoomSharpen > 0.001f
    val needsLocal get() = clarity != 0f || shadows != 0f || highlights != 0f || natural > 0.001f || halation > 0.001f

    private fun Float.c() = coerceIn(-1f, 1f)
    private fun Float.u() = coerceIn(0f, 1f)

    companion object {
        val None = Adjustments()
    }
}

/** A single user-facing slider in the editor. */
enum class AdjustKey(val label: String, val bipolar: Boolean) {
    Exposure("Exposure", true),
    Contrast("Contrast", true),
    Highlights("Highlights", true),
    Shadows("Shadows", true),
    Whites("Whites", true),
    Blacks("Blacks", true),
    Saturation("Saturation", true),
    Vibrance("Vibrance", true),
    Warmth("Warmth", true),
    Tint("Tint", true),
    Clarity("Clarity", true),
    Sharpness("Sharpness", false),
    Denoise("Noise reduction", false),
    Vignette("Vignette", false),
    Grain("Grain", false),
    Fade("Fade", false);

    fun get(a: Adjustments): Float = when (this) {
        Exposure -> a.exposure; Contrast -> a.contrast; Highlights -> a.highlights
        Shadows -> a.shadows; Whites -> a.whites; Blacks -> a.blacks
        Saturation -> a.saturation; Vibrance -> a.vibrance; Warmth -> a.warmth
        Tint -> a.tint; Clarity -> a.clarity; Sharpness -> a.sharpness
        Denoise -> a.denoise; Vignette -> a.vignette; Grain -> a.grain; Fade -> a.fade
    }

    fun set(a: Adjustments, v: Float): Adjustments = when (this) {
        Exposure -> a.copy(exposure = v); Contrast -> a.copy(contrast = v)
        Highlights -> a.copy(highlights = v); Shadows -> a.copy(shadows = v)
        Whites -> a.copy(whites = v); Blacks -> a.copy(blacks = v)
        Saturation -> a.copy(saturation = v); Vibrance -> a.copy(vibrance = v)
        Warmth -> a.copy(warmth = v); Tint -> a.copy(tint = v)
        Clarity -> a.copy(clarity = v); Sharpness -> a.copy(sharpness = v)
        Denoise -> a.copy(denoise = v); Vignette -> a.copy(vignette = v)
        Grain -> a.copy(grain = v); Fade -> a.copy(fade = v)
    }
}
