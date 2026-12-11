package com.abhinav.mediacompressor.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitMathTest {

    @Test fun alpha_endpoints_and_midpoint() {
        assertEquals(0f, PortraitMath.subjectAlpha(0f), 0f)
        assertEquals(0f, PortraitMath.subjectAlpha(PortraitMath.EDGE_LO), 0f)
        assertEquals(0.5f, PortraitMath.subjectAlpha(0.5f), 1e-6f)
        assertEquals(1f, PortraitMath.subjectAlpha(PortraitMath.EDGE_HI), 0f)
        assertEquals(1f, PortraitMath.subjectAlpha(1f), 0f)
    }

    @Test fun alpha_is_monotonic() {
        var prev = -1f
        for (i in 0..100) {
            val a = PortraitMath.subjectAlpha(i / 100f)
            assertTrue(a >= prev); prev = a
        }
    }

    @Test fun no_person_means_no_blur() {
        assertFalse(PortraitMath.hasSubject(FloatArray(256 * 256) { 0.01f }))
        val mask = FloatArray(256 * 256) { if (it < 256 * 64) 0.95f else 0f }   // top quarter is a person
        assertEquals(0.25f, PortraitMath.coverage(mask), 1e-6f)
        assertTrue(PortraitMath.hasSubject(mask))
    }

    @Test fun blur_scales_with_resolution() {
        assertTrue(PortraitMath.blurDownscale(8160) > PortraitMath.blurDownscale(4000))
        assertTrue(PortraitMath.blurDownscale(4000) > PortraitMath.blurDownscale(1920))
    }
}
