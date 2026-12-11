package com.abhinav.mediacompressor.logic

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Pure functions (no Android imports) shared by the app and the JVM unit tests.
 * Anything decision-making lives here so it can be tested without a phone.
 */

/** Video sizing and bitrate rules used by VideoCompressor. */
object VideoMath {

    const val MIN_BITRATE = 500_000L
    const val MAX_BITRATE = 40_000_000L

    /** Bits per pixel per frame. HEVC needs ~40% less than H.264 for the same quality. */
    fun bitsPerPixel(hevc: Boolean) = if (hevc) 0.06f else 0.10f

    fun targetBitrate(
        width: Int, height: Int, fps: Float, qualityFactor: Float,
        hevc: Boolean, sourceBitrate: Int?,
    ): Int {
        val f = fps.coerceIn(15f, 60f)
        var target = (width.toLong() * height * f * bitsPerPixel(hevc) * qualityFactor).toLong()
        if (sourceBitrate != null && sourceBitrate > 0) target = min(target, (sourceBitrate * 0.8).toLong())
        return target.coerceIn(MIN_BITRATE, MAX_BITRATE).toInt()
    }

    /** Displayed size after applying the stored rotation. */
    fun displaySize(width: Int, height: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (rotationDegrees % 180 != 0) height to width else width to height

    /**
     * Downscale so the short side is at most [maxShortSide]; never upscales.
     * Returns null when no scaling is needed. Results are even (encoders require it).
     */
    fun scaledSize(width: Int, height: Int, maxShortSide: Int?): Pair<Int, Int>? {
        if (maxShortSide == null) return null
        val short = min(width, height)
        if (short <= maxShortSide) return null
        val s = maxShortSide.toFloat() / short
        return even(width * s) to even(height * s)
    }

    fun even(v: Float): Int = max(2, (v / 2f).roundToInt() * 2)

    /** Frame rate from metadata, falling back to frames/duration, then 30. */
    fun frameRate(captureFps: Float?, frameCount: Int?, durationMs: Long?): Float = when {
        captureFps != null && captureFps > 0f -> captureFps
        frameCount != null && durationMs != null && durationMs > 0 -> frameCount * 1000f / durationMs
        else -> 30f
    }
}

/** What to store after processing a capture. */
object SaveDecision {

    enum class Video { COMPRESSED_ONLY, ORIGINAL_ONLY, BOTH }

    /**
     * @param processed true when the re-encode also applied an effect (night / underwater):
     *        then the processed file is the point, even if it came out larger.
     */
    fun video(originalBytes: Long, outputBytes: Long, keepOriginal: Boolean, processed: Boolean): Video {
        val useful = outputBytes > 0 && (processed || originalBytes <= 0 || outputBytes < originalBytes)
        return when {
            !useful -> Video.ORIGINAL_ONLY
            keepOriginal -> Video.BOTH
            else -> Video.COMPRESSED_ONLY
        }
    }
}

/**
 * Underwater colour restoration. Water absorbs red first, then green, so footage turns
 * blue-green. We estimate per-channel gains from the average colour (grey-world, limited so
 * noise in the red channel isn't blown up) and add a little contrast.
 */
object UnderwaterMath {

    const val MAX_RED_GAIN = 3.0f
    const val MAX_OTHER_GAIN = 1.6f
    const val CONTRAST = 1.12f

    data class Gains(val r: Float, val g: Float, val b: Float)

    /** Means in 0..1. */
    fun gains(meanR: Float, meanG: Float, meanB: Float): Gains {
        val eps = 1e-3f
        val target = (meanR + meanG + meanB) / 3f
        val r = (target / max(meanR, eps)).coerceIn(1f, MAX_RED_GAIN)       // only ever boost red
        val g = (target / max(meanG, eps)).coerceIn(1f / MAX_OTHER_GAIN, MAX_OTHER_GAIN)
        val b = (target / max(meanB, eps)).coerceIn(1f / MAX_OTHER_GAIN, MAX_OTHER_GAIN)
        return Gains(r, g, b)
    }

    /** Typical gains for when no frame is available to measure. */
    val DEFAULT = Gains(1.8f, 1.0f, 0.85f)

    /** Mid-grey in gamma-encoded (sRGB) values and in linear light. */
    const val PIVOT_SRGB = 0.5f
    const val PIVOT_LINEAR = 0.18f

    fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    /**
     * 4x4 RGBA matrix, column-major (OpenGL / Media3 RgbMatrix convention), applying gains
     * then contrast around [pivot]: out = C*(gain*in - pivot) + pivot.
     * Media3 effects see linear light, so video uses PIVOT_LINEAR.
     * The offset lives in the 4th column, multiplied by alpha (=1).
     */
    fun matrix4x4ColumnMajor(g: Gains, contrast: Float = CONTRAST, pivot: Float = PIVOT_SRGB): FloatArray {
        val off = pivot * (1f - contrast)
        return floatArrayOf(
            contrast * g.r, 0f, 0f, 0f,      // column 0 (R in)
            0f, contrast * g.g, 0f, 0f,      // column 1 (G in)
            0f, 0f, contrast * g.b, 0f,      // column 2 (B in)
            off, off, off, 1f,               // column 3 (A in) -> offset
        )
    }

    /** Same transform as Android's 4x5 ColorMatrix (row-major, offsets in 0..255). */
    fun colorMatrix4x5(g: Gains, contrast: Float = CONTRAST): FloatArray {
        val off = 255f * 0.5f * (1f - contrast)
        return floatArrayOf(
            contrast * g.r, 0f, 0f, 0f, off,
            0f, contrast * g.g, 0f, 0f, off,
            0f, 0f, contrast * g.b, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** Applies the 4x4 column-major matrix to an RGB triple (for tests / CPU reference). */
    fun apply(m: FloatArray, r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        fun row(i: Int) = m[i] * r + m[4 + i] * g + m[8 + i] * b + m[12 + i] * 1f
        return Triple(row(0).coerceIn(0f, 1f), row(1).coerceIn(0f, 1f), row(2).coerceIn(0f, 1f))
    }
}

/**
 * CPU reference of the night-video GPU shader (TemporalDenoiseEffect), so its maths is tested.
 * Recursive temporal filter: out = mix(current, previousOut, w), where w falls to 0 where the
 * pixel changed a lot (motion), which avoids ghosting. Then a shadow lift for brightness.
 */
object DenoiseMath {

    const val MOTION_LO = 0.04f
    const val MOTION_HI = 0.12f

    fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Weight given to the previous (already denoised) frame. */
    fun historyWeight(diff: Float, strength: Float, hasHistory: Boolean): Float =
        if (!hasHistory) 0f else strength * (1f - smoothstep(MOTION_LO, MOTION_HI, diff))

    fun blend(current: Float, previous: Float, w: Float) = current + (previous - current) * w

    /** Gamma-style shadow lift; gamma < 1 brightens shadows, keeps 0 and 1 fixed. */
    fun lift(v: Float, gamma: Float): Float = v.coerceIn(0f, 1f).pow(gamma)

    /** Approximate noise reduction (std-dev factor) of the recursive filter on static scenes. */
    fun staticNoiseFactor(strength: Float): Float {
        // variance of an exponential moving average with alpha = 1 - strength
        val a = 1f - strength
        return kotlin.math.sqrt(a / (2f - a))
    }

    fun absDiff(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val dr = r1 - r2; val dg = g1 - g2; val db = b1 - b2
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }
}

/** Portrait mask -> blend factor. */
object PortraitMath {
    const val EDGE_LO = 0.35f
    const val EDGE_HI = 0.65f

    /** 1 = keep sharp subject, 0 = use blurred background, smooth (feathered) in between. */
    fun subjectAlpha(probability: Float): Float = DenoiseMath.smoothstep(EDGE_LO, EDGE_HI, probability)

    /** Fraction of the frame the subject covers – used to skip blur when no person is found. */
    fun coverage(mask: FloatArray, threshold: Float = 0.5f): Float =
        if (mask.isEmpty()) 0f else mask.count { it >= threshold }.toFloat() / mask.size

    const val MIN_COVERAGE = 0.02f

    fun hasSubject(mask: FloatArray) = coverage(mask) >= MIN_COVERAGE

    /** Blur radius in pixels proportional to image size (bokeh strength). */
    fun blurDownscale(longSide: Int): Int = when {
        longSide >= 6000 -> 24
        longSide >= 3000 -> 16
        else -> 10
    }

    fun isClose(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
}
