package com.abhinav.mediacompressor.effects

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.RgbMatrix
import com.abhinav.mediacompressor.logic.UnderwaterMath

/**
 * Underwater mode (manual toggle – the GT 7 Pro has no barometer to detect water).
 * Restores the red that water absorbs, using gains measured from the picture itself.
 */
object Underwater {

    /** Photo: measure gains on the (gamma-encoded) bitmap and apply via ColorMatrix. */
    fun applyToPhoto(src: Bitmap): Bitmap {
        val (r, g, b) = channelMeans(src, linear = false)
        val gains = UnderwaterMath.gains(r, g, b)
        val out = Bitmap.createBitmap(
            src.width, src.height, Bitmap.Config.ARGB_8888, true,
            src.colorSpace ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB),
        )
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(UnderwaterMath.colorMatrix4x5(gains)))
        }
        Canvas(out).drawBitmap(src, 0f, 0f, paint)
        return out
    }

    /** Video: measure gains on a frame ~1 s in, then apply as a GPU colour matrix (linear light). */
    @OptIn(UnstableApi::class)
    fun videoEffect(context: Context, uri: Uri): RgbMatrix {
        val gains = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.frameAtTime
                frame?.let {
                    val (mr, mg, mb) = channelMeans(it, linear = true)
                    it.recycle()
                    UnderwaterMath.gains(mr, mg, mb)
                }
            } finally {
                r.release()
            }
        }.getOrNull() ?: UnderwaterMath.DEFAULT

        val m = UnderwaterMath.matrix4x4ColumnMajor(gains, pivot = UnderwaterMath.PIVOT_LINEAR)
        return RgbMatrix { _, _ -> m }
    }

    /** Average R, G, B in 0..1 over a 64x64 sample grid (optionally in linear light). */
    private fun channelMeans(bmp: Bitmap, linear: Boolean): Triple<Float, Float, Float> {
        val n = 64
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var count = 0
        for (yi in 0 until n) for (xi in 0 until n) {
            val x = (xi + 0.5f) * bmp.width / n
            val y = (yi + 0.5f) * bmp.height / n
            val c = bmp.getPixel(x.toInt().coerceIn(0, bmp.width - 1), y.toInt().coerceIn(0, bmp.height - 1))
            var r = ((c shr 16) and 0xFF) / 255f
            var g = ((c shr 8) and 0xFF) / 255f
            var b = (c and 0xFF) / 255f
            if (linear) {
                r = UnderwaterMath.srgbToLinear(r); g = UnderwaterMath.srgbToLinear(g); b = UnderwaterMath.srgbToLinear(b)
            }
            sr += r; sg += g; sb += b; count++
        }
        return Triple((sr / count).toFloat(), (sg / count).toFloat(), (sb / count).toFloat())
    }
}
