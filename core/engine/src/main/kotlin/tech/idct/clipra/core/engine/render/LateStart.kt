package tech.idct.clipra.core.engine.render

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import java.nio.ByteBuffer

/**
 * Keeps a video's first picture where it belongs when that is after 0, as in a recording whose
 * sound starts first. Media3 moves it twice: its MP4 muxer moves a whole file so that its first
 * sample is at 0, and Transformer moves the first picture alone to 0 when there is sound.
 */
@OptIn(UnstableApi::class)
internal object LateStart {
    /** An AAC track (mono, 48 kHz) and a silent piece of it. */
    private val SOUND = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setChannelCount(1)
        .setSampleRate(48_000)
        .setInitializationData(listOf(byteArrayOf(0x11, 0x88.toByte())))
        .build()
    private val SILENCE = byteArrayOf(0x01, 0x40, 0x22, 0x80.toByte(), 0xA3.toByte(), 0x5E)

    /**
     * Gives a file without sound one silent sample at 0, so the muxer leaves the pictures where
     * they are. Whoever plays the file leaves its sound out.
     */
    fun hold(muxer: Muxer) {
        val sample = ByteBuffer.wrap(SILENCE)
        val info = BufferInfo(0, sample.remaining(), C.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(muxer.addTrack(SOUND), sample, info)
    }

    /** Muxers of [factory] whose first picture is at [firstUs], in a file with or without [sound]. */
    class Factory(
        private val factory: Muxer.Factory,
        private val firstUs: Long,
        private val sound: Boolean,
    ) : Muxer.Factory by factory {
        override fun create(path: String): Muxer {
            val muxer = factory.create(path)
            if (!sound && firstUs > 0) hold(muxer)
            return FirstPicture(muxer, firstUs)
        }

        // A default method of the Java interface, which `by` leaves out.
        override fun supportsWritingNegativeTimestampsInEditList(): Boolean =
            factory.supportsWritingNegativeTimestampsInEditList()
    }

    private class FirstPicture(private val muxer: Muxer, private val firstUs: Long) :
        Muxer by muxer {
        /** The picture's track until its first sample is written. */
        private var waiting: Int? = null

        override fun addTrack(format: Format): Int = muxer.addTrack(format).also {
            if (MimeTypes.isVideo(format.sampleMimeType)) waiting = it
        }

        override fun writeSampleData(trackId: Int, byteBuffer: ByteBuffer, bufferInfo: BufferInfo) {
            val info = if (trackId == waiting) {
                waiting = null
                BufferInfo(firstUs, bufferInfo.size, bufferInfo.flags)
            } else {
                bufferInfo
            }
            muxer.writeSampleData(trackId, byteBuffer, info)
        }
    }
}
