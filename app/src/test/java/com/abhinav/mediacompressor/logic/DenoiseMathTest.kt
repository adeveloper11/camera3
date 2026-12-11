package com.abhinav.mediacompressor.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sqrt

class DenoiseMathTest {

    @Test fun first_frame_has_no_history() =
        assertEquals(0f, DenoiseMath.historyWeight(0f, 0.8f, hasHistory = false), 0f)

    @Test fun static_pixel_uses_full_strength() =
        assertEquals(0.8f, DenoiseMath.historyWeight(0f, 0.8f, hasHistory = true), 1e-6f)

    @Test fun strong_motion_uses_current_frame_only() =
        assertEquals(0f, DenoiseMath.historyWeight(DenoiseMath.MOTION_HI, 0.8f, hasHistory = true), 1e-6f)

    @Test fun weight_falls_monotonically_with_motion() {
        var prev = Float.MAX_VALUE
        var d = 0f
        while (d <= 0.2f) {
            val w = DenoiseMath.historyWeight(d, 0.8f, true)
            assertTrue("w($d)=$w > $prev", w <= prev + 1e-6f)
            prev = w; d += 0.005f
        }
    }

    @Test fun lift_keeps_black_and_white_and_brightens_shadows() {
        assertEquals(0f, DenoiseMath.lift(0f, 0.8f), 0f)
        assertEquals(1f, DenoiseMath.lift(1f, 0.8f), 1e-6f)
        assertTrue(DenoiseMath.lift(0.1f, 0.8f) > 0.1f)
    }

    /** Simulates the shader on a static noisy pixel: noise must drop by the predicted factor. */
    @Test fun recursive_filter_reduces_static_noise() {
        val rnd = Random(42)
        val strength = 0.8f
        val truth = 0.2f
        val sigma = 0.01f   // small sensor noise, below the motion threshold
        var out = truth
        var hasHistory = false
        val inNoise = ArrayList<Float>(); val outNoise = ArrayList<Float>()
        repeat(4000) { i ->
            val cur = truth + (rnd.nextGaussian() * sigma).toFloat()
            val diff = kotlin.math.abs(cur - out) * sqrt(3f)   // same offset on R, G and B
            val w = DenoiseMath.historyWeight(diff, strength, hasHistory)
            out = DenoiseMath.blend(cur, out, w)
            hasHistory = true
            if (i > 50) { inNoise += cur - truth; outNoise += out - truth }
        }
        fun std(v: List<Float>) = sqrt(v.map { it * it }.average()).toFloat()
        val ratio = std(outNoise) / std(inNoise)
        val predicted = DenoiseMath.staticNoiseFactor(strength)   // ~0.33
        assertTrue("noise ratio $ratio vs predicted $predicted", ratio < predicted * 1.25f && ratio > predicted * 0.75f)
    }

    /** A sudden change (moving object) must pass straight through – no ghost trail. */
    @Test fun motion_step_has_no_ghosting() {
        var out = 0.2f
        val cur = 0.7f
        val diff = DenoiseMath.absDiff(cur, cur, cur, out, out, out)
        val w = DenoiseMath.historyWeight(diff, 0.8f, true)
        out = DenoiseMath.blend(cur, out, w)
        assertEquals(cur, out, 1e-6f)
    }
}
