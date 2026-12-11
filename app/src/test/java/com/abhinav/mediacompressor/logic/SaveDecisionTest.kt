package com.abhinav.mediacompressor.logic

import com.abhinav.mediacompressor.logic.SaveDecision.Video
import org.junit.Assert.assertEquals
import org.junit.Test

class SaveDecisionTest {

    @Test fun smaller_output_replaces_original() =
        assertEquals(Video.COMPRESSED_ONLY, SaveDecision.video(100, 40, keepOriginal = false, processed = false))

    @Test fun keep_original_saves_both() =
        assertEquals(Video.BOTH, SaveDecision.video(100, 40, keepOriginal = true, processed = false))

    @Test fun larger_plain_compression_keeps_original_only() {
        assertEquals(Video.ORIGINAL_ONLY, SaveDecision.video(100, 120, keepOriginal = false, processed = false))
        assertEquals(Video.ORIGINAL_ONLY, SaveDecision.video(100, 100, keepOriginal = true, processed = false))
    }

    @Test fun processed_video_is_kept_even_if_larger() =
        assertEquals(Video.COMPRESSED_ONLY, SaveDecision.video(100, 150, keepOriginal = false, processed = true))

    @Test fun empty_output_never_replaces_original() =
        assertEquals(Video.ORIGINAL_ONLY, SaveDecision.video(100, 0, keepOriginal = false, processed = true))

    @Test fun unknown_original_size_trusts_output() =
        assertEquals(Video.COMPRESSED_ONLY, SaveDecision.video(-1, 50, keepOriginal = false, processed = false))
}
