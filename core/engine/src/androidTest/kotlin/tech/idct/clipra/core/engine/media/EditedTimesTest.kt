package tech.idct.clipra.core.engine.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tech.idct.clipra.core.engine.export.ExportRenderer
import tech.idct.clipra.core.engine.render.PauseGate
import tech.idct.clipra.core.engine.render.StillRenderer
import tech.idct.clipra.core.engine.render.VideoStills
import tech.idct.clipra.core.engine.render.videoTimeline
import tech.idct.clipra.core.model.AspectRatio
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.HdrSignal
import tech.idct.clipra.core.model.HdrTransfer
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.Size
import tech.idct.clipra.core.model.Speed
import tech.idct.clipra.core.model.ToneMapping
import tech.idct.clipra.core.model.export.ExportSettings
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Videos whose container says that a track starts earlier or later than its samples (#437): cut
 * without encoding, or with one track starting after the other. Android 10's extractor ignores
 * that, so every time here is a fixed one, worked out from how `scripts/goldens/hdr_times.py` made
 * the clips, and none is what the platform says. Frame N has a grey of its own, far from its
 * neighbours', and a beep starts with frame 45.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class EditedTimesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "edited-times")
    private val cache = MediaCache(File(dir, "cache"))

    /**
     * A clip, when its first frame is, how long it plays, when its beep starts, and from when its
     * picture shows.
     */
    private class Edited(
        val asset: String,
        val firstUs: Long,
        val lengthUs: Long,
        val hdr: Boolean = false,
        val beepUs: Long = firstUs + 1_500_000,
        val fromUs: Long = 0,
    ) {
        val name = asset.substringAfterLast('/')

        fun frameUs(index: Int): Long = firstUs + index * 1_000_000L / 30

        /** The frame that shows at [timeUs]; null before the first, and before [fromUs]. */
        fun frameAt(timeUs: Long): Int? = (0 until FRAMES)
            .lastOrNull { frameUs(it) <= timeUs + ROUNDING_US }
            .takeIf { timeUs + ROUNDING_US >= fromUs }
    }

    private val untouched = Edited("golden/edits/untouched", 0, 3_000_000)
    private val cut = Edited("golden/edits/cut", -500_000, 2_500_000)
    private val cutBehindKey = Edited("golden/edits/cut-behind-key", -1_200_000, 1_800_000)
    private val lateSound = Edited("golden/edits/late-sound", 0, 3_000_000)
    private val cutBothEnds = Edited("golden/edits/cut-both-ends", -500_000, 1_600_000)

    /** Its sound is late and has its start cut off, so the beep isn't with frame 45. */
    private val lateCutSound =
        Edited("golden/edits/late-cut-sound", 0, 3_000_000, beepUs = 1_400_000)

    /** Its picture is late and has its start cut off: frames 0 to 14 never show (#450). */
    private val lateCutPicture = Edited(
        "golden/edits/late-cut-picture",
        200_000,
        3_200_000,
        beepUs = 1_500_000,
        fromUs = 700_000,
    )

    /** Its picture is only late, nothing is cut off it (#452). */
    private val lateSdrPicture = Edited(
        "golden/edits/late-picture",
        400_000,
        3_400_000,
        beepUs = 1_500_000,
        fromUs = 400_000,
    )

    /** That one without its sound, so without a beep. */
    private val silentLatePicture =
        Edited("golden/edits/late-picture-silent", 400_000, 3_400_000, fromUs = 400_000)

    /** Its sound is late too, so nothing in the file starts at 0 (#452). */
    private val lateBoth = Edited(
        "golden/edits/late-both",
        400_000,
        3_400_000,
        beepUs = 1_800_000,
        fromUs = 400_000,
    )

    /** [lateCutPicture] with its sound late too. */
    private val lateCutBoth = Edited(
        "golden/edits/late-cut-both",
        200_000,
        3_300_000,
        beepUs = 1_800_000,
        fromUs = 700_000,
    )

    /**
     * Cut without encoding at a key frame that shows after frames 28 and 29, which come behind it
     * in the file. Its edit lists cut those two off (#452). It has no sound.
     */
    private val leadingCut =
        Edited("golden/edits/leading-cut", -900_000, 2_100_000, fromUs = 100_000)

    /** That cut without edit lists, so frames 28 and 29 show. */
    private val leading = Edited("golden/edits/leading", -900_000, 2_100_000, fromUs = 33_333)

    private val withBeep = listOf(
        untouched,
        cut,
        cutBehindKey,
        lateSound,
        cutBothEnds,
        lateCutSound,
        lateCutPicture,
        lateSdrPicture,
    )

    /** Its frames are up to 8 ms off an even 30 a second: [uneven]. It has no beep. */
    private val latePicture = Edited("golden/hdr/late", 400_000, 3_400_000, hdr = true)

    @Before
    fun emptyFolder() {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    @Test
    fun everyFrameIsListedAtTheTimeTheFileSays() {
        val expected = withBeep.associateWith { clip -> List(FRAMES, clip::frameUs) } +
            (latePicture to List(FRAMES, ::uneven))
        for ((clip, times) in expected) {
            val listed = FrameTimes.of(context, file(clip).path)
            val off = times.indices.maxOf { abs(listed.at(it, Long.MAX_VALUE / 2) - times[it]) }
            assertTrue("${clip.name}: up to $off us off", off <= ROUNDING_US)
            assertEquals("${clip.name} has more frames", -1, listed.at(FRAMES, -1))
        }
    }

    /** The preview of a clip without a proxy, and the export. */
    @Test
    fun theCompositorDrawsTheFrameThatBelongsThere() {
        for (clip in withBeep + latePicture) {
            // 1.0 and 1.2 s are just after a key frame's place in the late picture's file.
            for (timeUs in listOf(0L, 300_000L, 1_000_000L, 1_200_000L, 1_700_000L)) {
                assertFrame(clip, timeUs, drawn(file(clip), timeUs))
            }
        }
    }

    /**
     * Back to front, down to the cut: the group of pictures it lies in starts at a key frame below
     * 0. Picture k of the export is k / 30 s before the clip's end, on the edge of two frames.
     * Ahead of a late picture's start, its first frame holds.
     */
    @Test
    fun aReversedClipShowsEveryFrameDownToTheCut() = runBlocking {
        for (clip in listOf(untouched, cut, cutBehindKey, lateCutPicture)) {
            val export = export(clip, Speed(reverse = true))
            val greys = greys(export).also { export.delete() }
            val first = clip.frameAt(clip.fromUs)!!
            assertEquals(clip.name, (clip.lengthUs * 30 / 1_000_000).toInt(), greys.size)
            val wrong = greys.indices.filter { k ->
                val either = listOf(FRAMES - k, FRAMES - k - 1).map {
                    it.coerceIn(first, FRAMES - 1)
                }
                either.none { abs(shown(it) - greys[k]) <= 8 }
            }
            assertEquals("${clip.name}: $greys", emptyList<Int>(), wrong)
        }
    }

    @Test
    fun aStillIsTheFrameThatBelongsThere() = runBlocking {
        for (clip in withBeep) {
            val asset = inspect(clip)
            for (timeUs in listOf(0L, 300_000L, 1_200_000L)) {
                val picture = Thumbnails.still(context, asset, cache, timeUs, 64, exact = true)
                // A still is never black: ahead of a late picture it is the first that shows.
                assertFrame(clip, maxOf(timeUs, clip.fromUs), picture!!)
            }
        }
    }

    @Test
    fun anImportedVideoIsAsLongAsItPlays() {
        for (clip in withBeep + latePicture) {
            assertEquals(clip.name, clip.lengthUs, inspect(clip).durationUs)
        }
    }

    /** What the waveform, captions, voice cleanup and the reversed sound are made from. */
    @Test
    fun theSoundIsReadAtTheTimesTheFileSays() {
        for (clip in withBeep) {
            assertBeep(clip.name, clip.beepUs, beep(file(clip).path))
        }
        // The first whole piece of AAC (21 ms) that is heard: none of an untouched video is lost.
        val first = mapOf(
            untouched to 0,
            cut to 12_000,
            cutBehindKey to 16_000,
            lateSound to 378_666,
            cutBothEnds to 12_000,
            lateCutSound to 412_000,
            lateCutPicture to 0,
            lateSdrPicture to 0,
        )
        for ((clip, expectedUs) in first) {
            var firstUs = Long.MAX_VALUE
            AudioDecoder.decode(context, file(clip).path) { _, _, _, timeUs ->
                firstUs = minOf(firstUs, timeUs)
            }
            assertEquals(clip.name, expectedUs.toDouble(), firstUs.toDouble(), 1.0)
        }
    }

    @Test
    fun aStretchOfTheSoundIsReadFromWithinIt() {
        for (clip in withBeep) {
            val path = file(clip).path
            val fromUs = clip.beepUs - 150_000
            var firstUs = Long.MAX_VALUE
            var lastUs = Long.MIN_VALUE
            AudioDecoder.decode(context, path, fromUs, clip.beepUs + 200_000) { _, _, _, timeUs ->
                firstUs = minOf(firstUs, timeUs)
                lastUs = maxOf(lastUs, timeUs)
            }
            // A piece of AAC lasts 21 ms.
            assertTrue("${clip.name} from $firstUs", firstUs - fromUs in 0..64_000)
            assertTrue("${clip.name} to $lastUs", clip.beepUs + 200_000 - lastUs in 0..64_000)
            assertBeep(clip.name, clip.beepUs, beep(path, fromUs))
            assertEquals(clip.name, null, beep(path, 0, clip.beepUs - 100_000))
        }
    }

    /** What was cut off a late sound has times in that silence, which the file doesn't mean. */
    @Test
    fun nothingIsReadFromTheSilenceAheadOfALateSound() {
        for ((clip, expectedUs) in mapOf(lateSound to 378_666, lateCutSound to 412_000)) {
            val path = file(clip).path
            assertEquals(clip.name, emptyList<Long>(), pieces(path, 100_000, 300_000))
            val firstUs = pieces(path, 100_000).min()
            assertEquals(clip.name, expectedUs.toDouble(), firstUs.toDouble(), 1.0)
        }
    }

    /** Below Android 12 clips play this copy, lined up with the media from its start (#268). */
    @Test
    fun theDecodedSoundStartsWithItsMedia() {
        assumeTrue("Android 12 and later play the compressed sound", DecodedSounds.NEEDED)
        for (clip in withBeep) {
            val asset = inspect(clip)
            assertTrue(DecodedSounds(context, cache).prepare(asset))
            assertBeep(clip.name, clip.beepUs, beep(cache.decodedSound(asset.id).path))
        }
    }

    @Test
    fun aReversedSoundEndsWithItsMedia() {
        for (clip in withBeep) {
            val asset = inspect(clip)
            val project = project(asset, Speed(reverse = true))
            val sounds = ReversedSounds(context, cache)
            assertTrue(sounds.prepare(project, project.layers.single().clips.single()))
            val file = cache.reversedSound(asset.id, 0, asset.durationUs)
            // It lasts half a second, and its end comes first.
            assertBeep(clip.name, clip.lengthUs - clip.beepUs - 500_000, beep(file.path))
        }
    }

    /**
     * An untouched video's sound comes out a little after its picture, on Android 10 more than
     * later: what counts is that an edit list adds nothing to it.
     */
    @Test
    fun anExportHasPictureAndSoundTogether() = runBlocking {
        val apart = withBeep.associateWith { clip ->
            val export = export(clip)
            val greys = greys(export)
            val times = FrameTimes.of(context, export.path)
            val wrong = greys.indices.filter { i ->
                // Black where the file shows no picture.
                val wanted = clip.frameAt(times.at(i, -1))?.let { shown(it) } ?: 0
                abs(greys[i] - wanted) > 8
            }
            assertEquals("${clip.name}: $greys", emptyList<Int>(), wrong)
            // So the picture the beep belongs to is where it should be.
            (beep(export.path)!! - clip.beepUs).also { export.delete() }
        }
        for ((clip, gapUs) in apart) {
            val own = apart.getValue(untouched)
            assertTrue("${clip.name}: $gapUs us apart, not $own", abs(gapUs - own) <= FRAME_US)
        }
    }

    /**
     * Each frame at its time, black before the first one. Media3 would keep what was cut off, in
     * the empty edit, so the compositor draws that proxy (#450). It leaves a picture that is only
     * late to Media3, where it has to stay in its place too (#452).
     */
    @Test
    fun theProxyShowsEachFrameAtItsTimeAndNothingThatWasCutOff() = runBlocking {
        val silent = listOf(silentLatePicture, leadingCut, leading)
        for (clip in listOf(untouched, lateSdrPicture, lateCutPicture) + silent) {
            val proxy = proxy(clip)

            assertFrameTimes(clip, proxy)
            for (timeUs in listOf(0L, 300_000L, 680_000L, 700_000L, 1_000_000L, 1_700_000L)) {
                assertFrame(clip, timeUs, drawn(proxy, timeUs))
            }
            if (clip !in silent) assertBeep(clip.name, clip.beepUs, beep(proxy.path))
        }
    }

    /**
     * Where the sound is late too, the first picture of the proxy goes to 0, as without it the
     * whole file would. Everything else stays in its place, drawn by either (#452).
     */
    @Test
    fun theProxyOfAVideoWithALateSoundTooIsNotEarly() = runBlocking {
        for (clip in listOf(lateBoth, lateCutBoth)) {
            val proxy = proxy(clip)

            assertFrameTimes(clip, proxy, skip = 1)
            assertBeep(clip.name, clip.beepUs, beep(proxy.path))
        }
    }

    /** How the stills of HDR videos are drawn: never of the time ahead of the picture (#450). */
    @Test
    fun aStillDrawnAheadOfALatePictureShowsAFrame() {
        val path = file(lateCutPicture).path
        fun still(exact: Boolean) =
            VideoStills.draw(context, path, 0, exact, SIZE.width, SIZE.height)
        assertFrame(lateCutPicture, lateCutPicture.fromUs, still(exact = true))
        // Not exact, it is the nearest key frame's: the first that shows, or, as Android 17's
        // extractor seeks, the next key frame's, at 1.2 s.
        val either = listOf(15, 30).map { shown(it) }
        val grey = grey(still(exact = false))
        assertTrue("grey $grey, not one of $either", either.any { abs(it - grey) <= 6 })
    }

    /** Frame times kept from a failed open would put the masks made then in the wrong places. */
    @Test
    fun aLinkIsReadLikeAFileAndThrowsWhenItCannotBeOpened() {
        val link = "content://videos/cut"
        // Android 10 reads the edit list from the link as well.
        val opens = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) 2 else 1
        for (failing in 1..opens) {
            val opening = context.withOneFailedOpen(file(cut), failing)
            assertThrows(IOException::class.java) { FrameTimes.of(opening, link) }
            assertEquals(-500_000.0, FrameTimes.of(opening, link).at(0, 0).toDouble(), 1.0)
            assertBeep(link, cut.beepUs, beep(link, context = opening))
        }
    }

    private fun file(clip: Edited): File = File(dir, "${clip.name}.mp4").also { file ->
        if (file.exists()) return@also
        instrumentation.context.assets.open("${clip.asset}.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
    }

    /** The compositor's picture of [video] at [timeUs]. */
    private fun drawn(video: File, timeUs: Long): Bitmap = StillRenderer.renderOnce(
        context,
        videoTimeline(video.path, SIZE, timeUs + 1, frameRate = 120),
        timeUs,
    )

    private suspend fun proxy(clip: Edited): File = File(dir, "proxy-${clip.name}.mp4").also {
        ProxyGenerator.generate(context, Uri.fromFile(file(clip)), it)
    }

    /**
     * [proxy] has the frames of [clip] that show, each at its time but for the first [skip], and
     * no others.
     */
    private fun assertFrameTimes(clip: Edited, proxy: File, skip: Int = 0) {
        val listed = FrameTimes.of(context, proxy.path)
        val first = clip.frameAt(clip.fromUs)!!
        val times = List(FRAMES - first) { listed.at(it, -1) }
        // A muxer keeps times in ticks of its own: a few microseconds each, and 100 for a
        // track's start.
        val off = (skip until times.size).maxOf { abs(times[it] - clip.frameUs(first + it)) }
        assertTrue("${clip.name}: $off us off: $times", off <= 100)
        assertEquals("${clip.name} has more frames", -1, listed.at(times.size, -1))
    }

    private fun inspect(clip: Edited): MediaAsset =
        MediaInspector.inspect(context, Uri.fromFile(file(clip)))

    /** The whole of [asset] on the timeline, as an import puts it there. */
    private fun project(asset: MediaAsset, speed: Speed = Speed()): Project {
        val ref = MediaRef(asset.id, 0, asset.durationUs)
        val clip = Clip("clip", ClipType.Video, 0, asset.durationUs, ref, speed = speed)
        return Project(
            id = "edited",
            name = "Edited",
            format = Format(ratio = AspectRatio.Landscape16x9),
            media = listOf(asset),
            layers = listOf(Layer("L1", clips = listOf(clip))),
        )
    }

    private suspend fun export(clip: Edited, speed: Speed = Speed()): File {
        val settings = ExportSettings(resolution = Resolution.HD)
        return ExportRenderer(context, MediaCache(File(dir, "cache-${clip.name}")))
            .render(project(inspect(clip), speed), settings, PauseGate()) {}.file
    }

    /** When `hdr_times.py` puts frame [index] of the late picture: `UNEVEN`, in 1/90000 s. */
    private fun uneven(index: Int): Long =
        400_000 + (index * 2_994L + 180 * (index * 7 % 5)) * 1_000_000 / 90_000

    /** [picture] is [clip]'s frame at [timeUs], or black before the first one. */
    private fun assertFrame(clip: Edited, timeUs: Long, picture: Bitmap) {
        val grey = grey(picture)
        val index = if (clip === latePicture) {
            (0 until FRAMES).lastOrNull { uneven(it) <= timeUs + EARLY_US }
        } else {
            clip.frameAt(timeUs)
        }
        val wanted = index?.let { shown(it, clip.hdr) } ?: 0
        val what = "${clip.name} at $timeUs us: grey $grey, frame $index is $wanted"
        assertTrue(what, abs(wanted - grey) <= 6)
    }

    private fun grey(picture: Bitmap): Int =
        Color.green(picture.getPixel(picture.width / 2, picture.height / 2))

    /** The grey frame [index] shows as: `GREYS` in `hdr_times.py`, from its luma. */
    private fun shown(index: Int, hdr: Boolean = false): Int {
        val signal = (60 + index * 53 % 140 - 16) / 219f
        val shown = if (hdr) {
            ToneMapping.toSdr(FloatArray(3) { signal }, HdrSignal(HdrTransfer.Hlg))[1]
        } else {
            signal
        }
        return (shown * 255).roundToInt()
    }

    /** The grey of each frame of [video]. */
    private fun greys(video: File): List<Int> = MediaMetadataRetriever().use { retriever ->
        retriever.setDataSource(video.path)
        val count = retriever
            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toInt()
        (0 until count step 10).flatMap { from ->
            retriever.getFramesAtIndex(from, minOf(10, count - from)).map(::grey)
        }
    }

    /** The times of the pieces [AudioDecoder] gives of [source] from [fromUs] to [toUs]. */
    private fun pieces(source: String, fromUs: Long, toUs: Long = Long.MAX_VALUE): List<Long> {
        val times = mutableListOf<Long>()
        AudioDecoder.decode(context, source, fromUs, toUs) { _, _, _, timeUs -> times += timeUs }
        return times
    }

    /** When the beep starts in [source], as [AudioDecoder] reads it; null when there is none. */
    private fun beep(
        source: String,
        fromUs: Long = 0,
        toUs: Long = Long.MAX_VALUE,
        context: Context = this.context,
    ): Long? {
        var foundUs: Long? = null
        AudioDecoder.decode(context, source, fromUs, toUs) { samples, count, format, timeUs ->
            if (foundUs != null) return@decode
            val loud = (0 until count).firstOrNull { abs(samples[it].toInt()) > LOUD }
                ?: return@decode
            foundUs = timeUs + loud / format.channels * 1_000_000L / format.sampleRate
        }
        return foundUs
    }

    /** The encoder and the decoder smear it by less than a piece of AAC either way. */
    private fun assertBeep(what: String, expectedUs: Long, actualUs: Long?) {
        assertTrue("$what: $actualUs, not $expectedUs", abs(actualUs!! - expectedUs) <= 30_000)
    }

    private companion object {
        const val FRAMES = 90
        const val FRAME_US = 33_333L
        const val LOUD = 3_000

        /** A frame's time is rounded down to a whole microsecond more than once. */
        const val ROUNDING_US = 2L

        /** The compositor shows a frame up to half a canvas picture early, here at 120 a second. */
        const val EARLY_US = 4_166L
        val SIZE = Size(64, 36)
    }
}
