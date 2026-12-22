package tech.idct.clipra.feature.editor

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.designsystem.adaptive.LocalWindowLayout
import tech.idct.clipra.core.designsystem.adaptive.WindowLayout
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
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.models.ModelStore
import java.io.File

/**
 * Rename project from the name in the editor's header (#421), as in Clipra Desktop. Robolectric
 * lays a dialog with a text field out without end on screens under 600 dp, so the phone's editor
 * is shown on a wider screen.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class EditorRenameTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var cache: MediaCache
    private lateinit var work: TestProxyWork
    private lateinit var files: ProjectFiles

    private val project = Project(id = "lisbon", name = "Lisbon weekend")

    @Before
    fun setUp() {
        work = TestProxyWork(context)
        cache = MediaCache(folder.newFolder("cache"))
    }

    @After
    fun tearDown() {
        scope.cancel()
        work.close(background)
        background.cancel()
    }

    @Test
    fun theNameInTheHeaderRenamesTheProjectAndUndoTakesItBack() {
        val editor = editor()
        showEditor(editor)

        compose.onNodeWithTag("header-title").performClick()
        compose.onNodeWithTag("rename-field").assertTextContains("Lisbon weekend")
        compose.onNodeWithTag("rename-field").performTextReplacement("  Porto trip ")
        compose.onNodeWithTag("rename-confirm").performClick()

        compose.onNodeWithTag("rename-field").assertDoesNotExist()
        awaitUntil { editor.state.value.project?.name == "Porto trip" }
        compose.onNodeWithTag("header-title").assertTextContains("Porto trip")
        // Autosave writes it, as any edit.
        awaitUntil { files.read(project.id)?.name == "Porto trip" }

        compose.onNodeWithTag("undo").performClick()
        awaitUntil { editor.state.value.project?.name == "Lisbon weekend" }
        compose.onNodeWithTag("header-title").assertTextContains("Lisbon weekend")
        compose.onNodeWithTag("redo").performClick()
        awaitUntil { editor.state.value.project?.name == "Porto trip" }
    }

    @Test
    fun cancelKeepsTheName() {
        val editor = editor()
        showEditor(editor)

        compose.onNodeWithTag("header-title").performClick()
        compose.onNodeWithTag("rename-field").performTextReplacement("Porto trip")
        compose.onNodeWithTag("rename-cancel").performClick()

        compose.onNodeWithTag("rename-field").assertDoesNotExist()
        compose.onNodeWithTag("header-title").assertTextContains("Lisbon weekend")
        assertFalse(editor.state.value.canUndo)
    }

    @Test
    fun anEmptyNameOrTheCurrentOneChangesNothing() {
        val editor = editor()
        showEditor(editor)

        compose.runOnIdle {
            editor.rename("   ")
            editor.rename(" Lisbon weekend ")
        }
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Lisbon weekend", editor.state.value.project?.name)
        assertFalse(editor.state.value.canUndo)
    }

    /** The tablet's header has the same button. */
    @Test
    fun theTabletsHeaderRenamesToo() {
        val editor = editor()
        showEditor(editor, WindowLayout.Tablet)
        compose.onNodeWithTag("screen:TabletEditor").assertIsDisplayed()

        compose.onNodeWithTag("header-title").performClick()
        compose.onNodeWithTag("rename-field").performTextReplacement("Porto trip")
        compose.onNodeWithTag("rename-confirm").performClick()

        awaitUntil { editor.state.value.project?.name == "Porto trip" }
        compose.onNodeWithTag("header-title").assertTextContains("Porto trip")
    }

    private fun showEditor(editor: EditorViewModel, layout: WindowLayout = WindowLayout.Phone) {
        val actions = EditorActions(onClose = {}, onExport = { _, _ -> }, onTool = { _, _ -> })
        compose.setContent {
            ClipraTheme {
                CompositionLocalProvider(LocalWindowLayout provides layout) {
                    EditorRoute(actions, viewModel = editor)
                }
            }
        }
        awaitUntil { editor.state.value.project != null }
    }

    /** Runs the main looper until [done], while the editor's work off the main thread goes on. */
    private fun awaitUntil(done: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            done()
        }
    }

    /** The editor on [project]. */
    private fun editor(): EditorViewModel {
        files = ProjectFiles(folder.newFolder("projects"))
        files.write(project)
        val copies = SharedCopies(File(folder.root, "shared"))
        val recordings = Recordings(File(folder.root, Recordings.FOLDER))
        val repository =
            ProjectRepository(files, NoIndex, { 0L }, Dispatchers.IO, copies, recordings)
        val voices = VoiceCleaner(context, cache, ModelStore(folder.newFolder("models")))
        val proxies = Proxies(context, cache)
        return EditorViewModel(
            context = context,
            projects = OpenProjects(repository, scope),
            importer = MediaImporter(context, cache, proxies, copies, LastingAccess { false }),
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
