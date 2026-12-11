package com.abhinav.mediacompressor.effects

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import com.abhinav.mediacompressor.logic.DenoiseMath

/**
 * Night-video denoise on the GPU (Adreno), applied while re-encoding.
 *
 * Motion-adaptive recursive temporal filter: each output pixel is a blend of the new frame and the
 * previous *denoised* frame. Where the pixel barely changed (static scene, sensor noise) the
 * history dominates, averaging away noise across ~4-7 frames; where it changed a lot (motion) the
 * new frame wins, so moving objects don't smear. A gamma lift then brightens shadows.
 * The maths mirrors logic.DenoiseMath, which is unit-tested.
 *
 * Two passes per frame:
 *   1) denoise(current, history) -> output FBO, then copy the output into the history texture
 *   2) lift(history) -> output FBO   (lift is not fed back, so it never compounds)
 */
@OptIn(UnstableApi::class)
class TemporalDenoiseEffect(
    private val strength: Float = 0.8f,   // 0 = off, 0.9 = very strong
    private val lift: Float = 0.8f,       // gamma < 1 brightens
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean) =
        Program(useHdr, strength, lift)

    class Program(
        useHdr: Boolean,
        private val strength: Float,
        private val lift: Float,
    ) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

        private val program: GlProgram = try {
            GlProgram(VERTEX, FRAGMENT).apply {
                setBufferAttribute(
                    "aFramePosition",
                    GlUtil.getNormalizedCoordinateBounds(),
                    GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
                )
            }
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e)
        }

        private var historyTex = 0
        private var width = 0
        private var height = 0
        private var hasHistory = false
        private val highPrecision = useHdr

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            if (inputWidth != width || inputHeight != height) {
                deleteHistory()
                width = inputWidth
                height = inputHeight
                try {
                    historyTex = GlUtil.createTexture(width, height, highPrecision)
                } catch (e: Exception) {
                    throw VideoFrameProcessingException(e)
                }
                hasHistory = false
            }
            return Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                program.use()

                // Pass 1: temporal denoise into the output framebuffer (bound by the caller)
                program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                program.setSamplerTexIdUniform("uPrevSampler", historyTex, 1)
                program.setFloatUniform("uHasPrev", if (hasHistory) 1f else 0f)
                program.setFloatUniform("uStrength", strength)
                program.setFloatUniform("uLift", 1f)
                program.setFloatUniform("uMotionLo", DenoiseMath.MOTION_LO)
                program.setFloatUniform("uMotionHi", DenoiseMath.MOTION_HI)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

                // Keep the denoised (un-lifted) frame as history for the next frame
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, historyTex)
                GLES20.glCopyTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height)
                GlUtil.checkGlError()
                hasHistory = true

                // Pass 2: shadow lift of the denoised frame
                program.setSamplerTexIdUniform("uTexSampler", historyTex, 0)
                program.setSamplerTexIdUniform("uPrevSampler", historyTex, 1)
                program.setFloatUniform("uHasPrev", 0f)
                program.setFloatUniform("uLift", lift)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: Exception) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun flush() {
            super.flush()
            hasHistory = false   // seeking: don't blend with an unrelated frame
        }

        override fun release() {
            super.release()
            try {
                deleteHistory()
                program.delete()
            } catch (e: Exception) {
                throw VideoFrameProcessingException(e)
            }
        }

        private fun deleteHistory() {
            if (historyTex != 0) {
                GlUtil.deleteTexture(historyTex)
                historyTex = 0
            }
        }
    }

    companion object {
        private const val VERTEX = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
              gl_Position = aFramePosition;
              vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        // Mirrors logic.DenoiseMath: historyWeight(), blend(), lift().
        private const val FRAGMENT = """
            precision highp float;
            uniform sampler2D uTexSampler;
            uniform sampler2D uPrevSampler;
            uniform float uHasPrev;
            uniform float uStrength;
            uniform float uLift;
            uniform float uMotionLo;
            uniform float uMotionHi;
            varying vec2 vTexSamplingCoord;
            void main() {
              vec4 cur = texture2D(uTexSampler, vTexSamplingCoord);
              vec4 prev = texture2D(uPrevSampler, vTexSamplingCoord);
              // measure motion in a perceptual (gamma) space; Media3 hands us linear light
              vec3 cp = pow(max(cur.rgb, vec3(0.0)), vec3(0.4545));
              vec3 pp = pow(max(prev.rgb, vec3(0.0)), vec3(0.4545));
              float diff = length(cp - pp);
              float w = uHasPrev * uStrength * (1.0 - smoothstep(uMotionLo, uMotionHi, diff));
              vec3 c = mix(cur.rgb, prev.rgb, w);
              c = pow(clamp(c, 0.0, 1.0), vec3(uLift));
              gl_FragColor = vec4(c, cur.a);
            }
        """
    }
}
