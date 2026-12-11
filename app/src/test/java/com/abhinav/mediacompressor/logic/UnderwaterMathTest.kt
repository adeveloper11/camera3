package com.abhinav.mediacompressor.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class UnderwaterMathTest {

    @Test fun neutral_grey_needs_no_correction() {
        val g = UnderwaterMath.gains(0.5f, 0.5f, 0.5f)
        assertEquals(1f, g.r, 1e-4f); assertEquals(1f, g.g, 1e-4f); assertEquals(1f, g.b, 1e-4f)
    }

    @Test fun blue_green_cast_boosts_red_and_cuts_blue() {
        val g = UnderwaterMath.gains(0.15f, 0.45f, 0.55f)
        assertEquals(0.38333f / 0.15f, g.r, 1e-3f)
        assertTrue(g.g < 1f && g.b < 1f)
        // the average colour comes out (nearly) neutral
        val m = UnderwaterMath.matrix4x4ColumnMajor(g, contrast = 1f)
        val (r, gg, b) = UnderwaterMath.apply(m, 0.15f, 0.45f, 0.55f)
        assertTrue("r=$r g=$gg b=$b", abs(r - gg) < 0.01f && abs(gg - b) < 0.01f)
    }

    @Test fun red_gain_is_limited_so_noise_isnt_blown_up() {
        assertEquals(UnderwaterMath.MAX_RED_GAIN, UnderwaterMath.gains(0.001f, 0.5f, 0.6f).r, 0f)
    }

    @Test fun red_is_never_reduced() {
        assertEquals(1f, UnderwaterMath.gains(0.8f, 0.3f, 0.3f).r, 0f)
    }

    @Test fun contrast_keeps_pivot_fixed() {
        val one = UnderwaterMath.Gains(1f, 1f, 1f)
        for (pivot in listOf(UnderwaterMath.PIVOT_SRGB, UnderwaterMath.PIVOT_LINEAR)) {
            val m = UnderwaterMath.matrix4x4ColumnMajor(one, contrast = 1.3f, pivot = pivot)
            val (r, g, b) = UnderwaterMath.apply(m, pivot, pivot, pivot)
            assertEquals(pivot, r, 1e-5f); assertEquals(pivot, g, 1e-5f); assertEquals(pivot, b, 1e-5f)
        }
    }

    @Test fun android_4x5_matrix_matches_gl_4x4() {
        val g = UnderwaterMath.gains(0.2f, 0.5f, 0.6f)
        val m4 = UnderwaterMath.matrix4x4ColumnMajor(g)
        val m5 = UnderwaterMath.colorMatrix4x5(g)
        val input = floatArrayOf(0.3f, 0.4f, 0.5f)
        val gl = UnderwaterMath.apply(m4, input[0], input[1], input[2])
        // Android ColorMatrix works on 0..255 values, row-major with offset in column 4
        fun row(i: Int) = ((m5[i * 5] * input[0] + m5[i * 5 + 1] * input[1] + m5[i * 5 + 2] * input[2]) * 255f + m5[i * 5 + 4]) / 255f
        assertEquals(gl.first, row(0).coerceIn(0f, 1f), 1e-4f)
        assertEquals(gl.second, row(1).coerceIn(0f, 1f), 1e-4f)
        assertEquals(gl.third, row(2).coerceIn(0f, 1f), 1e-4f)
    }

    @Test fun srgb_to_linear_reference_points() {
        assertEquals(0f, UnderwaterMath.srgbToLinear(0f), 0f)
        assertEquals(1f, UnderwaterMath.srgbToLinear(1f), 1e-6f)
        assertEquals(0.2140f, UnderwaterMath.srgbToLinear(0.5f), 1e-3f)
    }
}
