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
 * (#441). The times say what is heard, so the decoder is told of neither. What was cut off a
 * late sound has times in the silence ahead of it, and nothing from there is given (#448).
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

    @Test
    @Config(sdk = [34])
    fun nothingComesFromAheadOfALateAndCutSound() {
        assertEquals("late-cut-sound", emptyList<Long>(), pieces("late-cut-sound"))
        // The decoder does give what it is fed.
        assertEquals("untouched", listOf(0L), pieces("untouched"))
    }

    /** Android 10's extractor says 0 where the file says that the sound starts later. */
    @Test
    @Config(sdk = [29])
    fun theFirstPieceOfALateSoundComes() {
        assertEquals(listOf(378_666L), pieces("late-sound"))
    }

    /** The times of the pieces given of the clip [name], whose one sample the extractor gives. */
    private fun pieces(name: String): List<Long> {
        val codec = object : ShadowMediaCodec.CodecConfig.Codec {
            override fun process(input: ByteBuffer, output: ByteBuffer) {
                output.put(input)
            }
        }
        ShadowMediaCodec.addDecoder(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            ShadowMediaCodec.CodecConfig(BUFFER, BUFFER, codec),
        )
        val file = File(folder.root, "$name.mp4")
        javaClass.getResourceAsStream("/$name.mp4")!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val track = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1)
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(file.path), track, ByteArray(8))

        val times = mutableListOf<Long>()
        AudioDecoder.decode(context, file.path) { _, _, _, timeUs -> times += timeUs }
        return times
    }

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
