package com.emaginator.app.imaging

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Grade and masked local edits through [ImageEngine.render]. */
class LocalEditTest {

    private fun ch(c: Int, shift: Int) = ((c shr shift) and 0xFF) / 255f
    private fun luma(c: Int) = 0.2126f * ch(c, 16) + 0.7152f * ch(c, 8) + 0.0722f * ch(c, 0)

    private fun render(
        px: IntArray, w: Int, h: Int, adj: Adjustments = Adjustments.None, grade: Grade = Grade.None,
        locals: List<LocalEdit> = emptyList(), subject: Bokeh.Mask? = null,
    ): IntArray {
        val out = px.copyOf()
        runBlocking { ImageEngine.render(out, w, h, adj, grade, locals, subject) }
        return out
    }

    private fun random(w: Int, h: Int, seed: Int = 7): IntArray {
        val rnd = Random(seed)
        return IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0x1000000) }
    }

    private fun flat(w: Int, h: Int, v: Int = 100) = IntArray(w * h) { (0xFF shl 24) or (v shl 16) or (v shl 8) or v }

    private val brighten = Adjustments(exposure = 0.5f)

    @Test fun identityGradeAndLocalsAreExactNoOp() {
        val w = 97; val h = 61
        val px = random(w, h)
        val idCurve = ToneCurve(listOf(CurvePoint(0f, 0f), CurvePoint(0.4f, 0.4f), CurvePoint(1f, 1f)))
        val idGrade = Grade(Curves(idCurve, idCurve, idCurve, idCurve), Hsl())
        val idLocals = listOf(
            LocalEdit(1, MaskShape.Radial(), Adjustments.None),
            LocalEdit(2, MaskShape.Linear(), brighten, amount = 0f),
            LocalEdit(3, MaskShape.Subject(), brighten), // no subject mask: does nothing
            LocalEdit(4, MaskShape.Radial(), Adjustments(sharpness = 1f, vignette = 1f)), // non-local fields ignored
        )
        assertArrayEquals(px, render(px, w, h))
        assertArrayEquals(px, render(px, w, h, Adjustments.None, idGrade, idLocals, null))
        // Also with a look: identity grade and locals change nothing compared with the plain render.
        val look = Looks.Natural.adjustments
        assertArrayEquals(render(px, w, h, look), render(px, w, h, look, idGrade, idLocals))
    }

    @Test fun gradeGoesThroughRender() {
        val w = 16; val h = 16
        val px = flat(w, h, 60)
        val s = ToneCurve(listOf(CurvePoint(0f, 0f), CurvePoint(0.25f, 0.15f), CurvePoint(0.75f, 0.85f), CurvePoint(1f, 1f)))
        val out = render(px, w, h, grade = Grade(Curves(master = s)))
        assertTrue("S-curve darkens a dark grey", luma(out[0]) < luma(px[0]) - 0.02f)
    }

    @Test fun radialBrightensCentreAndLeavesCornersExactlyAlone() {
        val w = 120; val h = 90
        val px = flat(w, h)
        val plain = render(px, w, h)
        val out = render(px, w, h, locals = listOf(LocalEdit(1, MaskShape.Radial(rx = 0.3f, ry = 0.3f, feather = 0.5f), brighten)))
        val c = (h / 2) * w + w / 2
        assertTrue("centre brighter", luma(out[c]) > luma(plain[c]) + 0.1f)
        for (i in listOf(0, w - 1, (h - 1) * w, h * w - 1, 5 * w + 5)) assertEquals("corner $i", plain[i], out[i])
        // Along the horizontal through the centre: full inside, smooth fall-off, untouched outside.
        val row = (w / 2 until w).map { luma(out[(h / 2) * w + it]) }
        for (k in 1 until row.size) assertTrue("non-increasing at $k", row[k] <= row[k - 1] + 1e-6f)
        val ring = row.filter { it > luma(plain[0]) + 0.005f && it < row[0] - 0.005f }
        assertTrue("a feathered ring (${ring.size} px)", ring.size >= 5)
        assertEquals("outside untouched", luma(plain[0]), row.last(), 0f)
    }

    @Test fun invertedRadialDoesTheReverse() {
        val w = 120; val h = 90
        val px = flat(w, h)
        val plain = render(px, w, h)
        val out = render(px, w, h, locals = listOf(LocalEdit(1, MaskShape.Radial(rx = 0.3f, ry = 0.3f, invert = true), brighten)))
        val c = (h / 2) * w + w / 2
        assertEquals("centre untouched", plain[c], out[c])
        assertTrue("corner brighter", luma(out[0]) > luma(plain[0]) + 0.1f)
    }

    @Test fun subjectEditOnlyWhereMaskIsOne() {
        val w = 80; val h = 60
        val px = random(w, h, 3)
        val plain = render(px, w, h)
        // A small mask (different size from the picture): left half subject, right half background.
        val mw = 20; val mh = 10
        val mask = Bokeh.Mask(mw, mh, FloatArray(mw * mh) { if (it % mw < mw / 2) 1f else 0f })
        val out = render(px, w, h, locals = listOf(LocalEdit(1, MaskShape.Subject(), brighten)), subject = mask)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (x < w / 2 - 4) assertTrue("subject brighter at $x,$y", luma(out[i]) >= luma(plain[i]) - 1e-6f)
                if (x >= w / 2 + 4) assertEquals("background untouched at $x,$y", plain[i], out[i])
            }
        }
        val gain = (0 until h).sumOf { y -> (0 until w / 2 - 4).sumOf { x -> (luma(out[y * w + x]) - luma(plain[y * w + x])).toDouble() } }
        assertTrue("subject brightened overall ($gain)", gain > 0.05 * h * (w / 2 - 4))
        // Inverted = background only.
        val inv = render(px, w, h, locals = listOf(LocalEdit(1, MaskShape.Subject(invert = true), brighten)), subject = mask)
        for (y in 0 until h) for (x in 0 until w / 2 - 4) assertEquals(plain[y * w + x], inv[y * w + x])
        assertTrue(luma(inv[h / 2 * w + w - 2]) > luma(plain[h / 2 * w + w - 2]))
    }

    @Test fun linearGradientFadesAlongItsAxis() {
        val w = 60; val h = 100
        val px = flat(w, h)
        val plain = render(px, w, h)
        val shape = MaskShape.Linear(x0 = 0.5f, y0 = 0.2f, x1 = 0.5f, y1 = 0.6f)
        val out = render(px, w, h, locals = listOf(LocalEdit(1, shape, brighten)))
        val col = (0 until h).map { luma(out[it * w + w / 3]) }
        for (y in 1 until h) assertTrue("fades down at $y", col[y] <= col[y - 1] + 1e-6f)
        assertTrue("top full", col[5] > luma(plain[0]) + 0.1f)
        assertEquals("top rows equal", col[0], col[15], 1e-6f)
        for (y in 62 until h) for (x in 0 until w) assertEquals("below the end untouched", plain[y * w + x], out[y * w + x])
        val mid = col[40]
        assertTrue("half way is in between", mid > luma(plain[0]) + 0.02f && mid < col[5] - 0.02f)
        // Every pixel of a row gets the same weight (the gradient runs vertically).
        for (x in 0 until w) assertEquals(out[40 * w], out[40 * w + x])
    }

    @Test fun localShadowsUseTheBaseGrid() {
        val w = 64; val h = 64
        val px = flat(w, h, 40)
        val plain = render(px, w, h)
        val out = render(px, w, h, locals = listOf(LocalEdit(1, MaskShape.Radial(rx = 0.3f, ry = 0.3f), Adjustments(shadows = 1f))))
        val c = (h / 2) * w + w / 2
        assertTrue("shadows lifted in the centre", luma(out[c]) > luma(plain[c]) + 0.03f)
        assertEquals("corner untouched", plain[0], out[0])
    }

    @Test fun amountScalesAndListOrderWins() {
        val w = 40; val h = 40
        val px = flat(w, h)
        val plain = render(px, w, h)
        val all = MaskShape.Radial(rx = 5f, ry = 5f, feather = 0.01f) // covers the whole picture at full strength
        val full = render(px, w, h, locals = listOf(LocalEdit(1, all, brighten)))
        val half = render(px, w, h, locals = listOf(LocalEdit(1, all, brighten, amount = 0.5f)))
        val c = 20 * w + 20
        assertTrue(luma(half[c]) > luma(plain[c]) + 0.03f && luma(half[c]) < luma(full[c]) - 0.03f)
        // Later edits are mixed over earlier ones: a full-strength second edit replaces the first.
        val darken = Adjustments(exposure = -0.5f)
        val onlyDark = render(px, w, h, locals = listOf(LocalEdit(2, all, darken)))
        val both = render(px, w, h, locals = listOf(LocalEdit(1, all, brighten), LocalEdit(2, all, darken)))
        assertArrayEquals(onlyDark, both)
    }
}
