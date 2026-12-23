package tech.idct.clipra.core.engine.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tech.idct.clipra.core.engine.export.ExportRenderer
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.MediaInspector
import tech.idct.clipra.core.engine.media.ProjectMediaResolver
import tech.idct.clipra.core.engine.media.ProxyGenerator
import tech.idct.clipra.core.engine.media.ReversedVideos
import tech.idct.clipra.core.engine.media.Thumbnails
import tech.idct.clipra.core.model.AspectRatio
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Fit
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.HdrSignal
import tech.idct.clipra.core.model.HdrTransfer
import tech.idct.clipra.core.model.Keyframed
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.Speed
import tech.idct.clipra.core.model.ToneMapping
import tech.idct.clipra.core.model.Transform
import tech.idct.clipra.core.model.export.ExportSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs

/**
 * HDR videos (#429, ADR 0009) as the compositor draws them: clipra-desktop's HLG and PQ test
 * cards, 40 patches of colour and a grey ramp, as 8-bit H.264 with their HDR tags.
 * `scripts/goldens/hdr_cards.py` made `golden/hdr` and says how to make it again.
 *
 * An emulator turns every video into RGB with BT.601's matrix, whatever its tags say, and rounds
 * it to 8 bits, which HLG and PQ stretch several times over in the highlights. So nothing here is
 * held to a fixed picture. The signal is read from the device instead: the card's frame drawn
 * with the plain program and put through [ToneMapping] is what every path has to show, in every
 * colour. A video Clipra encoded goes through the wrong matrix once more, so there only the greys
 * and the ramp have to match.
 *
 * Emulators can't show the precision the program needs: they draw `mediump` as `highp`
 * (`HdrFormatTest` holds it).
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class HdrVideoTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "hdr-video")
    private val callbackThread = HandlerThread("hdr-video").apply { start() }
    private val handler = Handler(callbackThread.looper)

    /** One of the cards: its clip, BT.2020 with [transfer]. */
    private class Card(val transfer: HdrTransfer, val clip: File)

    private lateinit var cards: List<Card>

    @Before
    fun copyCards() {
        dir.deleteRecursively()
        dir.mkdirs()
        cards = listOf(HdrTransfer.Hlg to "hlg", HdrTransfer.Pq to "pq").map { (transfer, name) ->
            val clip = File(dir, "$name.mp4")
            instrumentation.context.assets.open("golden/hdr/$name.mp4").use { input ->
                clip.outputStream().use { input.copyTo(it) }
            }
            Card(transfer, clip)
        }
    }

    @After
    fun stopThread() {
        callbackThread.quitSafely()
    }

    @Test
    fun theProgramsDrawWhatToneMappingSays() {
        for (card in cards) {
            withVideo(card.clip) { video ->
                val hdr = HdrSignal(card.transfer, bt2020 = true)
                assertEquals(hdr, video.hdr)
                val plain = drawn { drawWith(Shaders.CLIP_EXTERNAL, video) }
                val drawer = VideoFrameDrawer()
                val drawnHdr = drawn { drawer.draw(video) }
                drawer.release()
                assertToneMapped("${card.transfer}, drawn", plain, hdr, drawnHdr)
                // The cards are BT.2020's; the same signal in a file that names BT.709.
                val own = HdrSignal(card.transfer, bt2020 = false)
                val drawnOwn = drawn { drawWith(Shaders.toneMapped(own), video) }
                assertToneMapped("${card.transfer} in BT.709, drawn", plain, own, drawnOwn)
            }
        }
    }

    @Test
    fun aStillIsToneMappedForwardsAndReversed() {
        for (card in cards) {
            val plain = plainFrame(card.clip)
            for (reverse in listOf(false, true)) {
                val clip = RenderClip(
                    "hdr",
                    0,
                    DURATION_US,
                    RenderSource.Video(card.clip.path, 0, DURATION_US, hasAudio = false),
                    speed = Speed(reverse = reverse),
                    sourceSpanUs = DURATION_US,
                )
                val timeline = RenderTimeline(
                    width = WIDTH,
                    height = HEIGHT,
                    frameRate = 30,
                    durationUs = DURATION_US,
                    background = Color.BLACK,
                    layers = listOf(RenderLayer(clips = listOf(clip))),
                )
                val still = Offscreen.render(context, timeline, DURATION_US / 2)
                val what = "${card.transfer}, a still ${if (reverse) "reversed" else "forwards"}"
                assertToneMapped(what, plain, HdrSignal(card.transfer), still)
            }
        }
    }

    /** The copy the preview plays of a reversed clip is SDR: converted once, not again. */
    @Test
    fun thePreviewsCopyOfAReversedClipIsConvertedOnce() {
        val cache = MediaCache(File(dir, "cache"))
        for (card in cards) {
            val project = project(card, reversed = listOf(true))
            val clip = project.layers.single().clips.single()
            assertTrue(ReversedVideos(context, cache).prepare(project, clip))
            val resolver = ProjectMediaResolver(context, cache, forExport = false, maxImageSide = 1)
            val timeline = ProjectRender.timeline(project, resolver, WIDTH, HEIGHT)
            val copy = File(timeline.layers.single().clips.single().reversedVideoPath!!)
            withVideo(copy) { assertNull(it.hdr) }
            val shown = Offscreen.render(context, timeline, DURATION_US / 2)
            val what = "${card.transfer}, the reversed copy"
            val hdr = HdrSignal(card.transfer)
            assertToneMapped(what, plainFrame(card.clip), hdr, shown, WHOLE, ENCODED_SPOTS, ENCODED)
        }
    }

    @Test
    fun theExportIsToneMappedForwardsAndReversed() = runBlocking {
        val renderer = ExportRenderer(context, MediaCache(File(dir, "cache")))
        for (card in cards) {
            val project = project(card, reversed = listOf(false, true))
            val settings = ExportSettings(resolution = Resolution.HD)
            val exported = renderer.render(project, settings, PauseGate()) {}
            // The 5:3 card whole in a 16:9 frame.
            val width = exported.height * CARD_WIDTH / CARD_HEIGHT
            val place = Rect((exported.width - width) / 2, 0, width)
            withVideo(exported.file) { assertNull(it.hdr) }
            val plain = plainFrame(card.clip)
            val hdr = HdrSignal(card.transfer)
            for (reversed in listOf(false, true)) {
                val timeUs = if (reversed) DURATION_US * 3 / 2 else DURATION_US / 2
                val frame = plainFrame(exported.file, timeUs)
                val what = "${card.transfer}, exported ${if (reversed) "reversed" else "forwards"}"
                assertToneMapped(what, plain, hdr, frame, place, ENCODED_SPOTS, ENCODED)
            }
            exported.file.delete()
        }
    }

    /** The proxy the preview plays is SDR: converted once, not again (#436). */
    @Test
    fun theProxyIsToneMappedOnce() = runBlocking {
        for (card in cards) {
            val proxy = File(dir, "proxy-${card.transfer}.mp4")
            ProxyGenerator.generate(context, Uri.fromFile(card.clip), proxy)
            withVideo(proxy) { assertNull(it.hdr) }
            assertToneMapped(
                "${card.transfer}, the proxy",
                plainFrame(card.clip),
                HdrSignal(card.transfer),
                plainFrame(proxy),
                WHOLE,
                ENCODED_SPOTS,
                ENCODED,
            )
        }
    }

    /** The system's retriever gives the plain signal, or converts it its own way (#436). */
    @Test
    fun thumbnailsFilmstripsAndStillsAreToneMapped() = runBlocking {
        val cache = MediaCache(File(dir, "cache"))
        for (card in cards) {
            val asset = MediaInspector.inspect(context, Uri.fromFile(card.clip))
            val plain = plainFrame(card.clip)
            val hdr = HdrSignal(card.transfer)
            for (exact in listOf(false, true)) {
                val still = Thumbnails.still(context, asset, cache, 500_000, WIDTH, exact)!!
                assertToneMapped("${card.transfer}, a still, exact: $exact", plain, hdr, still)
            }
            // JPEG files: the ramp's steps are too narrow in the filmstrip's.
            val thumbnail = Thumbnails.thumbnail(context, asset, cache)!!
            val tile = Thumbnails.filmstripFrame(context, asset, cache, 0)!!
            for ((file, spots) in listOf(thumbnail to ENCODED_SPOTS, tile to PATCHES.take(10))) {
                val picture = BitmapFactory.decodeFile(file.path)
                assertToneMapped(
                    "${card.transfer}, ${file.parentFile!!.name}",
                    plain,
                    hdr,
                    picture,
                    Rect(0, 0, picture.width),
                    spots,
                    ENCODED,
                )
            }
        }
    }

    /** [card] whole in a 16:9 project, once for each of [reversed], one after the other. */
    private fun project(card: Card, reversed: List<Boolean>): Project {
        val asset = MediaInspector.inspect(context, Uri.fromFile(card.clip))
        val clips = reversed.mapIndexed { i, reverse ->
            Clip(
                "clip-$i",
                ClipType.Video,
                i * DURATION_US,
                DURATION_US,
                MediaRef(asset.id, 0, DURATION_US),
                speed = Speed(reverse = reverse),
                transform = Keyframed(Transform(fit = Fit.Fit)),
            )
        }
        return Project(
            id = "hdr",
            name = "HDR",
            format = Format(ratio = AspectRatio.Landscape16x9),
            media = listOf(asset),
            layers = listOf(Layer("L1", clips = clips)),
        )
    }

    /** Where a card lies in a picture: its top left corner and its width. */
    private class Rect(val left: Int, val top: Int, val width: Int) {
        /** The colour of [picture] in the middle of the card's pixel [x], [y], in levels. */
        fun colour(picture: Bitmap, x: Int, y: Int): FloatArray {
            val scale = width / CARD_WIDTH.toFloat()
            val pixel = picture.getPixel(
                left + ((x + 0.5f) * scale).toInt(),
                top + ((y + 0.5f) * scale).toInt(),
            )
            return levels(pixel)
        }
    }

    /**
     * The card at [place] in [actual] is [plain], its frame's signal as this device gives it,
     * tone-mapped: the worst channel of each of [spots] is within [tolerance] levels.
     *
     * That is for emulators. A phone rounds the signal its own way, which moved single patches
     * by up to 18 levels on a Galaxy S9, so there the average has to be.
     */
    private fun assertToneMapped(
        what: String,
        plain: Bitmap,
        hdr: HdrSignal,
        actual: Bitmap,
        place: Rect = WHOLE,
        spots: List<Pair<Int, Int>> = PATCHES + RAMP,
        tolerance: Double = DRAWN,
    ) {
        val off = spots.map { (x, y) ->
            val signal = WHOLE.colour(plain, x, y).map { it / 255 }.toFloatArray()
            val expected = ToneMapping.toSdr(signal, hdr)
            val shown = place.colour(actual, x, y)
            (0..2).maxOf { abs(expected[it] * 255 - shown[it]) }.toDouble()
        }
        val (x, y) = spots[off.indexOf(off.max())]
        val found = "$what: %.1f levels off at $x, $y, %.1f on average"
            .format(Locale.ROOT, off.max(), off.average())
        Log.i(TAG, found)
        assertTrue(found, (if (EMULATOR) off.max() else off.average()) <= tolerance)
    }

    /** The frame of [file] at [timeUs] as the plain program draws it. */
    private fun plainFrame(file: File, timeUs: Long = DURATION_US / 2): Bitmap =
        withVideo(file, timeUs) { video ->
            drawn(video.width, video.height) { drawWith(Shaders.CLIP_EXTERNAL, video) }
        }

    /** Runs [block] on a GL context of its own with [file] at [timeUs]. */
    private fun <T> withVideo(
        file: File,
        timeUs: Long = DURATION_US / 2,
        block: (VideoFrameSource) -> T,
    ): T {
        val display = GlUtil.getDefaultEglDisplay()
        val eglContext = GlUtil.createEglContext(display)
        GlUtil.createFocusedPlaceholderEglSurface(eglContext, display)
        try {
            val video = VideoFrameSource(context, file.path, handler)
            try {
                assertTrue(video.frameAt(timeUs, 500_000L / 30))
                return block(video)
            } finally {
                video.release()
            }
        } finally {
            GlUtil.destroyEglContext(display, eglContext)
        }
    }

    /** What [draw] draws into a texture of [width] by [height], upright. */
    private fun drawn(width: Int = WIDTH, height: Int = HEIGHT, draw: () -> Unit): Bitmap {
        val texture = GlUtil.createTexture(width, height, false)
        val fbo = GlUtil.createFboForTexture(texture)
        GlUtil.focusFramebufferUsingCurrentContext(fbo, width, height)
        draw()
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        val format = GLES20.GL_RGBA
        GLES20.glReadPixels(0, 0, width, height, format, GLES20.GL_UNSIGNED_BYTE, buffer)
        GlUtil.checkGlError()
        GlUtil.deleteFbo(fbo)
        GlUtil.deleteTexture(texture)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        // GL rows run bottom to top.
        val upright = Matrix().apply { postScale(1f, -1f) }
        return Bitmap.createBitmap(bitmap, 0, 0, width, height, upright, false)
    }

    /** Draws [video]'s frame with the fragment shader [text], whatever its file says it is. */
    private fun drawWith(text: String, video: VideoFrameSource) {
        val program = GlProgram(Shaders.VERTEX, text)
        val size = GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        GLES20.glDisable(GLES20.GL_BLEND)
        program.use()
        program.setSamplerTexIdUniform("uTex", video.textureId, 0)
        program.setFloatUniform("uOpacity", 1f)
        program.setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(), size)
        program.setBufferAttribute("aUnit", GlUtil.getTextureCoordinateBounds(), size)
        program.setFloatsUniform("uTexMatrix", video.textureMatrix)
        program.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        program.delete()
    }

    private companion object {
        const val TAG = "HdrVideo"

        /** The clips' size, and the card's in them. */
        const val WIDTH = 640
        const val HEIGHT = 384
        const val CARD_WIDTH = 160
        const val CARD_HEIGHT = 96
        const val DURATION_US = 1_000_000L

        /** The middle of each patch: four rows of ten, the greys first. */
        val PATCHES = listOf(8, 24, 72, 88).flatMap { y -> (0 until 10).map { it * 16 + 8 to y } }

        /** The ramp, but for its ends, where an encoder smooths the frame's edge. */
        val RAMP = (2 until CARD_WIDTH - 2).map { it to 48 }

        /** What has the right colours in a video Clipra encoded: the greys and the ramp. */
        val ENCODED_SPOTS = PATCHES.take(10) + RAMP

        /** The card filling the frame, as in its clip. */
        val WHOLE = Rect(0, 0, WIDTH)

        /** How far a drawn frame may be off, in levels, and one that was encoded as well. */
        const val DRAWN = 2.0
        const val ENCODED = 10.0

        val EMULATOR =
            Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic")

        fun levels(pixel: Int) = floatArrayOf(
            Color.red(pixel).toFloat(),
            Color.green(pixel).toFloat(),
            Color.blue(pixel).toFloat(),
        )
    }
}
