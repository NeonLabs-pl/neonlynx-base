package tech.idct.clipra.core.engine.media

import android.content.Context
import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.nio.ByteBuffer

/**
 * What an edit list cuts off of a sound reaches the track's format as the encoder's delay and
 * padding, and a decoder takes that much from whatever it is fed first and last, also after a seek
 * (#441). The times say what is heard, so the decoder is told of neither.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29, 34])
class AudioDecoderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun nothingIsCutAfterASeek() = assertDecoderToldOfNoCut(startUs = 1_000_000)

    @Test
    fun nothingIsCutFromTheStart() = assertDecoderToldOfNoCut(startUs = 0)

    private fun assertDecoderToldOfNoCut(startUs: Long) {
        var told: Pair<Int, Int>? = null
        val codec = object : ShadowMediaCodec.CodecConfig.Codec {
            override fun process(input: ByteBuffer, output: ByteBuffer) = Unit

            override fun onConfigured(
                format: MediaFormat,
                surface: Surface?,
                crypto: MediaCrypto?,
                flags: Int,
            ) {
                told = format.getInteger(MediaFormat.KEY_ENCODER_DELAY) to
                    format.getInteger(MediaFormat.KEY_ENCODER_PADDING)
            }
        }
        ShadowMediaCodec.addDecoder(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            ShadowMediaCodec.CodecConfig(BUFFER, BUFFER, codec),
        )
        val file = File(folder.root, "sound.m4a").apply { writeText("no movie") }
        val track = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1)
        track.setInteger(MediaFormat.KEY_ENCODER_DELAY, 24_000)
        track.setInteger(MediaFormat.KEY_ENCODER_PADDING, 43_200)
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(file.path), track, ByteArray(8))

        AudioDecoder.decode(context, file.path, startUs) { _, _, _, _ -> }

        assertEquals("delay and padding", 0 to 0, told)
    }

    private companion object {
        const val BUFFER = 4_096
    }
}
