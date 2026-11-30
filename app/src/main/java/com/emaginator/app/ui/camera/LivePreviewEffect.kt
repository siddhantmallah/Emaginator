package com.emaginator.app.ui.camera

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import com.emaginator.app.R
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.ColorLut
import com.emaginator.app.imaging.Grade

/**
 * Live viewfinder effects.
 *  - Android 13+: the exact capture colour LUT on the GPU (AGSL), focus peaking for macro,
 *    and a live depth-of-field preview for portraits (person mask + disc blur).
 *  - Android 12: a colour-matrix approximation of the look.
 *  - Older: the raw feed (captures still get everything).
 */
object LivePreviewEffect {

    private const val AGSL = """
        uniform shader content;
        uniform shader lut;
        uniform shader mask;
        uniform float2 size;
        uniform float2 maskSize;
        uniform float vignette;
        uniform float peaking;
        uniform float blurRadius;
        const float N = 33.0;

        float lum(float2 q) {
            half4 s = content.eval(q);
            return dot(float3(s.rgb), float3(0.2126, 0.7152, 0.0722));
        }

        half4 main(float2 p) {
            half4 src = content.eval(p);
            float a = max(float(src.a), 0.0001);
            float3 col = clamp(float3(src.rgb) / a, 0.0, 1.0);

            if (blurRadius > 0.5) {
                float m = float(mask.eval(p / size * maskSize).a);
                if (m < 0.98) {
                    float3 acc = float3(0.0);
                    for (int i = 0; i < 24; i++) {
                        float ang = float(i) * 2.39996;
                        float rr = blurRadius * sqrt((float(i) + 0.5) / 24.0);
                        float3 s = float3(content.eval(p + float2(cos(ang), sin(ang)) * rr).rgb);
                        acc += s * s;
                    }
                    acc = sqrt(acc / 24.0);
                    col = mix(acc, col, smoothstep(0.25, 0.75, m));
                }
            }

            float3 c = col * (N - 1.0);
            float b0 = floor(c.b);
            float b1 = min(b0 + 1.0, N - 1.0);
            float fb = c.b - b0;
            float3 s0 = float3(lut.eval(float2(b0 * N + c.r + 0.5, c.g + 0.5)).rgb);
            float3 s1 = float3(lut.eval(float2(b1 * N + c.r + 0.5, c.g + 0.5)).rgb);
            float3 o = mix(s0, s1, fb);
            if (vignette > 0.0) {
                float2 d = (p / size - 0.5) * 2.0;
                float rr = dot(d, d) * 0.5;
                o *= 1.0 - vignette * 0.7 * smoothstep(0.18, 1.05, rr);
            }
            if (peaking > 0.5) {
                // Second derivative at 1 px: large only on genuinely sharp detail.
                float c0 = lum(p);
                float lap = 4.0 * c0 - lum(p + float2(1.0, 0.0)) - lum(p - float2(1.0, 0.0))
                                     - lum(p + float2(0.0, 1.0)) - lum(p - float2(0.0, 1.0));
                o = mix(o, float3(1.0, 0.54, 0.24), smoothstep(0.09, 0.22, abs(lap)));
            }
            return half4(half3(o * a), src.a);
        }
    """

    data class Look(val adj: Adjustments, val peaking: Boolean, val mask: Bitmap? = null, val blur: Float = 0f, val grade: Grade = Grade.None)

    val supportsPeaking get() = Build.VERSION.SDK_INT >= 33
    val supportsLiveDepth get() = Build.VERSION.SDK_INT >= 33

    private var cachedAdj: Adjustments? = null
    private var cachedGrade: Grade? = null
    private var cachedLut: Bitmap? = null
    private val blank: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) } }

    /** [blur] is the portrait preview blur radius as a fraction of the view's long edge (0 = off). */
    fun apply(view: View, adj: Adjustments, peaking: Boolean = false, mask: Bitmap? = null, blur: Float = 0f, grade: Grade = Grade.None) {
        view.setTag(R.id.tag_preview_look, Look(adj, peaking, mask, blur, grade))
        when {
            Build.VERSION.SDK_INT >= 33 -> runCatching { applyShader(view, adj, peaking, mask, blur, grade) }
                .onFailure { applyMatrix(view, adj) }
            Build.VERSION.SDK_INT >= 31 -> applyMatrix(view, adj)
            else -> Unit
        }
    }

    fun clear(view: View) {
        if (Build.VERSION.SDK_INT >= 31) view.setRenderEffect(null)
    }

    /** The compiled preview shader (a RuntimeShader on Android 13+), reused across updates. */
    private var cachedShader: Any? = null

    private fun lutFor(adj: Adjustments, grade: Grade = Grade.None): Bitmap {
        if (adj == cachedAdj && grade == cachedGrade) cachedLut?.let { return it }
        return ColorLut.build(adj, grade).toBitmap().also { cachedAdj = adj; cachedGrade = grade; cachedLut = it }
    }

    @RequiresApi(33)
    private fun applyShader(view: View, adj: Adjustments, peaking: Boolean, mask: Bitmap?, blur: Float, grade: Grade) {
        val depth = mask != null && blur > 0f
        if (adj == Adjustments.None && grade.isIdentity && !peaking && !depth) { view.setRenderEffect(null); return }
        val w = view.width.coerceAtLeast(1).toFloat()
        val h = view.height.coerceAtLeast(1).toFloat()
        // Compiling AGSL takes a few ms; compile once and only update inputs and uniforms afterwards.
        val shader = (cachedShader as? RuntimeShader) ?: RuntimeShader(AGSL).also { cachedShader = it }
        shader.setInputShader("lut", BitmapShader(lutFor(adj, grade), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        })
        val m = if (depth) mask!! else blank
        shader.setInputShader("mask", BitmapShader(m, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        })
        shader.setFloatUniform("size", w, h)
        shader.setFloatUniform("maskSize", m.width.toFloat(), m.height.toFloat())
        shader.setFloatUniform("vignette", adj.vignette.coerceIn(0f, 1f))
        shader.setFloatUniform("peaking", if (peaking) 1f else 0f)
        shader.setFloatUniform("blurRadius", if (depth) blur * maxOf(w, h) else 0f)
        view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
    }

    @RequiresApi(31)
    private fun applyMatrix(view: View, adj: Adjustments) {
        val a = adj.clamped()
        val cm = ColorMatrix()
        val sat = if (a.mono > 0.5f) 0f else (1f + a.saturation + a.vibrance * 0.6f).coerceAtLeast(0f)
        cm.setSaturation(sat)
        val warm = a.warmth + 0.035f * a.natural
        cm.postConcat(ColorMatrix(floatArrayOf(
            1f + 0.12f * warm, 0f, 0f, 0f, 0f,
            0f, 1f - 0.05f * a.tint, 0f, 0f, 0f,
            0f, 0f, 1f - 0.12f * warm, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )))
        val c = 1f + (a.contrast + 0.08f * a.natural) * 0.5f
        val off = 128f * (1f - c) + 255f * 0.06f * a.fade
        cm.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, off,
            0f, c, 0f, 0f, off,
            0f, 0f, c, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        )))
        view.setRenderEffect(RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)))
    }
}
