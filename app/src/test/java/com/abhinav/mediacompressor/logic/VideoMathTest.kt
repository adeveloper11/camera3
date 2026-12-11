package com.abhinav.mediacompressor.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoMathTest {

    @Test fun bitrate_1080p30_hevc_balanced() {
        // 1920*1080*30*0.06
        assertEquals(3_732_480, VideoMath.targetBitrate(1920, 1080, 30f, 1f, hevc = true, sourceBitrate = null))
    }

    @Test fun bitrate_never_above_80_percent_of_source() {
        assertEquals(1_600_000, VideoMath.targetBitrate(1920, 1080, 30f, 1.5f, hevc = true, sourceBitrate = 2_000_000))
    }

    @Test fun bitrate_clamped_to_min_and_max() {
        assertEquals(VideoMath.MIN_BITRATE.toInt(), VideoMath.targetBitrate(160, 120, 15f, 0.6f, hevc = true, sourceBitrate = null))
        assertEquals(VideoMath.MAX_BITRATE.toInt(), VideoMath.targetBitrate(7680, 4320, 60f, 1.5f, hevc = false, sourceBitrate = null))
    }

    @Test fun hevc_needs_less_bitrate_than_h264() {
        val hevc = VideoMath.targetBitrate(3840, 2160, 30f, 1f, hevc = true, sourceBitrate = null)
        val avc = VideoMath.targetBitrate(3840, 2160, 30f, 1f, hevc = false, sourceBitrate = null)
        assertTrue(hevc < avc)
    }

    @Test fun fps_outside_range_is_clamped() {
        val at240 = VideoMath.targetBitrate(1280, 720, 240f, 1f, hevc = true, sourceBitrate = null)
        val at60 = VideoMath.targetBitrate(1280, 720, 60f, 1f, hevc = true, sourceBitrate = null)
        assertEquals(at60, at240)
    }

    @Test fun rotation_swaps_display_size() {
        assertEquals(2160 to 3840, VideoMath.displaySize(3840, 2160, 90))
        assertEquals(3840 to 2160, VideoMath.displaySize(3840, 2160, 180))
    }

    @Test fun downscale_landscape_and_portrait_4k_to_1080() {
        assertEquals(1920 to 1080, VideoMath.scaledSize(3840, 2160, 1080))
        assertEquals(1080 to 1920, VideoMath.scaledSize(2160, 3840, 1080))
    }

    @Test fun never_upscale_and_null_limit_means_keep() {
        assertNull(VideoMath.scaledSize(1280, 720, 1080))
        assertNull(VideoMath.scaledSize(3840, 2160, null))
    }

    @Test fun scaled_dimensions_are_even() {
        val (w, h) = VideoMath.scaledSize(1001, 751, 500)!!
        assertEquals(0, w % 2); assertEquals(0, h % 2)
        assertEquals(500, h)
    }

    @Test fun frame_rate_fallbacks() {
        assertEquals(60f, VideoMath.frameRate(60f, 10, 1000), 0f)
        assertEquals(29.97f, VideoMath.frameRate(null, 2997, 100_000), 0.01f)
        assertEquals(30f, VideoMath.frameRate(0f, null, null), 0f)
    }
}
