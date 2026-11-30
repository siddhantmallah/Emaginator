package com.emaginator.app.imaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class CinemaLooksTest {
    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    private fun chroma(c: FloatArray) = max(c[0], max(c[1], c[2])) - min(c[0], min(c[1], c[2]))
    private fun hue(c: FloatArray): Float {
        val (r, g, b) = Triple(c[0], c[1], c[2])
        val mx = max(r, max(g, b)); val ch = chroma(c)
        if (ch < 1e-5f) return 0f
        var h = when (mx) { r -> 60f * (((g - b) / ch) % 6f); g -> 60f * ((b - r) / ch + 2f); else -> 60f * ((r - g) / ch + 4f) }
        if (h < 0f) h += 360f
        return h
    }

    private val cubes by lazy { CinemaLooks.all.associate { it.key to CinemaLooks.build(it.key)!! } }

    @Test fun builtInsAreListedWithStableIds() {
        val entries = LutLibrary.builtIns()
        assertTrue(entries.size in 5..6)
        for (e in entries) {
            assertTrue(e.id.startsWith("builtin:")); assertTrue(e.builtIn); assertEquals(LutInput.Rec709, e.input)
            assertNotNull(CinemaLooks.build(e.id.removePrefix("builtin:")))
        }
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
    }

    @Test fun builtInsAreFiniteAndInRange() {
        for ((key, cube) in cubes) {
            assertEquals(ColorLut.N, cube.size)
            cube.data.forEach { assertTrue("$key: $it", it.isFinite() && it in 0f..1f) }
        }
    }

    @Test fun builtInsAreMonotoneOnTheGreyRampAndKeepMidGreyNeutral() {
        val out = FloatArray(3)
        for ((key, cube) in cubes) {
            val prev = FloatArray(3) { -1f }
            var prevY = -1f
            for (i in 0..255) {
                val v = i / 255f
                cube.sample(v, v, v, out)
                val y = luma(out)
                assertTrue("$key luma monotone at $i ($prevY -> $y)", y >= prevY - 1e-4f)
                for (k in 0..2) assertTrue("$key ch$k monotone at $i (${prev[k]} -> ${out[k]})", out[k] >= prev[k] - 1.5e-3f)
                prevY = y; out.copyInto(prev)
            }
            cube.sample(0.4614f, 0.4614f, 0.4614f, out)
            println("$key mid grey -> ${out.toList()}  chroma %.4f".format(chroma(out)))
            assertTrue("$key mid grey near neutral: ${out.toList()}", chroma(out) < 0.04f)
            assertTrue("$key mid grey brightness: ${luma(out)}", luma(out) in 0.3f..0.6f)
            cube.sample(0f, 0f, 0f, out); assertTrue("$key black near neutral: ${out.toList()}", chroma(out) < 0.015f)   // lifted blacks may carry a faint tint
            cube.sample(1f, 1f, 1f, out); assertTrue("$key white neutral & bright", chroma(out) < 0.01f && luma(out) > 0.9f)
        }
    }

    @Test fun skinTonesStayBelievable() {
        val out = FloatArray(3)
        // Light, medium and deep skin tones (display sRGB).
        val skins = listOf(floatArrayOf(0.92f, 0.76f, 0.66f), floatArrayOf(0.78f, 0.57f, 0.44f), floatArrayOf(0.45f, 0.30f, 0.22f))
        for ((key, cube) in cubes) for (s in skins) {
            cube.sample(s[0], s[1], s[2], out)
            val h = hue(out)
            val relIn = chroma(s) / max(s[0], max(s[1], s[2])); val relOut = chroma(out) / max(out[0], max(out[1], out[2]))
            println("$key skin ${s.toList()} -> hue %.1f sat %.2f (was %.1f / %.2f)".format(h, relOut, hue(s), relIn))
            assertTrue("$key skin hue stays orange-ish: $h", h in 12f..45f)
            assertTrue("$key skin keeps some colour and isn't overcooked: $relOut", relOut > 0.4f * relIn && relOut < 1.35f * relIn)
        }
    }

    @Test fun builtInsActuallyLookDifferent() {
        val out = FloatArray(3)
        val keys = cubes.keys.toList()
        val probes = listOf(floatArrayOf(0.2f, 0.5f, 0.7f), floatArrayOf(0.8f, 0.6f, 0.3f), floatArrayOf(0.15f, 0.15f, 0.15f), floatArrayOf(0.3f, 0.6f, 0.3f))
        for ((key, cube) in cubes) {
            var diff = 0f
            for (p in probes) { cube.sample(p[0], p[1], p[2], out); for (k in 0..2) diff += abs(out[k] - p[k]) }
            assertTrue("$key does something ($diff)", diff > 0.1f)
        }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test fun guessInputFromNamesAndTitles() {
        val g = LutLibrary::guessInput
        assertEquals(LutInput.LogC4, g("ARRI_LogC4-to-Rec709_33.cube", null))
        assertEquals(LutInput.LogC4, g("look.cube", "AWG4 D65 Rec709"))
        assertEquals(LutInput.LogC3, g("AlexaV3_K1S1_LogC2Video_Rec709_EE_davinci3d.cube", null))
        assertEquals(LutInput.LogC3, g("LogC3_AWG_Rec709.cube", null))
        assertEquals(LutInput.LogC3, g("mylut.cube", "ALEXA Wide Gamut LogC EI800"))
        assertEquals(LutInput.Log3G10, g("RWG_Log3G10 to REC709_BT1886 with LOW_CONTRAST and R_3_Soft size_33 v1.13.cube", null))
        assertEquals(LutInput.Log3G10, g("IPP2_Medium_Soft.cube", null))
        assertEquals(LutInput.Log3G10, g("RED_FilmBias.cube", null))
        // A colour word, not the camera brand.
        assertEquals(LutInput.Rec709, g("Red Sunset.cube", null))
        assertEquals(LutInput.Rec709, g("warm red tones.cube", "Red Velvet"))
        assertEquals(LutInput.SLog3, g("SLog3SGamut3.CineToLC-709.cube", null))
        assertEquals(LutInput.SLog3, g("s-log3 look.cube", "S-Gamut3.Cine"))
        assertEquals(LutInput.Rec709, g("Teal Orange Rec709.cube", "My Look"))
        assertEquals(LutInput.Rec709, g("colored_shadows.cube", "Reduced warmth"))
        assertEquals(LutInput.Rec709, g("film.cube", null))
    }
}
