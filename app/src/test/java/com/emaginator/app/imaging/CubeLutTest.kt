package com.emaginator.app.imaging

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class CubeLutTest {

    private fun randomCube(size: Int, seed: Int = 1): CubeLut {
        val rnd = Random(seed)
        return CubeLut("Rnd \"q\"", size, FloatArray(size * size * size * 3) { rnd.nextFloat() * 1.2f - 0.1f }, floatArrayOf(-0.1f, 0f, 0f), floatArrayOf(1f, 1.5f, 1f))
    }

    private fun parseError(text: String): String {
        try { CubeLut.parse(text); fail("expected an error for: ${text.take(60)}") } catch (e: IllegalArgumentException) { return e.message ?: "" }
        error("unreachable")
    }

    @Test fun serializeParseRoundTrip() {
        for (size in listOf(2, 5, 17)) {
            val a = randomCube(size, size)
            val b = CubeLut.parse(a.toCubeText())
            assertEquals("Rnd 'q'", b.title)
            assertEquals(size, b.size)
            assertArrayEquals(a.domainMin, b.domainMin, 0f)
            assertArrayEquals(a.domainMax, b.domainMax, 0f)
            assertArrayEquals(a.data, b.data, 1e-6f)
        }
    }

    @Test fun parsesCommentsCrlfDomainAndOddFormatting() {
        val text = "﻿# a comment\r\nTITLE \"My Look\"\r\n\r\nLUT_3D_SIZE 2\r\nDOMAIN_MIN 0 0 0\r\nDOMAIN_MAX 1.0 1.0 1.0\r\n" +
            "LUT_IN_VIDEO_RANGE\r\n" +
            "0 0 0\r\n1.0 0 0   # red\r\n0 1E0 0\r\n\t1 1 0\r\n0 0 +1\r\n1 0 1\r\n0 1 1\r\n1.000000e+00 1 1"
        val c = CubeLut.parse(text, "fallback")
        assertEquals("My Look", c.title)
        assertEquals(2, c.size)
        val out = FloatArray(3)
        c.sample(0.25f, 0.5f, 0.75f, out)
        assertArrayEquals(floatArrayOf(0.25f, 0.5f, 0.75f), out, 1e-6f)
        // LUT_3D_INPUT_RANGE and missing TITLE
        val r = CubeLut.parse("LUT_3D_SIZE 2\nLUT_3D_INPUT_RANGE 0 2\n" + "0 0 0\n".repeat(8), "File")
        assertEquals("File", r.title)
        assertEquals(2f, r.domainMax[1], 0f)
    }

    @Test fun parseErrorsAreReadable() {
        assertEquals("This is a 1D LUT; only 3D LUTs are supported", parseError("TITLE \"x\"\nLUT_1D_SIZE 4\n0 0 0\n0.3 0.3 0.3\n0.6 0.6 0.6\n1 1 1\n"))
        assertEquals("Expected 8 values, found 7", parseError("LUT_3D_SIZE 2\n" + "0 0 0\n".repeat(7)))
        assertEquals("Expected 8 values, found 9", parseError("LUT_3D_SIZE 2\n" + "0 0 0\n".repeat(9)))
        assertTrue(parseError("LUT_3D_SIZE 33\n" + "0 0 0\n".repeat(10)).startsWith("Expected 35937 values, found 10"))
        assertTrue(parseError("hello world, this is not a lut").contains(".cube"))
        assertTrue(parseError("").contains(".cube"))
        assertTrue(parseError("\u0089PNG\r\n\u001a\n...").contains(".cube"))
        assertTrue(parseError("LUT_3D_SIZE 2\n0 0\n").contains("expected 3 numbers"))
        assertTrue(parseError("LUT_3D_SIZE 2\n0 0 abc\n").contains("expected 3 numbers"))
        assertTrue(parseError("LUT_3D_SIZE 200\n").contains("isn't supported"))
        assertTrue(parseError("LUT_3D_SIZE 2\nDOMAIN_MIN 1 1 1\nDOMAIN_MAX 0 0 0\n" + "0 0 0\n".repeat(8)).contains("DOMAIN"))
    }

    @Test fun tetrahedralIsExactForAffineMapsAndHitsNodes() {
        // An affine map is reproduced exactly at any point; nodes are reproduced exactly.
        val n = 9
        val d = FloatArray(n * n * n * 3)
        var i = 0
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            val x = r / 8f; val y = g / 8f; val z = b / 8f
            d[i++] = 0.2f * x + 0.5f * y + 0.1f; d[i++] = x - z; d[i++] = 0.3f * z + 0.7f * y
        }
        val c = CubeLut("aff", n, d)
        val out = FloatArray(3)
        val rnd = Random(3)
        repeat(2000) {
            val x = rnd.nextFloat(); val y = rnd.nextFloat(); val z = rnd.nextFloat()
            c.sample(x, y, z, out)
            assertEquals(0.2f * x + 0.5f * y + 0.1f, out[0], 1e-5f)
            assertEquals(x - z, out[1], 1e-5f)
            assertEquals(0.3f * z + 0.7f * y, out[2], 1e-5f)
        }
        // Clamped outside the domain, NaN treated as 0.
        c.sample(-1f, 2f, Float.NaN, out)
        assertEquals(0.5f + 0.1f, out[0], 1e-5f)
    }

    @Test fun identityCubeIsNoOpThroughColorLut() {
        for (size in listOf(33, 17, 2)) {
            val id = AppliedLut("t", "Identity", LutInput.Rec709, 1f, CubeLut.identity(size))
            for (adj in listOf(Adjustments.None, Looks.Natural.adjustments, Adjustments(contrast = 0.3f, warmth = 0.2f))) {
                val ref = ColorLut.build(adj).data
                val got = ColorLut.build(adj, Grade(lut = id)).data
                assertArrayEquals("size $size $adj", ref, got, 2e-6f)
            }
        }
        assertTrue(Grade(lut = AppliedLut("t", "x", LutInput.Rec709, 0f, CubeLut.identity(2))).isIdentity)
        assertTrue(!Grade(lut = AppliedLut("t", "x", LutInput.Rec709, 1f, CubeLut.identity(2))).isIdentity)
    }

    @Test fun amountMixesLinearly() {
        val invert = CubeLut.identity(17).let { c -> CubeLut("inv", 17, FloatArray(c.data.size) { 1f - c.data[it] }) }
        val half = ColorLut.build(Adjustments.None, Grade(lut = AppliedLut("i", "inv", LutInput.Rec709, 0.5f, invert)))
        val out = FloatArray(3)
        half.apply(0.9f, 0.2f, 0.6f, out)
        out.forEach { assertEquals(0.5f, it, 0.01f) }
    }

    @Test fun fromColorLutExportsTheAppTable() {
        val lut = ColorLut.build(Looks.Natural.adjustments)
        val cube = CubeLut.fromColorLut(lut, "Natural")
        val back = CubeLut.parse(cube.toCubeText())
        val a = FloatArray(3); val b = FloatArray(3)
        for (r in 0..32 step 4) for (g in 0..32 step 4) for (bl in 0..32 step 4) {   // nodes: identical
            lut.apply(r / 32f, g / 32f, bl / 32f, a); back.sample(r / 32f, g / 32f, bl / 32f, b)
            for (k in 0..2) assertEquals(a[k], b[k], 2e-6f)
        }
        val rnd = Random(5)
        repeat(500) {
            val r = rnd.nextFloat(); val g = rnd.nextFloat(); val bl = rnd.nextFloat()
            lut.apply(r, g, bl, a); back.sample(r, g, bl, b)
            for (k in 0..2) assertEquals(a[k], b[k], 0.01f)   // tetrahedral vs trilinear between nodes
        }
    }

    @Test fun parses65CubeQuickly() {
        val text = CubeLut.identity(65).toCubeText()
        repeat(3) { CubeLut.parse(text) }
        val t0 = System.nanoTime()
        val c = CubeLut.parse(text)
        val ms = (System.nanoTime() - t0) / 1e6
        println("Parse 65³ cube (${text.length / 1024} KB): %.1f ms".format(ms))
        val t1 = System.nanoTime(); c.toCubeText(); println("Serialize 65³: %.1f ms".format((System.nanoTime() - t1) / 1e6))
        assertEquals(65, c.size)
        assertTrue("parse took $ms ms", ms < 1000.0)
        assertTrue(abs(c.data[c.data.size - 1] - 1f) < 1e-6f)
    }
}
