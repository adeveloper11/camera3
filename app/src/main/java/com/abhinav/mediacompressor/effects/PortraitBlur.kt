package com.abhinav.mediacompressor.effects

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.abhinav.mediacompressor.logic.PortraitMath
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Portrait photo: on-device person segmentation (MediaPipe Selfie Segmentation, Apache 2.0,
 * converted to stock TFLite ops – see third_party/README.md) + background blur.
 * Fully offline; the 250 KB model ships inside the APK.
 */
class PortraitBlur(context: Context) : AutoCloseable {

    private val interpreter: Interpreter = Interpreter(loadModel(context), Interpreter.Options().apply {
        setNumThreads(4)
    })

    /** Returns a new bitmap with the background blurred, or [src] unchanged if no person found. */
    fun apply(src: Bitmap): Bitmap {
        val mask = segment(src)
        if (!PortraitMath.hasSubject(mask)) return src

        // 1) background: heavy blur by down- then up-scaling (bilinear twice ≈ wide gaussian)
        val down = PortraitMath.blurDownscale(max(src.width, src.height))
        val small = Bitmap.createScaledBitmap(src, max(1, src.width / down), max(1, src.height / down), true)
        val smaller = Bitmap.createScaledBitmap(small, max(1, small.width / 2), max(1, small.height / 2), true)
        val blurred = Bitmap.createScaledBitmap(
            Bitmap.createScaledBitmap(smaller, small.width, small.height, true),
            src.width, src.height, true,
        )
        small.recycle(); smaller.recycle()

        // 2) subject alpha mask at model resolution, feathered, scaled up smoothly
        val alphaPixels = IntArray(SIZE * SIZE) { i ->
            val a = (PortraitMath.subjectAlpha(mask[i]) * 255f).toInt().coerceIn(0, 255)
            a shl 24
        }
        val alphaSmall = Bitmap.createBitmap(alphaPixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val alpha = Bitmap.createScaledBitmap(alphaSmall, src.width, src.height, true)
        alphaSmall.recycle()

        // 3) sharp subject = src masked by alpha; draw it over the blurred background
        val subject = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(subject).apply {
            drawBitmap(alpha, 0f, 0f, null)
            drawBitmap(src, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) })
        }
        alpha.recycle()

        val out = blurred.copy(Bitmap.Config.ARGB_8888, true)
        blurred.recycle()
        Canvas(out).drawBitmap(subject, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        subject.recycle()
        return out
    }

    /** Person probability per pixel, SIZE x SIZE, row-major. */
    fun segment(src: Bitmap): FloatArray {
        val scaled = Bitmap.createScaledBitmap(src, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE)
        scaled.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE)
        if (scaled !== src) scaled.recycle()

        val input = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        for (c in px) {
            input.putFloat(((c shr 16) and 0xFF) / 255f)
            input.putFloat(((c shr 8) and 0xFF) / 255f)
            input.putFloat((c and 0xFF) / 255f)
        }
        input.rewind()
        val output = ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder())
        interpreter.run(input, output)
        output.rewind()
        return FloatArray(SIZE * SIZE) { output.float }
    }

    override fun close() = interpreter.close()

    companion object {
        const val SIZE = 256
        private const val MODEL = "selfie_segmentation.tflite"

        private fun loadModel(context: Context): ByteBuffer {
            val bytes = context.assets.open(MODEL).use { it.readBytes() }
            return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
                put(bytes); rewind()
            }
        }
    }
}
