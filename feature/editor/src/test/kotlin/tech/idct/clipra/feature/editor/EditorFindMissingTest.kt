package tech.idct.clipra.feature.editor

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.designsystem.ClipraTheme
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
 * Import project opens the editor with `findMissing = true` (#339), which opens the Missing
 * media sheet once the project's media is known to be missing (#216, #383); Export's Find files
 * (#212) uses the same flag.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class EditorFindMissingTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The editor's work that outlives it, apart from the autosaver. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cache: MediaCache
    private lateinit var work: TestProxyWork

    /** A project with one clip whose media is on another device, as an import leaves it. */
    private val project = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        media = listOf(MediaAsset("gone", "file:///nowhere/gone.mp4", MediaKind.Video)),
        layers = listOf(
            Layer(
                "L1",
                clips = listOf(
                    Clip("gone-clip", ClipType.Video, 0, 1_000_000, MediaRef("gone", 0, 1_000_000)),
                ),
            ),
        ),
    )

    @Before
    fun setUp() {
        work = TestProxyWork(context)
        cache = MediaCache(folder.newFolder("cache"))
    }

    @After
    fun tearDown() {
        work.close(background)
        scope.cancel()
        background.cancel()
    }

    @Test
    fun findMissingOpensTheMissingMediaSheetWithin6Seconds() {
        val editor = editor()
        showEditor(editor, findMissing = true)

        compose.waitUntil(timeoutMillis = 6_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithTag("missing-media-sheet").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun withoutFindMissingTheSheetDoesNotShow() {
        val editor = editor()
        showEditor(editor, findMissing = false)
        editor.awaitRoute { "gone" in it.missingMedia }

        compose.onNodeWithTag("missing-media-sheet").assertDoesNotExist()
    }

    /** The editor on [project], composed with [findMissing] through its real route. */
    private fun showEditor(editor: EditorViewModel, findMissing: Boolean) {
        val actions = EditorActions(onClose = {}, onExport = { _, _ -> }, onTool = { _, _ -> })
        compose.setContent {
            ClipraTheme { EditorRoute(actions, findMissing = findMissing, viewModel = editor) }
        }
    }

    /** [awaitState] while the editor's route is composed: its frames go on meanwhile. */
    private fun EditorViewModel.awaitRoute(done: (EditorUiState) -> Boolean): EditorUiState {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            state.value.loaded && done(state.value)
        }
        return state.value
    }

    /** The editor on [project], with the sending apps' links refused lasting access. */
    private fun editor(
        access: LastingAccess = LastingAccess { false },
        io: CoroutineDispatcher = Dispatchers.IO,
    ): EditorViewModel {
        val files = ProjectFiles(folder.newFolder("projects"))
        files.write(project)
        val copies = SharedCopies(File(folder.root, "shared"))
        val recordings = Recordings(File(folder.root, Recordings.FOLDER))
        val repository = ProjectRepository(files, NoIndex, { 0L }, io, copies, recordings)
        val voices = VoiceCleaner(context, cache, ModelStore(folder.newFolder("models")))
        val proxies = Proxies(context, cache)
        val projects = OpenProjects(repository, scope)
        return EditorViewModel(
            context = context,
            projects = projects,
            importer = MediaImporter(context, cache, proxies, copies, access),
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
            savedState = SavedStateHandle(mapOf("projectId" to project.id)),
        )
    }

    /** Home's index, which the editor doesn't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }
}
