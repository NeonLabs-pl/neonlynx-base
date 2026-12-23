package tech.idct.clipra.core.engine.render

import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import tech.idct.clipra.core.model.HdrSignal

/**
 * Copies decoders' frames into textures of the compositor's own, as SDR (ADR 0009). Every video
 * frame Clipra draws goes through here, clips playing forwards and reversed ones alike, so an
 * HDR video is tone-mapped once and everything after works on SDR. The file being decoded says
 * which program draws it ([VideoFrameSource.hdr]), so a copy of an HDR video that is SDR
 * already, as a reversed copy is, is not converted again.
 *
 * Create, use and release it on the GL thread. Each program is compiled at the first frame that
 * needs it.
 */
@OptIn(UnstableApi::class)
internal class VideoFrameDrawer {
    /** The programs by the signal they read; null is SDR. */
    private val programs = HashMap<HdrSignal?, GlProgram>()

    /** Draws the frame [video] shows, upright, over the whole of the focused framebuffer. */
    fun draw(video: VideoFrameSource) {
        val program = programs.getOrPut(video.hdr) {
            GlProgram(
                Shaders.VERTEX,
                video.hdr?.let(Shaders::toneMapped) ?: Shaders.CLIP_EXTERNAL,
            )
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        program.use()
        program.setSamplerTexIdUniform("uTex", video.textureId, 0)
        program.setFloatUniform("uOpacity", 1f)
        program.setBufferAttribute("aPos", FULL_FRAME, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        program.setBufferAttribute("aUnit", FULL_UNIT, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        program.setFloatsUniform("uTexMatrix", video.textureMatrix)
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    fun release() {
        programs.values.forEach { it.delete() }
        programs.clear()
    }

    private companion object {
        val FULL_FRAME: FloatArray = GlUtil.getNormalizedCoordinateBounds()
        val FULL_UNIT: FloatArray = GlUtil.getTextureCoordinateBounds()
    }
}
