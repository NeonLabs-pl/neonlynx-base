package tech.idct.clipra.core.engine.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import java.io.File
import kotlin.math.abs

/**
 * Stills of media: none for a photo or video that can't be read, and an HDR video's drawn by the
 * compositor (#436, ADR 0009, point 5) at the size and the moment the system's retriever would
 * give. `HdrVideoTest` holds their colours; `scripts/goldens/hdr_times.py` made the clips, each
 * frame one grey, far from its neighbours'.
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val root = File(context.cacheDir, "thumbnails-test").apply {
        deleteRecursively()
        mkdirs()
    }
    private val cache = MediaCache(File(root, "cache"))

    /**
     * A photo deleted from the gallery after it was imported: the screens that start from its
     * picture (Filters, Color's Auto, Transitions, Cutout) get none instead of an exception that
     * would end the app.
     */
    @Test
    fun aMissingPhotoHasNoPicture() = runBlocking {
        val gone = Uri.fromFile(File(root, "gone.jpg"))
        val asset = MediaAsset("gone", gone.toString(), MediaKind.Photo, "gone.jpg")

        assertNull(Thumbnails.decodePhoto(context, gone, 320))
        assertNull(Thumbnails.still(context, asset, cache, 0, 320))
        assertNull(Thumbnails.thumbnail(context, asset, cache))
    }

    /** The picture starts 0.4 s after the sound; before it the compositor draws black. */
    @Test
    fun anHdrVideosStillBeforeItsPictureStartsIsItsFirstPicture() = runBlocking {
        val asset = video("late")
        // Android 10 has the first picture at 0 (#437).
        val firstUs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 400_000L else 0L
        val first = greyAt(asset, firstUs)
        assertTrue("the first frame is grey $first", first > 20)
        assertTrue("the next one too", abs(first - greyAt(asset, firstUs + 40_000)) > 30)

        assertGrey(first, decoded(Thumbnails.thumbnail(context, asset, cache)))
        assertGrey(first, decoded(Thumbnails.filmstripFrame(context, asset, cache, 0)))
        // What the Cutout board asks for at its clip's start.
        assertEquals(first, greyAt(asset, 0))
    }

    /** Cut from 0.5 s without encoding, half-way between two key frames. */
    @Test
    fun aThumbnailOfACutHdrVideoIsAFrameThatShows() = runBlocking {
        val asset = video("trimmed")
        // The key frame before the cut doesn't show: what does at 0, or the next key frame.
        val shown = listOf(greyAt(asset, 0), greyAt(asset, 500_000))
        val thumbnail = grey(decoded(Thumbnails.thumbnail(context, asset, cache)))
        assertTrue("grey $thumbnail, not of $shown", shown.any { abs(it - thumbnail) <= 3 })
    }

    /** The sizes `MediaMetadataRetriever` gives: the picture fitted into what was asked for. */
    @Test
    fun anHdrVideosStillsAreAsLargeAsAnSdrOnes() = runBlocking {
        val lying = video("late")
        assertEquals(320 to 180, size(decoded(Thumbnails.thumbnail(context, lying, cache))))
        val tile = decoded(Thumbnails.filmstripFrame(context, lying, cache, 1))
        assertEquals(170 to 96, size(tile))

        val portrait = video("portrait")
        assertEquals(180 to 320, size(decoded(Thumbnails.thumbnail(context, portrait, cache))))
        val narrow = decoded(Thumbnails.filmstripFrame(context, portrait, cache, 0))
        assertEquals(54 to 96, size(narrow))
        val above = Color.green(narrow.getPixel(27, 24))
        val below = Color.green(narrow.getPixel(27, 72))
        assertTrue("light above: $above, dark below: $below", above > below + 60)
    }

    /** A clip's filmstrip asks for all its tiles at once, more than a phone has decoders. */
    @Test
    fun everyTileOfAnHdrVideoIsMadeWhenAllAreAskedForAtOnce() = runBlocking {
        val asset = video("late")
        val tiles = (0 until 40).map {
            async(Dispatchers.IO) { Thumbnails.filmstripFrame(context, asset, cache, it) }
        }.awaitAll()
        assertEquals(emptyList<Int>(), tiles.indices.filter { tiles[it] == null })
    }

    /** Whatever the decoder or the compositor throws: an import would fail on it. */
    @Test
    fun anHdrVideoNoDecoderTakesHasNoPicture() = runBlocking {
        val asset = video("broken", "late")
        val file = File(Uri.parse(asset.uri).path!!)
        // The container still says HLG.
        file.writeBytes(withoutCodecSettings(file.readBytes()))

        assertNull(Thumbnails.thumbnail(context, asset, cache))
        assertNull(Thumbnails.filmstripFrame(context, asset, cache, 0))
        assertNull(Thumbnails.still(context, asset, cache, 0, 64, exact = true))
        // The next still has its turn.
        assertNotNull(Thumbnails.thumbnail(context, video("late"), cache))
    }

    /** Taken for an SDR video, it would keep the retriever's flat picture for good. */
    @Test
    fun anHdrVideoThatFailsToOpenOnceGetsNoWrongPicture() = runBlocking {
        val whole = video("late")
        val file = File(Uri.parse(whole.uri).path!!)
        val asset = whole.copy(id = "once", uri = "content://videos/late")

        val opening = context.withOneFailedOpen(file, failing = 1)
        assertNull(Thumbnails.thumbnail(opening, asset, cache))

        // It opens from now on.
        val expected = grey(decoded(Thumbnails.thumbnail(context, whole, cache)))
        assertGrey(expected, decoded(Thumbnails.thumbnail(opening, asset, cache)))
    }

    /** The H.264 file [bytes] with its parameter sets (in `avcC`) overwritten. */
    private fun withoutCodecSettings(bytes: ByteArray): ByteArray {
        val box = "avcC".toByteArray()
        val at = (0..bytes.size - box.size).first { i ->
            box.indices.all { bytes[i + it] == box[it] }
        }
        val settings = at + box.size + 8
        return bytes.copyOf().apply { fill(0x55, settings, settings + 16) }
    }

    /** The clip [clip] as a video with the id [name]. */
    private fun video(name: String, clip: String = name): MediaAsset {
        val file = File(root, "$name.mp4")
        instrumentation.context.assets.open("golden/hdr/$clip.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return MediaInspector.inspect(context, Uri.fromFile(file)).copy(id = name)
    }

    /** The grey of [asset]'s frame at [timeUs], as the Cutout board reads it. */
    private suspend fun greyAt(asset: MediaAsset, timeUs: Long): Int =
        grey(Thumbnails.still(context, asset, cache, timeUs, 64, exact = true)!!)

    private fun assertGrey(expected: Int, picture: Bitmap) =
        assertEquals(expected.toDouble(), grey(picture).toDouble(), 3.0)

    private fun grey(picture: Bitmap): Int =
        Color.green(picture.getPixel(picture.width / 2, picture.height / 2))

    private fun decoded(file: File?): Bitmap = BitmapFactory.decodeFile(file!!.path)

    private fun size(picture: Bitmap): Pair<Int, Int> = picture.width to picture.height
}
