package tech.idct.clipra.feature.editor.timeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaFormat
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.engine.media.LastingAccess
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.MediaImporter
import tech.idct.clipra.core.engine.media.Proxies
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.feature.editor.tablet.MediaBin
import java.io.File

/**
 * Pictures of an HDR video that an older Clipra made, on screen as the project opens (#436,
 * ADR 0009, point 6): once they are deleted, the timeline and the tablet's media bin show the
 * ones made after, not those they hold.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OldPicturesOnScreenTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var cache: MediaCache
    private lateinit var importer: MediaImporter
    private lateinit var loader: FilmstripLoader

    /** An HLG video at 720p, so there is no proxy to wait for. */
    private val project = Project(
        id = "p",
        name = "Beach",
        media = listOf(
            MediaAsset(
                id = "beach",
                uri = "",
                kind = MediaKind.Video,
                displayName = "beach.mp4",
                durationUs = 1_000_000,
                width = 1280,
                height = 720,
            ),
        ),
        layers = listOf(
            Layer(
                "L1",
                clips = listOf(
                    Clip("clip", ClipType.Video, 0, 1_000_000, MediaRef("beach", 0, 1_000_000)),
                ),
            ),
        ),
    )

    @Before
    fun setUp() {
        cache = MediaCache(folder.newFolder("cache"))
        val copies = SharedCopies(File(folder.root, "shared"))
        importer =
            MediaImporter(context, cache, Proxies(context, cache), copies, LastingAccess { true })
        loader = FilmstripLoader(context, cache)
        pictures(OLD)
    }

    @Test
    fun theTimelineAndTheMediaBinShowThePicturesMadeAfter() {
        compose.setContent {
            ClipraTheme {
                val versions by loader.versions.collectAsState()
                Column {
                    Box(Modifier.testTag("strip")) {
                        Filmstrip(loader, project, project.layers[0].clips[0], 80f, 48f, 80f)
                    }
                    MediaBin(
                        project = project,
                        onImport = {},
                        onAdd = {},
                        thumbnail = { loader.thumbnail(project, it) },
                        pictureVersions = versions,
                        modifier = Modifier.width(300.dp),
                    )
                }
            }
        }
        compose.waitUntil(20_000) { shown() == listOf(OLD, OLD) }

        // Nothing is drawn meanwhile: the JVM can't make the new pictures, so they are put there.
        compose.mainClock.autoAdvance = false
        restore()
        pictures(NEW)
        compose.mainClock.autoAdvance = true

        compose.waitUntil("the pictures made after: ${shown()}", 20_000) {
            shown() == listOf(NEW, NEW)
        }
    }

    /** A clip scrolled out and back in asks the loader, not the file. */
    @Test
    fun theLoaderForgetsDeletedPictures() = runBlocking {
        val held = listOf(loader.frame(project, "beach", 0), loader.thumbnail(project, "beach"))
        restore()
        pictures(NEW)

        val now = listOf(loader.frame(project, "beach", 0), loader.thumbnail(project, "beach"))

        assertEquals(emptyList<Any?>(), now.filter { it == null || it in held })
    }

    private fun restore() {
        val original = File(folder.root, "beach.mp4").apply { writeText("an HLG video") }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1280, 720)
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
        val source = DataSource.toDataSource(original.path)
        ShadowMediaExtractor.addTrack(source, format, ByteArray(8))
        val uri = Uri.fromFile(original).toString()
        runBlocking { importer.restore(project.media.map { it.copy(uri = uri) }) }
    }

    /** The colours of the timeline's first tile and of the media bin's: red, blue or neither. */
    private fun shown(): List<Int> {
        compose.waitForIdle()
        return listOf("strip", "bin:beach.mp4").map { tag ->
            val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
            val view = (node.root as ViewRootForTest).view
            val screen = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(screen))
            val bounds = node.boundsInRoot
            val pixel = screen.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + 20)
            when {
                Color.red(pixel) > 200 && Color.blue(pixel) < 60 -> OLD
                Color.blue(pixel) > 200 && Color.red(pixel) < 60 -> NEW
                else -> Color.TRANSPARENT
            }
        }
    }

    /** The thumbnail and the first filmstrip frame, as files of one [color]. */
    private fun pictures(color: Int) {
        for (file in listOf(cache.thumbnail("beach"), cache.filmstripFrame("beach", 0))) {
            file.parentFile!!.mkdirs()
            val picture = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888)
            picture.eraseColor(color)
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
    }

    private companion object {
        const val OLD = Color.RED
        const val NEW = Color.BLUE
    }
}
