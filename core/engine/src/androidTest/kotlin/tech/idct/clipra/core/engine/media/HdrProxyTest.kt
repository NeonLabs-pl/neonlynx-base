package tech.idct.clipra.core.engine.media

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.VideoStills
import tech.idct.clipra.core.engine.render.hdrSignal
import tech.idct.clipra.core.engine.render.shownSize
import tech.idct.clipra.core.engine.render.videoTrack
import tech.idct.clipra.core.model.Size
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * The proxies of HDR videos (#436, ADR 0009, point 4), drawn by the compositor: a picture at each
 * of the original's own frame times, since person masks and camera motion are made from the proxy
 * and applied to the original by those times, with the sound copied. `HdrVideoTest` holds their
 * colours. `scripts/goldens/hdr_times.py` made the clips.
 */
@RunWith(AndroidJUnit4::class)
class HdrProxyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "hdr-proxy")

    @Before
    fun emptyFolder() {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @Test
    fun unevenFrameTimesAndTheSoundAreTheOriginals() {
        val source = clip("late")
        val proxy = proxy(source)

        // The picture starts after its sound. Android 10's extractor ignores the edit list that
        // says so, in the original and the proxy alike (#437), so the times are fixed from
        // Android 11 on.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ticks = (0 until 90).map { it * 2_994L + 180 * (it * 7 % 5) }
            assertTimes(ticks.map { 400_000 + it * 100 / 9 }, times(proxy))
        }
        assertTimes(times(source), times(proxy))
        assertSameFrames(source, proxy)
        assertEquals(soundSizes(source), soundSizes(proxy))
    }

    /**
     * Cut from 0.5 s without encoding: the 15 frames before the cut have times below 0. The
     * retriever's frame index counts them, so [FrameTimes] lists them; the proxy starts at 0.
     */
    @Test
    fun aVideoCutWithoutEncodingGetsAProxy() {
        // Android 10's extractor ignores the edit list (#437).
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val source = clip("trimmed")
        val listed = FrameTimes.of(context, source.path)
        assertEquals(-500_000L, listed.at(0, -1))
        assertEquals(33_333L, listed.at(16, -1))

        val proxy = proxy(source)

        assertTimes((0 until 75).map { it * 1_000_000L / 30 }, times(proxy))
        assertSameFrames(source, proxy)
    }

    /**
     * The muxer counts in 1/90000 s, and at 23.976 fps few frames are on a whole one: the canvas's
     * last picture is 3 us after the video's last frame.
     */
    @Test
    fun aVideoAtFilmRateKeepsItsLastFrame() {
        val source = clip("film")

        val proxy = proxy(source)

        assertTimes((0 until 70).map { it * 1_001_000_000L / 24_000 }, times(proxy))
        assertSameFrames(source, proxy)
    }

    /**
     * Taken for an SDR video it would keep Media3's darker proxy for good, and taken for a silent
     * one a proxy without its sound. With no proxy, `ProxyWorker` tries again.
     */
    @Test
    fun aVideoThatFailsToOpenOnceGetsNoWrongProxy() {
        val source = clip("late")
        val proxy = File(dir, "proxy.mp4")
        for (failing in 0..4) {
            val opening = context.withOneFailedOpen(source, failing)
            val error = runCatching {
                val uri = Uri.parse("content://videos/late")
                runBlocking { ProxyGenerator.generate(opening, uri, proxy) }
            }.exceptionOrNull()

            assertEquals("open $failing fails: $error", error == null, proxy.exists())
            if (failing == 0) assertNull(error)
            // Not an error of Media3's, which converts no HDR on an emulator: it wasn't asked.
            if (failing == 1) assertTrue("$error", error is IOException)
            if (proxy.exists()) {
                assertSameFrames(source, proxy)
                assertEquals(soundSizes(source), soundSizes(proxy))
                proxy.delete()
            }
        }
    }

    @Test
    fun aPortraitClipComesOutUpright() {
        val proxy = proxy(clip("portrait"))

        val format = MediaSources.videoFormat(context, proxy.path)!!
        assertEquals(Size(180, 320), format.shownSize())
        val picture = VideoStills.draw(context, proxy.path, 0, exact = true, 180, 320)
        val above = grey(picture, 90, 80)
        val below = grey(picture, 90, 240)
        assertTrue("light above: $above, dark below: $below", above > below + 60)
    }

    private fun clip(name: String): File = File(dir, "$name.mp4").also { file ->
        instrumentation.context.assets.open("golden/hdr/$name.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }

    /** The proxy of [source], which is SDR. */
    private fun proxy(source: File): File = File(dir, "proxy-${source.name}").also { proxy ->
        runBlocking { ProxyGenerator.generate(context, Uri.fromFile(source), proxy) }
        assertNull(MediaSources.videoFormat(context, proxy.path)!!.hdrSignal())
    }

    /** When each frame of [file] shows; frames that never do have times below 0. */
    private fun times(file: File): List<Long> = read(file, { videoTrack()!! }) { sampleTime }
        .filter { it >= 0 }.sorted()

    /** The size of each piece of [file]'s sound: the same ones when it was copied. */
    private fun soundSizes(file: File): List<Int> {
        val buffer = ByteBuffer.allocate(1 shl 16)
        return read(file, {
            (0 until trackCount).first {
                getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            }
        }) { readSampleData(buffer, 0) }
    }

    /** What [of] gives for each sample of the track [track] picks, in the file's order. */
    private fun <T> read(
        file: File,
        track: MediaExtractor.() -> Int,
        of: MediaExtractor.() -> T,
    ): List<T> {
        val extractor = MediaSources.open(context, file.path)
        try {
            extractor.selectTrack(extractor.track())
            return buildList {
                while (extractor.sampleTrackIndex >= 0) {
                    add(extractor.of())
                    extractor.advance()
                }
            }
        } finally {
            extractor.release()
        }
    }

    /** A muxer keeps times in ticks of its own, a few microseconds each. */
    private fun assertTimes(expected: List<Long>, actual: List<Long>) {
        assertEquals("frames", expected.size, actual.size)
        val off = expected.zip(actual) { a, b -> abs(a - b) }.max()
        assertTrue("$off us off: $expected, $actual", off <= 20)
    }

    /**
     * The proxy shows the original's frame at each time. Every frame is one grey, far from its
     * neighbours' in the original, so a frame early or late is seen.
     */
    private fun assertSameFrames(source: File, proxy: File) {
        val times = times(source)
        for (i in times.indices.filter { it < 4 || it % 9 == 0 || it >= times.size - 2 }) {
            val (expected, actual) = listOf(source, proxy).map {
                grey(VideoStills.draw(context, it.path, times[i], exact = true, 64, 36), 32, 18)
            }
            val what = "frame $i at ${times[i]} us: grey $expected, in the proxy $actual"
            assertTrue(what, abs(expected - actual) <= 6)
        }
    }

    private fun grey(picture: Bitmap, x: Int, y: Int): Int = Color.green(picture.getPixel(x, y))
}
