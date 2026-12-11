package com.abhinav.mediacompressor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.text.format.Formatter
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import com.abhinav.mediacompressor.effects.PortraitBlur
import com.abhinav.mediacompressor.effects.TemporalDenoiseEffect
import com.abhinav.mediacompressor.effects.Underwater
import com.abhinav.mediacompressor.logic.SaveDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt

/**
 * Runs after every capture, one job at a time, in an app-wide scope so the camera stays usable
 * (and work continues) while a photo is processed or a video is re-encoded.
 * Captures are saved to DCIM/MediaCompressor.
 */
@OptIn(UnstableApi::class)
object CaptureProcessor {

    data class PhotoOptions(
        val toWebp: Boolean,
        val keepOriginal: Boolean,
        val portrait: Boolean = false,
        val underwater: Boolean = false,
    )

    data class VideoOptions(
        val compress: Boolean,
        val keepOriginal: Boolean,
        val night: Boolean = false,
        val underwater: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val pending = AtomicInteger()
    private val dir = "${Environment.DIRECTORY_DCIM}/${MediaStoreSaver.FOLDER}"
    private var portraitBlur: PortraitBlur? = null

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val _lastSaved = MutableStateFlow<Pair<Uri, String>?>(null) // uri, mime
    val lastSaved: StateFlow<Pair<Uri, String>?> = _lastSaved

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    private fun size(ctx: Context, v: Long) = Formatter.formatShortFileSize(ctx, v)

    // ------------------------------------------------------------------ photos

    fun photo(context: Context, jpeg: File, opt: PhotoOptions) {
        val ctx = context.applicationContext
        val name = "IMG_${stamp()}" + when {
            opt.portrait -> "_portrait"
            opt.underwater -> "_underwater"
            else -> ""
        }
        val effects = opt.portrait || opt.underwater
        pending.incrementAndGet()
        scope.launch {
            lock.withLock {
                _status.value = (if (effects) "Processing photo…" else "Saving photo…") + queueSuffix()
                var jpegSaved = false
                try {
                    // The untouched camera JPEG: wanted when nothing else is produced, or kept on request
                    if ((!opt.toWebp && !effects) || opt.keepOriginal) {
                        val origName = if (effects || opt.toWebp) "${name}_orig.jpg" else "$name.jpg"
                        val uri = io { MediaStoreSaver.save(ctx, jpeg, origName, "image/jpeg", false, dir) }
                        jpegSaved = true
                        _lastSaved.value = uri to "image/jpeg"
                    }
                    if (opt.toWebp || effects) {
                        val asJpeg = !opt.toWebp
                        val ext = if (asJpeg) "jpg" else "webp"
                        val mime = if (asJpeg) "image/jpeg" else "image/webp"
                        val out = File(ctx.cacheDir, "$name.$ext")
                        try {
                            io {
                                ImageCompressor.convertToWebp(
                                    ctx, Uri.fromFile(jpeg), out,
                                    transform = transformFor(ctx, opt), asJpeg = asJpeg,
                                )
                                val uri = MediaStoreSaver.save(ctx, out, "$name.$ext", mime, false, dir)
                                _lastSaved.value = uri to mime
                            }
                            val what = listOfNotNull(
                                "portrait".takeIf { opt.portrait }, "underwater".takeIf { opt.underwater },
                            ).joinToString(" + ").ifEmpty { "photo" }
                            _status.value = "Saved $what: ${size(ctx, jpeg.length())} JPEG → ${size(ctx, out.length())} ${ext.uppercase()}"
                        } finally {
                            out.delete()
                        }
                    } else {
                        _status.value = "Photo saved (${size(ctx, jpeg.length())})"
                    }
                } catch (e: Throwable) {
                    // Never lose a shot: fall back to the camera JPEG
                    if (!jpegSaved) runCatching {
                        val uri = io { MediaStoreSaver.save(ctx, jpeg, "$name.jpg", "image/jpeg", false, dir) }
                        _lastSaved.value = uri to "image/jpeg"
                    }
                    _status.value = "Processing failed, kept JPEG: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    jpeg.delete()
                    pending.decrementAndGet()
                }
            }
        }
    }

    private fun transformFor(ctx: Context, opt: PhotoOptions): ((Bitmap) -> Bitmap)? {
        if (!opt.portrait && !opt.underwater) return null
        return { input ->
            var bmp = input
            if (opt.portrait) {
                // Portrait works on <= 12 MP so a 50 MP frame can't run the phone out of memory
                bmp = downscaleTo(bmp, PORTRAIT_MAX_PIXELS)
                val blur = portraitBlur ?: PortraitBlur(ctx).also { portraitBlur = it }
                bmp = swap(bmp, blur.apply(bmp), input)
            }
            if (opt.underwater) bmp = swap(bmp, Underwater.applyToPhoto(bmp), input)
            bmp
        }
    }

    /** Returns [next]; recycles [prev] if it's an intermediate (not the caller's input). */
    private fun swap(prev: Bitmap, next: Bitmap, input: Bitmap): Bitmap {
        if (next !== prev && prev !== input) prev.recycle()
        return next
    }

    private const val PORTRAIT_MAX_PIXELS = 12_500_000L

    private fun downscaleTo(src: Bitmap, maxPixels: Long): Bitmap {
        val px = src.width.toLong() * src.height
        if (px <= maxPixels) return src
        val s = sqrt(maxPixels.toDouble() / px)
        return Bitmap.createScaledBitmap(src, (src.width * s).toInt(), (src.height * s).toInt(), true)
    }

    // ------------------------------------------------------------------ videos

    fun video(context: Context, mp4: File, opt: VideoOptions) {
        val ctx = context.applicationContext
        val name = "VID_${stamp()}" + when {
            opt.night -> "_night"
            opt.underwater -> "_underwater"
            else -> ""
        }
        val processed = opt.night || opt.underwater
        val reencode = opt.compress || processed
        pending.incrementAndGet()
        scope.launch {
            lock.withLock {
                var originalSaved = false
                suspend fun saveOriginal() {
                    if (originalSaved) return
                    val uri = io { MediaStoreSaver.save(ctx, mp4, "$name.mp4", "video/mp4", true, dir) }
                    originalSaved = true
                    _lastSaved.value = uri to "video/mp4"
                }
                try {
                    if (!reencode) {
                        _status.value = "Saving video…" + queueSuffix()
                        saveOriginal()
                        _status.value = "Video saved (${size(ctx, mp4.length())})"
                        return@withLock
                    }

                    val effects = mutableListOf<Effect>()
                    if (opt.underwater) effects += io { Underwater.videoEffect(ctx, Uri.fromFile(mp4)) }
                    if (opt.night) effects += TemporalDenoiseEffect()

                    val out = File(ctx.cacheDir, "${name}_hevc.mp4")
                    try {
                        val settings = VideoCompressor.Settings(
                            // camera footage: keep full resolution and high quality
                            quality = VideoCompressor.Quality.HIGH,
                            maxResolution = VideoCompressor.MaxResolution.ORIGINAL,
                            preferHevc = true,
                            forceSdr = opt.night,   // the denoise history copy needs 8-bit SDR frames
                        )
                        val label = if (processed) "Processing" else "Compressing"
                        val desc = VideoCompressor.compress(ctx, Uri.fromFile(mp4), out, settings, effects) { p ->
                            _status.value = "$label video $p%" + queueSuffix()
                        }
                        when (SaveDecision.video(mp4.length(), out.length(), opt.keepOriginal, processed)) {
                            SaveDecision.Video.ORIGINAL_ONLY -> {
                                saveOriginal()
                                _status.value = "Original was already smaller – kept it"
                            }
                            SaveDecision.Video.BOTH, SaveDecision.Video.COMPRESSED_ONLY -> {
                                if (opt.keepOriginal) saveOriginal()
                                val suffix = if (processed) "" else "_hevc"
                                val uri = io { MediaStoreSaver.save(ctx, out, "$name$suffix.mp4", "video/mp4", true, dir) }
                                _lastSaved.value = uri to "video/mp4"
                                _status.value = "Video: ${size(ctx, mp4.length())} → ${size(ctx, out.length())} ($desc)"
                            }
                        }
                    } finally {
                        out.delete()
                    }
                } catch (e: Throwable) {
                    runCatching { saveOriginal() }
                    _status.value = "Processing failed, kept original: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    mp4.delete()
                    pending.decrementAndGet()
                }
            }
        }
    }

    private fun queueSuffix(): String {
        val n = pending.get() - 1
        return if (n > 0) "  (+$n waiting)" else ""
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
}
