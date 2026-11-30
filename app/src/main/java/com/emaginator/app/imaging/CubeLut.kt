package com.emaginator.app.imaging

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * A 3D LUT as found in Resolve / Adobe `.cube` files.
 *
 * [data] holds `size³` RGB entries, red index fastest, then green, then blue (the `.cube` order, and the
 * same layout as [ColorLut.data]). Inputs are mapped from [domainMin]..[domainMax] onto the grid.
 */
class CubeLut(
    val title: String,
    val size: Int,
    val data: FloatArray,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
) {
    init {
        require(size in 2..MAX_SIZE) { "LUT size $size isn't supported (2–$MAX_SIZE)" }
        require(data.size == size * size * size * 3) { "Expected ${size * size * size * 3} floats, got ${data.size}" }
        require(domainMin.size == 3 && domainMax.size == 3) { "Domain needs 3 values" }
    }

    private val n1 = size - 1
    private val sr = n1 / (domainMax[0] - domainMin[0])
    private val sg = n1 / (domainMax[1] - domainMin[1])
    private val sb = n1 / (domainMax[2] - domainMin[2])

    private fun grid(v: Float, min: Float, scale: Float): Float {
        val f = (v - min) * scale
        return if (f > 0f) (if (f < n1) f else n1.toFloat()) else 0f   // also maps NaN to 0
    }

    /** Tetrahedral interpolation; inputs outside the domain are clamped to it. */
    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val fr = grid(r, domainMin[0], sr); val fg = grid(g, domainMin[1], sg); val fb = grid(b, domainMin[2], sb)
        val r0 = min(fr.toInt(), n1 - 1); val g0 = min(fg.toInt(), n1 - 1); val b0 = min(fb.toInt(), n1 - 1)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        val sz = size
        val sR = 3; val sG = sz * 3; val sB = sz * sz * 3
        val c000 = ((b0 * sz + g0) * sz + r0) * 3
        val c111 = c000 + sR + sG + sB
        val d = data
        // The cube cell is split into six tetrahedra along its grey diagonal; pick the one holding the point.
        val i1: Int; val i2: Int; val w0: Float; val w1: Float; val w2: Float; val w3: Float
        if (dr > dg) {
            if (dg > db) { i1 = c000 + sR; i2 = c000 + sR + sG; w0 = 1f - dr; w1 = dr - dg; w2 = dg - db; w3 = db }
            else if (dr > db) { i1 = c000 + sR; i2 = c000 + sR + sB; w0 = 1f - dr; w1 = dr - db; w2 = db - dg; w3 = dg }
            else { i1 = c000 + sB; i2 = c000 + sR + sB; w0 = 1f - db; w1 = db - dr; w2 = dr - dg; w3 = dg }
        } else {
            if (db > dg) { i1 = c000 + sB; i2 = c000 + sG + sB; w0 = 1f - db; w1 = db - dg; w2 = dg - dr; w3 = dr }
            else if (db > dr) { i1 = c000 + sG; i2 = c000 + sG + sB; w0 = 1f - dg; w1 = dg - db; w2 = db - dr; w3 = dr }
            else { i1 = c000 + sG; i2 = c000 + sR + sG; w0 = 1f - dg; w1 = dg - dr; w2 = dr - db; w3 = db }
        }
        out[0] = w0 * d[c000] + w1 * d[i1] + w2 * d[i2] + w3 * d[c111]
        out[1] = w0 * d[c000 + 1] + w1 * d[i1 + 1] + w2 * d[i2 + 1] + w3 * d[c111 + 1]
        out[2] = w0 * d[c000 + 2] + w1 * d[i1 + 2] + w2 * d[i2 + 2] + w3 * d[c111 + 2]
    }

    /** Standard Resolve / Adobe `.cube` text. */
    fun toCubeText(): String {
        val n = size * size * size
        val sb = StringBuilder(n * 30 + 256)
        sb.append("# Created with Emaginator\n")
        sb.append("TITLE \"").append(title.replace('"', '\'').replace('\n', ' ').replace('\r', ' ')).append("\"\n")
        sb.append("LUT_3D_SIZE ").append(size).append('\n')
        sb.append("DOMAIN_MIN "); fixed(sb, domainMin[0]); sb.append(' '); fixed(sb, domainMin[1]); sb.append(' '); fixed(sb, domainMin[2]); sb.append('\n')
        sb.append("DOMAIN_MAX "); fixed(sb, domainMax[0]); sb.append(' '); fixed(sb, domainMax[1]); sb.append(' '); fixed(sb, domainMax[2]); sb.append('\n')
        sb.append('\n')
        for (i in 0 until n) {
            fixed(sb, data[i * 3]); sb.append(' '); fixed(sb, data[i * 3 + 1]); sb.append(' '); fixed(sb, data[i * 3 + 2]); sb.append('\n')
        }
        return sb.toString()
    }

    companion object {
        const val MAX_SIZE = 129

        /** The identity cube: every input maps to itself. */
        fun identity(size: Int = ColorLut.N, title: String = "Identity"): CubeLut {
            val m = (size - 1).toFloat()
            val d = FloatArray(size * size * size * 3)
            var i = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                d[i++] = r / m; d[i++] = g / m; d[i++] = b / m
            }
            return CubeLut(title, size, d)
        }

        /** Exports the app's own colour table (display sRGB in and out). */
        fun fromColorLut(lut: ColorLut, title: String): CubeLut = CubeLut(title, ColorLut.N, lut.data.copyOf())

        /**
         * Parses a 3D `.cube` file. Accepts comments (`#`, also after values), TITLE, LUT_3D_SIZE, DOMAIN_MIN/MAX,
         * LUT_3D_INPUT_RANGE, other keyword lines (ignored), CRLF and a UTF-8 BOM.
         * @throws IllegalArgumentException with a short message fit to show to the user.
         */
        fun parse(text: String, fallbackTitle: String = "LUT"): CubeLut = Parser(text).run(fallbackTitle)

        private fun fixed(sb: StringBuilder, v: Float) {
            var x = v.toDouble()
            if (!x.isFinite()) x = 0.0
            val l = (abs(x) * 1e6).roundToLong()
            if (x < 0 && l != 0L) sb.append('-')
            sb.append(l / 1_000_000).append('.')
            val frac = (l % 1_000_000).toInt()
            var p = 100_000
            while (p > 0) { sb.append('0' + (frac / p) % 10); p /= 10 }
        }
    }

    /** Hand-rolled scanner: no regex, no per-line substrings for the data lines. */
    private class Parser(private val s: String) {
        private var pos = 0
        private var lineNo = 0

        private fun fail(msg: String): Nothing = throw IllegalArgumentException(msg)
        private fun notCube(): Nothing = fail("This doesn't look like a .cube LUT file (line $lineNo)")

        fun run(fallbackTitle: String): CubeLut {
            val len = s.length
            if (len > 0 && s[0] == '﻿') pos = 1
            var title: String? = null
            var size = -1
            var size1d = -1
            val dMin = floatArrayOf(0f, 0f, 0f)
            val dMax = floatArrayOf(1f, 1f, 1f)
            var data: FloatArray? = null
            var expected = 0
            var entries = 0
            val tmp = FloatArray(3)
            while (pos < len) {
                lineNo++
                var end = s.indexOf('\n', pos)
                if (end < 0) end = len
                val next = end + 1
                var p = skipBlank(pos, end)
                if (p >= end || s[p] == '#' || s[p] == '\r') { pos = next; continue }
                val c = s[p]
                if (c.isDigit() || c == '-' || c == '+' || c == '.') {
                    if (size < 0) {
                        if (size1d > 0) fail(ONE_D)
                        fail("Missing LUT_3D_SIZE before the data (line $lineNo)")
                    }
                    p = numbers(p, end, tmp, 3)
                    if (p < 0) fail("Line $lineNo: expected 3 numbers")
                    if (entries < expected) {
                        val o = entries * 3
                        val d = data!!
                        d[o] = tmp[0]; d[o + 1] = tmp[1]; d[o + 2] = tmp[2]
                    }
                    entries++
                } else if (c in 'A'..'Z' || c in 'a'..'z') {
                    var k = p
                    while (k < end && !isBlank(s[k])) k++
                    val key = s.substring(p, k)
                    when (key) {
                        "TITLE" -> {
                            var t = s.substring(k, end).trim()
                            if (t.length >= 2 && t.startsWith('"')) t = t.substring(1, t.lastIndexOf('"').takeIf { it > 0 } ?: t.length)
                            title = t.trim().ifEmpty { null }
                        }
                        "LUT_3D_SIZE" -> {
                            if (entries > 0) notCube()
                            val v = s.substring(k, end).trim().toIntOrNull() ?: fail("Invalid LUT_3D_SIZE (line $lineNo)")
                            if (v !in 2..MAX_SIZE) fail("LUT size $v isn't supported (2–$MAX_SIZE)")
                            size = v
                            expected = v * v * v
                            data = FloatArray(expected * 3)
                        }
                        "LUT_1D_SIZE" -> size1d = s.substring(k, end).trim().toIntOrNull() ?: 1
                        "DOMAIN_MIN" -> if (numbers(k, end, dMin, 3) < 0) fail("Invalid DOMAIN_MIN (line $lineNo)")
                        "DOMAIN_MAX" -> if (numbers(k, end, dMax, 3) < 0) fail("Invalid DOMAIN_MAX (line $lineNo)")
                        "LUT_3D_INPUT_RANGE" -> {
                            if (numbers(k, end, tmp, 2) < 0) fail("Invalid LUT_3D_INPUT_RANGE (line $lineNo)")
                            dMin.fill(tmp[0]); dMax.fill(tmp[1])
                        }
                        else -> if (!key.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' }) notCube()
                    }
                } else {
                    notCube()
                }
                pos = next
            }
            if (size1d > 0 && size < 0) fail(ONE_D)
            if (size < 0) fail("This doesn't look like a .cube LUT file (no LUT_3D_SIZE)")
            if (size1d > 0) fail("LUTs with a 1D shaper aren't supported")
            if (entries != expected) fail("Expected $expected values, found $entries")
            for (i in 0..2) if (!(dMax[i] > dMin[i])) fail("Invalid DOMAIN_MIN / DOMAIN_MAX")
            return CubeLut(title ?: fallbackTitle, size, data!!, dMin, dMax)
        }

        private fun isBlank(c: Char) = c == ' ' || c == '\t' || c == '\r' || c == '\u000C'

        private fun skipBlank(from: Int, end: Int): Int {
            var p = from
            while (p < end && isBlank(s[p])) p++
            return p
        }

        /** Reads exactly [count] numbers from [from] until [end] (a trailing comment is allowed); -1 on failure. */
        private fun numbers(from: Int, end: Int, out: FloatArray, count: Int): Int {
            var p = from
            for (k in 0 until count) {
                p = skipBlank(p, end)
                if (p >= end || s[p] == '#') return -1
                p = number(p, end, out, k)
                if (p < 0) return -1
            }
            p = skipBlank(p, end)
            return if (p >= end || s[p] == '#') p else -1
        }

        /** Parses one decimal number into out[k]; returns the index after it, or -1. */
        private fun number(from: Int, end: Int, out: FloatArray, k: Int): Int {
            var p = from
            var neg = false
            if (s[p] == '-' || s[p] == '+') { neg = s[p] == '-'; p++ }
            var mant = 0L; var digits = 0; var exp10 = 0; var any = false
            while (p < end) {
                val d = s[p] - '0'
                if (d !in 0..9) break
                any = true
                if (digits < 18) { mant = mant * 10 + d; if (mant != 0L) digits++ } else exp10++
                p++
            }
            if (p < end && s[p] == '.') {
                p++
                while (p < end) {
                    val d = s[p] - '0'
                    if (d !in 0..9) break
                    any = true
                    if (digits < 18) { mant = mant * 10 + d; if (mant != 0L) digits++; exp10-- }
                    p++
                }
            }
            if (!any) return -1
            if (p < end && (s[p] == 'e' || s[p] == 'E')) {
                p++
                var eneg = false
                if (p < end && (s[p] == '-' || s[p] == '+')) { eneg = s[p] == '-'; p++ }
                var e = 0; var eany = false
                while (p < end) {
                    val d = s[p] - '0'
                    if (d !in 0..9) break
                    if (e < 10000) e = e * 10 + d
                    eany = true; p++
                }
                if (!eany) return -1
                exp10 += if (eneg) -e else e
            }
            if (p < end && !isBlank(s[p]) && s[p] != '#') return -1
            var v = mant.toDouble()
            if (mant != 0L) v = if (exp10 in -22..22) { if (exp10 >= 0) v * POW10[exp10] else v / POW10[-exp10] } else v * Math.pow(10.0, exp10.toDouble())
            val f = (if (neg) -v else v).toFloat()
            if (!f.isFinite()) return -1
            out[k] = f
            return p
        }
    }
}

private const val ONE_D = "This is a 1D LUT; only 3D LUTs are supported"
private val POW10 = DoubleArray(23) { Math.pow(10.0, it.toDouble()) }

/** An imported or built-in LUT as used by a [Grade]: the cube, how its input is encoded, and how strongly to mix it. */
@Immutable
data class AppliedLut(val id: String, val name: String, val input: LutInput, val amount: Float = 1f, val cube: CubeLut)
