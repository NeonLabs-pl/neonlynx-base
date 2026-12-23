package tech.idct.clipra.feature.editor

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.engine.media.CutoutWorker
import tech.idct.clipra.core.engine.media.Cutouts
import tech.idct.clipra.core.engine.media.DecodedSounds
import tech.idct.clipra.core.engine.media.LastingAccess
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.MediaImporter
import tech.idct.clipra.core.engine.media.Proxies
import tech.idct.clipra.core.engine.media.ReversedSounds
import tech.idct.clipra.core.engine.media.ReversedVideos
import tech.idct.clipra.core.engine.media.SoundAnalyzer
import tech.idct.clipra.core.engine.media.Stabilizer
import tech.idct.clipra.core.engine.media.VoiceCleaner
import tech.idct.clipra.core.engine.media.VoiceRecorder
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Cutout
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.models.ModelStore
import java.io.File

/**
 * Person masks an older Clipra kept by the wrong times, of a video cut without encoding on Android
 * 10 (#437): they are deleted as the project opens, and the editor asks for new ones without
 * waiting for an edit.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29])
class EditorOldTimesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var work: TestProxyWork
    private lateinit var cache: MediaCache
    private lateinit var original: File
    private lateinit var projects: OpenProjects
    private lateinit var copies: SharedCopies
    private lateinit var recordings: Recordings

    @Before
    fun setUp() {
        work = TestProxyWork(context)
        cache = MediaCache(folder.newFolder("cache"))
        original = File(folder.root, "cut.mp4")
        val project = Project(
            id = "lisbon",
            name = "Lisbon weekend",
            media = listOf(
                MediaAsset(
                    id = MEDIA,
                    uri = Uri.fromFile(original).toString(),
                    kind = MediaKind.Video,
                    displayName = "cut.mp4",
                    durationUs = 2_500_000,
                    width = 320,
                    height = 180,
                ),
            ),
            layers = listOf(
                Layer(
                    "L1",
                    clips = listOf(
                        Clip(
                            "clip",
                            ClipType.Video,
                            0,
                            2_500_000,
                            MediaRef(MEDIA, 0, 2_500_000),
                            cutout = Cutout(),
                        ),
                    ),
                ),
            ),
        )
        val files = ProjectFiles(folder.newFolder("projects")).apply { write(project) }
        copies = SharedCopies(File(folder.root, "shared"))
        recordings = Recordings(File(folder.root, Recordings.FOLDER))
        val repository =
            ProjectRepository(files, NoIndex, { 0L }, Dispatchers.IO, copies, recordings)
        projects = OpenProjects(repository, scope)
        cache.cutout(MEDIA).apply { parentFile!!.mkdirs() }.writeText("old masks")
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 180)
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(original.path), format, ByteArray(8))
    }

    @After
    fun tearDown() {
        work.close(background)
        scope.cancel()
        background.cancel()
    }

    @Test
    fun openingTheProjectAsksForNewMasksInPlaceOfTheOldOnes() {
        putOriginalBack()

        editor()

        awaitMasksAsked()
        assertFalse(cache.cutout(MEDIA).exists())
    }

    /** Its masks fit no worse than before while the original can't be looked at. */
    @Test
    fun theyAreAskedForOnceTheOriginalIsBack() {
        val editor = editor()
        settle()
        assertTrue(cache.cutout(MEDIA).exists())
        assertEquals(0, masksAsked())

        // As when the editor comes back to the foreground.
        putOriginalBack()
        editor.recheckMedia()

        awaitMasksAsked()
        assertFalse(cache.cutout(MEDIA).exists())
    }

    private fun putOriginalBack() {
        javaClass.getResourceAsStream("/cut.mp4")!!.use { input ->
            original.outputStream().use { input.copyTo(it) }
        }
    }

    private fun masksAsked(): Int = WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(CutoutWorker.name(MEDIA)).get().size

    private fun awaitMasksAsked() {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (masksAsked() > 0) return
            Thread.sleep(10)
        }
        error("The editor never asked for the masks")
    }

    private fun settle() {
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        background.awaitIdle()
    }

    private fun editor(): EditorViewModel {
        val proxies = Proxies(context, cache)
        val voices = VoiceCleaner(context, cache, ModelStore(folder.newFolder()))
        return EditorViewModel(
            context = context,
            projects = projects,
            importer = MediaImporter(context, cache, proxies, copies, LastingAccess.of(context)),
            mediaCache = cache,
            proxies = proxies,
            voices = voices,
            analyzer = SoundAnalyzer(cache, voices),
            recorder = VoiceRecorder(context, recordings),
            cutouts = Cutouts(context, cache),
            stabilizer = Stabilizer(context, cache),
            reversedSounds = ReversedSounds(context, cache),
            reversedVideos = ReversedVideos(context, cache),
            decodedSounds = DecodedSounds(context, cache),
            appScope = background,
            savedState = SavedStateHandle(mapOf("projectId" to "lisbon")),
        )
    }

    /** Home's index, which the editor doesn't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }

    private companion object {
        const val MEDIA = "cut"
    }
}
