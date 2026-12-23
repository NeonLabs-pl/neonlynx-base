package tech.idct.clipra.feature.editor.timeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaFormat
import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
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
import java.io.File

/**
 * A waveform an older Clipra made by the wrong times, on screen as the project opens (#437): once
 * it is deleted, the timeline shows the one made after, not the one it holds.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29])
class OldWaveformOnScreenTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var cache: MediaCache
    private lateinit var importer: MediaImporter
    private lateinit var project: Project

    @Before
    fun setUp() {
        cache = MediaCache(folder.newFolder("cache"))
        val copies = SharedCopies(File(folder.root, "shared"))
        importer =
            MediaImporter(context, cache, Proxies(context, cache), copies, LastingAccess { true })
        val original = File(folder.root, "cut.mp4")
        javaClass.getResourceAsStream("/cut.mp4")!!.use { input ->
            original.outputStream().use { input.copyTo(it) }
        }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 180)
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(original.path), format, ByteArray(8))
        val asset = MediaAsset(
            id = "cut",
            uri = Uri.fromFile(original).toString(),
            kind = MediaKind.Video,
            durationUs = 1_000_000,
            width = 320,
            height = 180,
            hasAudio = true,
        )
        val clip = Clip("clip", ClipType.Video, 0, 1_000_000, MediaRef("cut", 0, 1_000_000))
        project = Project(
            id = "p",
            name = "Cut",
            media = listOf(asset),
            layers = listOf(Layer("L1", clips = listOf(clip))),
        )
    }

    @Test
    fun theTimelineShowsTheWaveformMadeAfter() {
        waveform(LOUD)
        val loader = WaveformLoader(context, cache)
        compose.setContent {
            ClipraTheme {
                val clip = project.layers[0].clips[0]
                SoundWave(loader, project, clip, false, Modifier.testTag("wave").size(90.dp, 40.dp))
            }
        }
        compose.waitUntil("the old one", 20_000) { isLoud() }

        // Nothing is drawn meanwhile: the JVM decodes no sound, so the new one is put there.
        compose.mainClock.autoAdvance = false
        runBlocking { importer.restore(project.media) }
        waveform(QUIET)
        compose.mainClock.autoAdvance = true

        compose.waitUntil("the one made after", 20_000) { !isLoud() }
    }

    /** Whether the bars reach the top: near it the picture has more than the background. */
    private fun isLoud(): Boolean {
        compose.waitForIdle()
        val node = compose.onNodeWithTag("wave").fetchSemanticsNode()
        val view = (node.root as ViewRootForTest).view
        val screen = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(screen))
        val bounds = node.boundsInRoot
        val y = bounds.top.toInt() + bounds.height.toInt() / 8
        return (bounds.left.toInt() until bounds.right.toInt()).map { screen.getPixel(it, y) }
            .distinct().size > 1
    }

    private fun waveform(peak: Int) = cache.waveform("cut").apply { parentFile!!.mkdirs() }
        .writeBytes(ByteArray(51) { peak.toByte() })

    private companion object {
        const val LOUD = 255
        const val QUIET = 0
    }
}
