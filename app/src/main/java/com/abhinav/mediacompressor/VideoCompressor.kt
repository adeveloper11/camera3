package com.abhinav.mediacompressor

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.abhinav.mediacompressor.logic.VideoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Re-encodes video with the phone's hardware encoder via Media3 Transformer.
 *  - H.265/HEVC when the device has an HEVC encoder, otherwise H.264. Output is .mp4.
 *  - Bitrate from resolution x frame-rate (VideoMath), never above 80% of the source.
 *  - Optional downscale (short side <= 1080 / 720).
 *  - Optional GPU effects applied during the same pass (night denoise, underwater colour).
 *  - HDR clips are tone-mapped to SDR if the HDR encode fails, or when [Settings.forceSdr].
 */
@OptIn(UnstableApi::class)
object VideoCompressor {

    enum class Quality(val label: String, val factor: Float) {
        HIGH("High quality", 1.5f),
        BALANCED("Balanced", 1.0f),
        SMALL("Smallest file", 0.6f),
    }

    enum class MaxResolution(val label: String, val shortSide: Int?) {
        ORIGINAL("Keep resolution", null),
        P1080("Max 1080p", 1080),
        P720("Max 720p", 720),
    }

    data class Settings(
        val quality: Quality = Quality.BALANCED,
        val maxResolution: MaxResolution = MaxResolution.P1080,
        val preferHevc: Boolean = true,
        /** Tone-map HDR to SDR up front (needed by effects that read back frames). */
        val forceSdr: Boolean = false,
    )

    private data class SourceInfo(
        val width: Int, val height: Int, val rotation: Int,
        val fps: Float, val bitrate: Int?,
    )

    val hevcEncoderAvailable: Boolean by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, true) }
        }
    }

    /**
     * Must be called from the main thread (Transformer needs a Looper). [onProgress]: 0..100.
     * [effects] are applied in order, after any downscale.
     */
    suspend fun compress(
        context: Context,
        source: Uri,
        outFile: File,
        settings: Settings,
        effects: List<Effect> = emptyList(),
        onProgress: (Int) -> Unit,
    ): String {
        val info = withContext(Dispatchers.IO) { readSourceInfo(context, source) }
        val useHevc = settings.preferHevc && hevcEncoderAvailable
        val firstMime = if (useHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264

        return try {
            export(context, source, outFile, info, settings, effects, firstMime, settings.forceSdr, onProgress)
        } catch (first: ExportException) {
            // Typical causes: HDR clip the encoder can't keep, or a flaky HEVC encoder.
            outFile.delete()
            export(context, source, outFile, info, settings, effects, MimeTypes.VIDEO_H264, toneMap = true, onProgress)
        }
    }

    private suspend fun export(
        context: Context,
        source: Uri,
        outFile: File,
        info: SourceInfo,
        settings: Settings,
        effects: List<Effect>,
        videoMime: String,
        toneMap: Boolean,
        onProgress: (Int) -> Unit,
    ): String = coroutineScope {
        var (w, h) = VideoMath.displaySize(info.width, info.height, info.rotation)

        val videoEffects = mutableListOf<Effect>()
        VideoMath.scaledSize(w, h, settings.maxResolution.shortSide)?.let { (sw, sh) ->
            w = sw; h = sh
            videoEffects += Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT)
        }
        videoEffects += effects

        val bitrate = VideoMath.targetBitrate(
            w, h, info.fps, settings.quality.factor,
            hevc = videoMime == MimeTypes.VIDEO_H265, sourceBitrate = info.bitrate,
        )

        val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .setEnableFallback(true)
            .build()

        val edited = EditedMediaItem.Builder(MediaItem.fromUri(source))
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val compositionBuilder = Composition.Builder(listOf(EditedMediaItemSequence(listOf(edited))))
        if (toneMap) {
            compositionBuilder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }
        val composition = compositionBuilder.build()

        var transformer: Transformer? = null
        val poller = launch {
            val holder = ProgressHolder()
            while (true) {
                delay(300)
                val t = transformer ?: continue
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress)
                }
            }
        }

        try {
            suspendCancellableCoroutine { cont ->
                val t = Transformer.Builder(context.applicationContext)
                    .setVideoMimeType(videoMime)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(describe(videoMime, w, h, bitrate))
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (cont.isActive) cont.resumeWithException(exportException)
                        }
                    })
                    .build()
                transformer = t
                cont.invokeOnCancellation { t.cancel() }
                t.start(composition, outFile.absolutePath)
            }
        } finally {
            poller.cancel()
        }
    }

    private fun describe(mime: String, w: Int, h: Int, bitrate: Int): String {
        val codec = if (mime == MimeTypes.VIDEO_H265) "HEVC" else "H.264"
        return "$codec ${w}x$h @ ${"%.1f".format(bitrate / 1_000_000f)} Mbps"
    }

    private fun readSourceInfo(context: Context, uri: Uri): SourceInfo {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull()
            val fps = VideoMath.frameRate(
                captureFps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull(),
                frameCount = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT),
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(),
            )
            return SourceInfo(
                width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: 1920,
                height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: 1080,
                rotation = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0,
                fps = fps,
                bitrate = int(MediaMetadataRetriever.METADATA_KEY_BITRATE),
            )
        } finally {
            r.release()
        }
    }
}
