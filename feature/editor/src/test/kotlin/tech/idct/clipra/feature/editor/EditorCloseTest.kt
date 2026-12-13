package tech.idct.clipra.feature.editor

import android.content.Context
import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
import tech.idct.clipra.core.data.project.ProjectSession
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
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.models.ModelStore
import java.io.File
import java.util.Collections
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Close and Back save first (#402). While saves fail, as on a full phone, the first Close or
 * Back stays in the editor and says again that the edits couldn't be saved; the next one leaves,
 * and the project stays open with its edits, so opening it again gets them back. The project's
 * folder made read-only stands in for the full phone.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class EditorCloseTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The editor's work that outlives it, apart from the autosaver. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Watches what the editor says, see [said]. */
    private val watchers = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var cache: MediaCache
    private lateinit var work: TestProxyWork
    private lateinit var files: ProjectFiles
    private lateinit var projects: OpenProjects
    private lateinit var navigation: NavHostController
    private lateinit var back: OnBackPressedDispatcher

    /** The project's disk, see [Disk]. */
    private val disk = Disk()

    /** A project as New project makes it: one empty layer. */
    private val project = Project(id = "lisbon", name = "Lisbon weekend")

    /** How many times the editor left through its actions' onClose. */
    private var closed = 0

    /** The messages the editor said, in order, since [failingEdit] cleared them. */
    private val said = Collections.synchronizedList(mutableListOf<EditorMessage>())

    @Before
    fun setUp() {
        work = TestProxyWork(context)
        cache = MediaCache(folder.newFolder("cache"))
    }

    @After
    fun tearDown() {
        scope.cancel()
        projectFolder().setWritable(true)
        work.close(background)
        watchers.cancel()
        background.cancel()
    }

    @Test
    fun whileSavesFailTheFirstCloseStaysAndTheNextLeaves() {
        val editor = editor()
        showEditor(editor)
        val session = failingEdit(editor)

        clickClose()
        awaitUntil { said.isNotEmpty() || closed > 0 }

        assertEquals(listOf(EditorMessage.NotSaved), said.toList())
        assertEquals(0, closed)
        assertTrue(onEditor())
        compose.onNodeWithTag("screen:Editor").assertExists()

        clickClose()
        awaitUntil { closed > 0 }
        assertEquals(1, closed)

        // The project stays open with the edit, which isn't on the disk yet.
        editor.leave()
        assertEquals(1, files.read(project.id)!!.layers.size)
        val again = runBlocking { projects.acquire(project.id) }!!
        assertSame(session, again)
        assertEquals(2, again.project.layers.size)
        assertTrue(again.state.value.canUndo)
    }

    @Test
    fun closeLeavesAtOnceWhenTheEditsAreSaved() {
        val editor = editor()
        showEditor(editor)
        editor.addLayer()

        clickClose()
        awaitUntil { closed > 0 }

        assertEquals(1, closed)
        assertFalse(onEditor())
        assertEquals(2, files.read(project.id)!!.layers.size)
    }

    /** A save that failed before doesn't hold Close back once there is room again. */
    @Test
    fun closeLeavesAtOnceOnceThereIsRoomAgain() {
        val editor = editor()
        showEditor(editor)
        failingEdit(editor)
        assertTrue(projectFolder().setWritable(true))

        clickClose()
        awaitUntil { closed > 0 }

        assertEquals(1, closed)
        assertEquals(emptyList<EditorMessage>(), said.toList())
        assertEquals(2, files.read(project.id)!!.layers.size)
    }

    @Test
    fun backWhileSavesFailStaysInTheEditorAndTheNextLeaves() {
        val editor = editor()
        showEditor(editor)
        failingEdit(editor)

        compose.runOnIdle { back.onBackPressed() }
        awaitUntil { said.isNotEmpty() || closed > 0 || !onEditor() }

        assertEquals(listOf(EditorMessage.NotSaved), said.toList())
        assertEquals(0, closed)
        assertTrue(onEditor())
        compose.onNodeWithTag("screen:Editor").assertExists()

        compose.runOnIdle { back.onBackPressed() }
        awaitUntil { closed > 0 }
        assertEquals(1, closed)
        assertFalse(onEditor())
    }

    /** A second tap while the first Close's save is still being written is not a second Close. */
    @Test
    fun aCloseWhileTheLastOneIsSavingDoesNothing() {
        val editor = editor()
        showEditor(editor)
        val session = failingEdit(editor)
        val leave: () -> Unit = { closed++ }

        // The first Close's save waits for the disk, so the second comes while it is written.
        disk.hold()
        compose.runOnIdle {
            editor.close(leave)
            editor.close(leave)
        }
        disk.release()
        awaitAnswers(session)

        assertEquals(listOf(EditorMessage.NotSaved), said.toList())
        assertEquals(0, closed)

        compose.runOnIdle { editor.close(leave) }
        awaitUntil { closed > 0 }
        assertEquals(1, closed)
    }

    /** Once a save works again, the next Close while saves fail is refused again. */
    @Test
    fun aSaveThatWorksAgainMakesTheNextCloseAskAgain() {
        val editor = editor()
        showEditor(editor)
        val session = failingEdit(editor)
        clickClose()
        awaitUntil { said.isNotEmpty() || closed > 0 }
        assertEquals(0, closed)

        // Room again, and the edits are saved; the editor hears it.
        assertTrue(projectFolder().setWritable(true))
        assertTrue(flushNow(session))
        shadowOf(Looper.getMainLooper()).idle()

        // Full again.
        failingEdit(editor, session)
        clickClose()
        awaitAnswers(session)

        assertEquals(listOf(EditorMessage.NotSaved), said.toList())
        assertEquals(0, closed)
        assertTrue(onEditor())
    }

    /** The folder of [project]'s document, which [failingEdit] makes read-only. */
    private fun projectFolder() = File(folder.root, "projects/${project.id}")

    /**
     * Makes the project's saves fail, as on a full phone, and makes an edit whose save fails.
     * The message that brings is shown and dismissed, and [said] starts empty. Returns the
     * editor's session.
     */
    private fun failingEdit(
        editor: EditorViewModel,
        known: ProjectSession? = null,
    ): ProjectSession {
        val session = known ?: runBlocking {
            // The editor holds it already: this acquire and release only look at it.
            projects.acquire(project.id)!!.also { projects.release(project.id) }
        }
        assertTrue(projectFolder().setWritable(false))
        // A message still shown would hide the one the failure brings.
        editor.dismissMessage()
        shadowOf(Looper.getMainLooper()).idle()
        said.clear()
        editor.addLayer()
        assertFalse(flushNow(session))
        awaitUntil { EditorMessage.NotSaved in said }
        editor.dismissMessage()
        shadowOf(Looper.getMainLooper()).idle()
        said.clear()
        return session
    }

    /**
     * Saves [session] now, from the main thread. A save that waits for the main thread (the
     * editor's own flush holds the lock) fails the test instead of hanging the run.
     */
    private fun flushNow(session: ProjectSession): Boolean =
        runBlocking { withTimeout(5_000) { session.flush() } }

    /**
     * Waits until every Close started so far has had its save's answer: a flush started now
     * waits for theirs. A Close goes on to leave, or not, on the main thread right after.
     */
    private fun awaitAnswers(session: ProjectSession) {
        val after = scope.async { session.flush() }
        awaitUntil { after.isCompleted }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clickClose() {
        compose.onNode(hasTestTag("close") and hasAnyAncestor(hasTestTag("header"))).performClick()
    }

    private fun onEditor(): Boolean =
        navigation.currentBackStackEntry?.destination?.hasRoute<EditorRoute>() == true

    /** The editor composed through its real route, over another screen Back could go to. */
    private fun showEditor(editor: EditorViewModel) {
        watchers.launch {
            editor.state.map { it.message }.distinctUntilChanged().filterNotNull()
                .collect { said += it }
        }
        val actions = EditorActions(
            onClose = {
                closed++
                navigation.popBackStack()
            },
            onExport = { _, _ -> },
            onTool = { _, _ -> },
        )
        compose.setContent {
            navigation = rememberNavController()
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            ClipraTheme {
                NavHost(navigation, Start) {
                    composable<Start> { Text("Start") }
                    composable<EditorRoute> { EditorRoute(actions, viewModel = editor) }
                }
            }
        }
        compose.runOnIdle { navigation.navigate(EditorRoute(projectId = project.id)) }
        awaitUntil { editor.state.value.project != null && onEditor() }
        compose.onNodeWithTag("screen:Editor").assertExists()
    }

    /** The screen below the editor. */
    @Serializable
    data object Start

    /** Runs the main looper until [done], while the editor's work off the main thread goes on. */
    private fun awaitUntil(done: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            done()
        }
    }

    /**
     * Clears the editor's view model, as leaving it does, and waits for its release. The main
     * looper runs meanwhile, unlike in `awaitIdle`.
     */
    private fun EditorViewModel.leave() {
        val editor = this
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = editor as T
        }
        ViewModelProvider(store, factory)[EditorViewModel::class.java]
        store.clear()
        // The editor's own flush on leaving (ON_STOP) resumes on the main thread: run it.
        awaitUntil { background.coroutineContext[Job]!!.children.none { it.isActive } }
    }

    /** The editor on [project]. */
    private fun editor(): EditorViewModel {
        files = ProjectFiles(folder.newFolder("projects"))
        files.write(project)
        val copies = SharedCopies(File(folder.root, "shared"))
        val recordings = Recordings(File(folder.root, Recordings.FOLDER))
        val repository =
            ProjectRepository(files, NoIndex, { 0L }, disk, copies, recordings)
        val voices = VoiceCleaner(context, cache, ModelStore(folder.newFolder("models")))
        val proxies = Proxies(context, cache)
        projects = OpenProjects(repository, scope)
        return EditorViewModel(
            context = context,
            projects = projects,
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

    /**
     * The disk the project is read and written on: [Dispatchers.IO], except that between [hold]
     * and [release] its work waits. A failed write is so quick that a save can otherwise answer
     * before the caller has even suspended.
     */
    private class Disk : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()
        private var holding = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(held) {
                if (holding) {
                    held.addLast(block)
                    return
                }
            }
            Dispatchers.IO.dispatch(context, block)
        }

        fun hold() = synchronized(held) { holding = true }

        /** Lets the work held so far go, and every later one at once. */
        fun release() {
            val waiting = synchronized(held) {
                holding = false
                held.toList().also { held.clear() }
            }
            waiting.forEach { Dispatchers.IO.dispatch(EmptyCoroutineContext, it) }
        }
    }
}
