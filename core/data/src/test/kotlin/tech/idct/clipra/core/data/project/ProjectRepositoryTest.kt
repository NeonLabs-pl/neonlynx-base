package tech.idct.clipra.core.data.project

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.data.db.ClipraDatabase
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.model.AspectRatio
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Effect
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.FrameRate
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.Layout
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.ProjectJson
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.model.edit.AddClip
import tech.idct.clipra.core.model.edit.EditRejected
import tech.idct.clipra.core.model.edit.LayerTarget
import tech.idct.clipra.core.model.edit.RelinkMedia
import tech.idct.clipra.core.model.edit.RenameProject
import tech.idct.clipra.core.model.edit.SetLayerLocked
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ProjectRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: ClipraDatabase
    private lateinit var repository: ProjectRepository
    private lateinit var directory: File
    private lateinit var copies: SharedCopies
    private lateinit var recordings: Recordings
    private var now = 1_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, ClipraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        directory = folder.newFolder("projects")
        copies = SharedCopies(folder.newFolder(SharedCopies.FOLDER))
        // Made by the tests that need it, as the recorder makes it.
        recordings = Recordings(File(folder.root, Recordings.FOLDER))
        repository = ProjectRepository(
            files = ProjectFiles(directory),
            index = database.projectIndexDao(),
            clock = { now },
            io = UnconfinedTestDispatcher(),
            copies = copies,
            recordings = recordings,
        )
    }

    @After
    fun tearDown() {
        readOnly.forEach { it.setWritable(true) }
        database.close()
    }

    /** Project folders [full] made read-only; writable again after each test. */
    private val readOnly = mutableListOf<File>()

    /** Project [id] can't be saved any more, as on a full phone: its folder refuses writes. */
    private fun full(id: String) {
        val projectFolder = File(directory, id)
        assertTrue(projectFolder.setWritable(false))
        readOnly += projectFolder
    }

    /** Room again for project [id]: its folder takes writes. */
    private fun room(id: String) {
        File(directory, id).setWritable(true)
    }

    @Test
    fun createdProjectsAppearOnHomeWithTheirFormat() = runTest {
        val format =
            Format(
                ratio = AspectRatio.Landscape16x9,
                layout = Layout.Grid2x2,
                resolution = Resolution.UHD,
            )
        val project = repository.create("Unboxing split-screen", format)

        val recent = repository.observeRecent().first()

        assertEquals(1, recent.size)
        with(recent.single()) {
            assertEquals(project.id, id)
            assertEquals("Unboxing split-screen", name)
            assertEquals(AspectRatio.Landscape16x9, ratio)
            assertEquals(Layout.Grid2x2, layout)
            assertEquals(Resolution.UHD, resolution)
            assertEquals(1_000L, updatedAtMillis)
        }
        assertEquals(project, repository.load(project.id))
    }

    @Test
    fun savingUpdatesDurationAndOrdersByLastEdited() = runTest {
        val first = repository.create("First", Format())
        now = 2_000
        val second = repository.create("Second", Format())
        now = 3_000
        val clip = Clip("c", ClipType.Photo, startUs = 0, durationUs = 42_000_000)
        repository.save(first.copy(layers = listOf(Layer("L1", clips = listOf(clip)))))

        val recent = repository.observeRecent().first()

        assertEquals(listOf(first.id, second.id), recent.map { it.id })
        assertEquals(42_000_000L, recent.first().durationUs)
    }

    /** Home's frames show each cell's first picture (Main board). */
    @Test
    fun theIndexKeepsEachCellsPicture() = runTest {
        val project = repository.create("Unboxing split-screen", Format(layout = Layout.Split2))
        val sky = Clip("a", ClipType.Video, 0, 5_000_000, MediaRef("sky", 0, 5_000_000), cell = 1)
        repository.save(project.copy(layers = listOf(Layer("L1", clips = listOf(sky)))))

        assertEquals(listOf(null, "sky"), repository.observeRecent().first().single().pictures)
    }

    @Test
    fun renameDuplicateAndDelete() = runTest {
        val project = repository.create("Morning run", Format())

        repository.rename(project.id, "Evening run")
        assertEquals("Evening run", repository.load(project.id)!!.name)

        val copy = repository.duplicate(project.id, "Evening run copy")!!
        assertNotEquals(project.id, copy.id)
        assertEquals(2, repository.observeRecent().first().size)

        repository.delete(project.id)
        assertNull(repository.load(project.id))
        assertFalse(File(directory, project.id).exists())
        assertEquals(listOf(copy.id), repository.observeRecent().first().map { it.id })
    }

    @Test
    fun aSessionAutosavesEditsUndoAndRedo() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val session = repository.open(project.id, backgroundScope)!!
        assertFalse(session.state.value.canUndo)

        assertNull(session.edit { it.copy(name = "Lisbon, day one") })
        assertTrue(session.state.value.canUndo)
        assertFalse(session.state.value.canRedo)
        session.flush()
        assertEquals("Lisbon, day one", repository.load(project.id)!!.name)
        assertTrue(repository.observeRecent().first().any { it.name == "Lisbon, day one" })

        session.undo()
        assertTrue(session.state.value.canRedo)
        session.flush()
        assertEquals("Lisbon weekend", repository.load(project.id)!!.name)
    }

    @Test
    fun aRefusedEditIsReported() = runTest {
        val project = repository.create("Locked", Format())
        val session = repository.open(project.id, backgroundScope)!!
        session.edit(SetLayerLocked("L1", true))
        val refused = session.edit(
            AddClip(Clip("c", ClipType.Photo, 0, 1_000_000), LayerTarget.Existing("L1")),
        )
        assertEquals(EditRejected.Reason.LayerLocked, refused?.reason)
    }

    @Test
    fun openProjectsShareOneSessionUntilTheLastRelease() = runTest {
        val project = repository.create("Shared", Format())
        val open = OpenProjects(repository, backgroundScope)
        val editor = open.acquire(project.id)!!
        val filters = open.acquire(project.id)!!
        assertSame(editor, filters)
        filters.edit { it.copy(name = "Renamed") }
        assertTrue(editor.state.value.canUndo)

        open.release(project.id)
        assertSame(editor, open.acquire(project.id))
        open.release(project.id)
        open.release(project.id)
        // Closed and saved; opening again starts a new session.
        assertEquals("Renamed", repository.load(project.id)!!.name)
        assertNotSame(editor, open.acquire(project.id))
        assertNull(open.acquire("missing"))
    }

    /**
     * A transcription worker releases the project in the `finally` of a coroutine WorkManager
     * cancelled first (#416). With nothing unsaved, the release still closes the session: the
     * copies no project links are deleted, and reopening from Home starts a working session,
     * not the half-closed one.
     */
    @Test
    fun releaseFinishesAfterItsCallerIsCancelled() = runTest {
        val project = repository.create("Captions", Format())
        val open = OpenProjects(repository, backgroundScope)
        val unlinked = copy("unlinked.mp4")
        var released = false
        lateinit var workerSession: ProjectSession
        val worker = launch {
            workerSession = open.acquire(project.id)!!
            try {
                awaitCancellation()
            } finally {
                open.release(project.id)
                released = true
            }
        }
        runCurrent()

        worker.cancel()
        worker.join()

        assertTrue(released)
        assertFalse(unlinked.exists())
        val reopened = open.acquire(project.id)!!
        assertNotSame(workerSession, reopened)
        assertTrue(reopened.work.isActive)
        reopened.edit { it.copy(name = "Renamed") }
        advanceTimeBy(2_000)
        assertEquals("Renamed", repository.load(project.id)!!.name)
    }

    /**
     * Same as [releaseFinishesAfterItsCallerIsCancelled], but the worker leaves an edit the
     * autosaver hasn't written yet (#416): the release still saves it, right in the cancelled
     * `finally`, with no time passing for the autosaver's own delay.
     */
    @Test
    fun releaseStillSavesAnUnflushedEditAfterItsCallerIsCancelled() = runTest {
        val project = repository.create("Captions", Format())
        val open = OpenProjects(repository, backgroundScope)
        var released = false
        lateinit var workerSession: ProjectSession
        val worker = launch {
            workerSession = open.acquire(project.id)!!
            workerSession.edit { it.copy(name = "Transcribed") }
            try {
                awaitCancellation()
            } finally {
                open.release(project.id)
                released = true
            }
        }
        runCurrent()

        worker.cancel()
        worker.join()

        assertTrue(released)
        assertEquals("Transcribed", repository.load(project.id)!!.name)
        assertNotSame(workerSession, open.acquire(project.id))
    }

    /**
     * Same as [releaseFinishesAfterItsCallerIsCancelled], but the lock is busy when the worker's
     * caller is cancelled (another screen is opening a project and reading its file under the
     * lock, #416): the release waits the lock out instead of throwing at that suspension.
     */
    @Test
    fun releaseWaitsOutABusyLockAfterItsCallerIsCancelled() = runTest {
        val disk = HeldDispatcher()
        val files = ProjectFiles(directory)
        val slow = ProjectRepository(files, NoIndex, { now }, disk, copies, recordings)
        files.write(Project(id = "a", name = "A"))
        files.write(Project(id = "b", name = "B"))
        val open = OpenProjects(slow, backgroundScope)
        val step = {
            repeat(20) {
                runCurrent()
                disk.runHeld()
            }
        }
        var released = false
        lateinit var workerSession: ProjectSession
        val worker = launch {
            workerSession = open.acquire("a")!!
            try {
                awaitCancellation()
            } finally {
                open.release("a")
                released = true
            }
        }
        step()

        val openingB = async { open.acquire("b") }
        runCurrent()
        worker.cancel()
        runCurrent()
        step()

        assertTrue(released)
        assertNotNull(openingB.await())

        val other = async { open.acquire("a") }
        step()
        val otherSession = other.await()!!
        val otherRelease = launch { open.release("a") }
        step()
        assertTrue(otherRelease.isCompleted)
        val reopening = async { open.acquire("a") }
        step()
        val reopened = reopening.await()!!

        assertNotSame(workerSession, otherSession)
        assertNotSame(workerSession, reopened)
        assertNotSame(otherSession, reopened)
    }

    /**
     * The last release of a project that can't be saved (#402) keeps its session: once there is
     * room again the retry saves the edit, and opening the project gets the same session back,
     * with its undo history.
     */
    @Test
    fun aProjectThatCannotBeSavedStaysOpenWithItsEdits() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit { it.copy(name = "Lisbon, day one") }

        open.release(project.id)
        assertEquals("Lisbon weekend", repository.load(project.id)!!.name)

        room(project.id)
        advanceTimeBy(6_000)
        assertEquals("Lisbon, day one", repository.load(project.id)!!.name)
        val again = open.acquire(project.id)!!
        assertSame(session, again)
        assertTrue(again.state.value.canUndo)
    }

    /**
     * Home's Rename of a kept project after its retry saved it (#407): opened again, the project
     * shows the new name, and its next edit saves that name, not the old one.
     */
    @Test
    fun aKeptProjectRenamedOnHomeOpensAndSavesWithTheNewName() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit(SetLayerLocked("L1", true))
        open.release(project.id)
        room(project.id)
        advanceTimeBy(6_000)
        assertTrue(repository.load(project.id)!!.layers.single().locked)

        open.rename(project.id, "Porto trip")
        val again = open.acquire(project.id)!!
        assertEquals("Porto trip", again.project.name)
        again.edit(SetLayerLocked("L1", false))
        assertTrue(again.flush())

        assertEquals("Porto trip", repository.load(project.id)!!.name)
        assertFalse(repository.load(project.id)!!.layers.single().locked)
        assertEquals("Porto trip", again.project.name)
        assertEquals(listOf("Porto trip"), repository.observeRecent().first().map { it.name })
    }

    /**
     * Home's Rename while someone holds the project, as a transcription does (#407): the
     * session's autosave writes the new name before any edit, and the holder's edit, save and
     * release keep it.
     */
    @Test
    fun aProjectRenamedWhileHeldIsSavedWithTheNewName() = runTest {
        val project = repository.create("Captioned", Format())
        val open = OpenProjects(repository, backgroundScope)
        val worker = open.acquire(project.id)!!

        open.rename(project.id, "Porto trip")
        advanceTimeBy(2_000)
        assertEquals("Porto trip", repository.load(project.id)!!.name)
        assertEquals(listOf("Porto trip"), repository.observeRecent().first().map { it.name })
        assertEquals("Porto trip", worker.project.name)

        worker.edit(SetLayerLocked("L1", true))
        assertTrue(worker.flush())
        open.release(project.id)

        val saved = repository.load(project.id)!!
        assertEquals("Porto trip", saved.name)
        assertTrue(saved.layers.single().locked)
        assertEquals(listOf("Porto trip"), repository.observeRecent().first().map { it.name })
    }

    /** A rename is no undo step: Undo and Redo of an earlier edit keep the new name (#407). */
    @Test
    fun undoAndRedoAfterARenameKeepTheNewName() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        session.edit(SetLayerLocked("L1", true))

        open.rename(project.id, "Porto trip")
        session.undo()
        assertEquals("Porto trip", session.project.name)
        assertFalse(session.project.layers.single().locked)
        assertTrue(session.flush())
        assertEquals("Porto trip", repository.load(project.id)!!.name)

        session.redo()
        assertEquals("Porto trip", session.project.name)
        assertTrue(session.project.layers.single().locked)
        assertTrue(session.flush())
        val saved = repository.load(project.id)!!
        assertEquals("Porto trip", saved.name)
        assertTrue(saved.layers.single().locked)
    }

    /** An edit undone before the rename can still be redone, with the new name (#407). */
    @Test
    fun anEditUndoneBeforeARenameCanStillBeRedone() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        session.edit(SetLayerLocked("L1", true))
        session.undo()

        open.rename(project.id, "Porto trip")
        assertTrue(session.state.value.canRedo)
        session.redo()

        assertEquals("Porto trip", session.project.name)
        assertTrue(session.project.layers.single().locked)
    }

    /** Renaming a project open with no edits leaves nothing to undo (#407). */
    @Test
    fun aRenameOfAnOpenProjectLeavesNothingToUndo() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!

        open.rename(project.id, "Porto trip")

        assertEquals("Porto trip", session.project.name)
        assertFalse(session.state.value.canUndo)
        assertFalse(session.state.value.canRedo)
    }

    /**
     * A rename in the editor is an edit (#421): it is saved, and Undo takes it back. Home's Rename
     * of the project while it is still open then leaves no step that does nothing.
     */
    @Test
    fun aRenameInTheEditorIsAnUndoStepUntilHomeRenamesTheProject() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!

        session.edit(RenameProject("Porto trip"))
        assertTrue(session.flush())
        assertEquals("Porto trip", repository.load(project.id)!!.name)
        assertEquals(listOf("Porto trip"), repository.observeRecent().first().map { it.name })
        session.undo()
        assertEquals("Lisbon weekend", session.project.name)
        session.redo()

        open.rename(project.id, "Faro")
        assertEquals("Faro", session.project.name)
        assertFalse(session.state.value.canUndo)
    }

    /**
     * Home's Rename of a kept project that still can't be saved (#407): nothing fails, the file
     * keeps its old name, and once there is room the new name is saved with the kept edit.
     */
    @Test
    fun aKeptProjectThatStillCannotBeSavedIsRenamedWithItsEdits() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit(SetLayerLocked("L1", true))
        open.release(project.id)

        open.rename(project.id, "Porto trip")
        assertEquals("Lisbon weekend", repository.load(project.id)!!.name)
        assertEquals("Porto trip", session.project.name)

        room(project.id)
        advanceTimeBy(6_000)
        val saved = repository.load(project.id)!!
        assertEquals("Porto trip", saved.name)
        assertTrue(saved.layers.single().locked)
    }

    /** With no session open, the rename goes to the file, as before #407. */
    @Test
    fun aProjectNoOneHasOpenIsRenamedInItsFile() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)

        open.rename(project.id, "Porto trip")

        assertEquals("Porto trip", repository.load(project.id)!!.name)
        assertEquals(listOf("Porto trip"), repository.observeRecent().first().map { it.name })
        assertEquals("Porto trip", open.acquire(project.id)!!.project.name)
    }

    /**
     * The release stops the kept session's running work (#336), but not the session's work scope:
     * opened again, it takes new work, so Follow face still searches there.
     */
    @Test
    fun aKeptSessionsWorkStopsAndTakesNewWorkOnceOpenedAgain() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit { it.copy(name = "Lisbon, day one") }
        val running = session.work.launch { awaitCancellation() }
        runCurrent()

        open.release(project.id)

        assertTrue(running.isCancelled)
        val again = open.acquire(project.id)!!
        assertSame(session, again)
        assertTrue(again.work.isActive)
        var ran = false
        again.work.launch { ran = true }
        runCurrent()
        assertTrue(ran)
    }

    /** A copy only the kept, unsaved edits link stays: the kept session counts as open (#361). */
    @Test
    fun aCopyOnlyAKeptProjectsEditsLinkStays() = runTest {
        val project = repository.create("Shared", Format())
        val copy = copy("abc.mp4")
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit { it.copy(media = listOf(linking("abc", copy))) }

        open.release(project.id)

        assertTrue(copy.exists())
    }

    /**
     * A kept project closes at the next last release of any project once it saves, not before,
     * and then the copies no project links go.
     */
    @Test
    fun theNextLastReleaseClosesAKeptProjectOnceItSaves() = runTest {
        val kept = repository.create("Kept", Format())
        val other = repository.create("Other", Format())
        val unlinked = copy("unlinked.mp4")
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(kept.id)!!
        full(kept.id)
        session.edit { it.copy(name = "Kept, edited") }
        open.release(kept.id)

        // Still no room: the other project's release leaves it open.
        open.acquire(other.id)!!
        open.release(other.id)
        assertTrue(unlinked.exists())
        assertSame(session, open.acquire(kept.id))
        open.release(kept.id)

        room(kept.id)
        advanceTimeBy(6_000)
        open.acquire(other.id)!!
        open.release(other.id)

        assertFalse(unlinked.exists())
        assertEquals("Kept, edited", repository.load(kept.id)!!.name)
        assertNotSame(session, open.acquire(kept.id))
    }

    /** Home's Delete of a kept project drops its session: no retry writes it back (#402). */
    @Test
    fun deletingAKeptProjectDropsItsEdits() = runTest {
        val project = repository.create("Lisbon weekend", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        full(project.id)
        session.edit { it.copy(name = "Lisbon, day one") }
        open.release(project.id)

        room(project.id)
        open.delete(project.id)
        advanceTimeBy(12_000)

        assertNull(repository.load(project.id))
        assertFalse(File(directory, project.id).exists())
        assertEquals(emptyList<ProjectSummary>(), repository.observeRecent().first())
        assertNull(open.acquire(project.id))
    }

    /**
     * A project deleted while someone still holds it, as a transcription does: what that holder
     * edits, saves and releases afterwards writes nothing back (#402).
     */
    @Test
    fun aProjectDeletedWhileHeldIsNotWrittenBack() = runTest {
        val project = repository.create("Captioned", Format())
        val open = OpenProjects(repository, backgroundScope)
        val worker = open.acquire(project.id)!!

        open.delete(project.id)
        assertFalse(worker.work.isActive)
        worker.edit { it.copy(name = "Captioned, with captions") }
        advanceTimeBy(2_000)
        assertTrue(worker.flush())
        open.release(project.id)
        advanceTimeBy(12_000)

        assertNull(repository.load(project.id))
        assertFalse(File(directory, project.id).exists())
        assertEquals(emptyList<ProjectSummary>(), repository.observeRecent().first())
    }

    /**
     * An Undo of a share's import (#361) leaves a copy that no project links: it goes once the
     * last open project closes, when no undo history can bring the link back.
     */
    @Test
    fun aCopyAnUndoUnlinkedGoesWhenTheLastProjectCloses() = runTest {
        val project = repository.create("Shared", Format())
        val copy = copy("abc.mp4")
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        session.edit { it.copy(media = listOf(linking("abc", copy))) }
        session.undo()

        open.release(project.id)

        assertFalse(copy.exists())
    }

    /** While another project is open, its Redo can link the copy again: the copy stays. */
    @Test
    fun aCopyStaysWhileAnotherProjectIsOpen() = runTest {
        val first = repository.create("First", Format())
        val second = repository.create("Second", Format())
        val copy = copy("abc.mp4")
        val open = OpenProjects(repository, backgroundScope)
        val editing = open.acquire(first.id)!!
        open.acquire(second.id)!!
        editing.edit { it.copy(media = listOf(linking("abc", copy))) }
        editing.undo()
        // Saved without the link.
        editing.flush()

        open.release(second.id)

        assertTrue(copy.exists())
        editing.redo()
        assertTrue(File(URI(editing.project.media.single().uri)).exists())
    }

    /** The closing project's last edits are saved before the links are read. */
    @Test
    fun aCopyTheLastUnsavedEditLinksStays() = runTest {
        val project = repository.create("Shared", Format())
        val copy = copy("abc.mp4")
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        // Not saved yet: the autosave waits for the edits to pause.
        session.edit { it.copy(media = listOf(linking("abc", copy))) }

        open.release(project.id)

        assertTrue(copy.exists())
        assertEquals(copy, copies.copyAt(repository.load(project.id)!!.media.single().uri))
    }

    /**
     * Only what no project links goes. A link is compared as a file, so a project that writes
     * it as `Uri.fromFile` does (`file:///...`) keeps its copy.
     */
    @Test
    fun aCopyAnotherProjectLinksStays() = runTest {
        val linked = copy("linked.mp4")
        val unlinked = copy("unlinked.mp4")
        val other = repository.create("Other", Format())
        val link = MediaAsset("linked", "file://${linked.absolutePath}", MediaKind.Video)
        repository.save(other.copy(media = listOf(link)))
        val project = repository.create("Opened", Format())
        val open = OpenProjects(repository, backgroundScope)
        open.acquire(project.id)!!

        open.release(project.id)

        assertTrue(linked.exists())
        assertFalse(unlinked.exists())
    }

    /** A project that can't be read may link any of them: nothing is deleted. */
    @Test
    fun aProjectThatCannotBeReadKeepsEveryCopy() = runTest {
        val copy = copy("abc.mp4")
        File(directory, "broken/project.json").apply {
            parentFile!!.mkdirs()
            writeText("not a project")
        }
        val project = repository.create("Opened", Format())
        val open = OpenProjects(repository, backgroundScope)
        open.acquire(project.id)!!

        open.release(project.id)

        assertTrue(copy.exists())
    }

    /**
     * Only plain files directly inside the folder are looked at: links to a folder and to a file
     * elsewhere, a file in a folder below and a copy still being written all stay, and so does
     * what the links lead to.
     */
    @Test
    fun onlyFilesDirectlyInsideTheFolderAreLookedAt() = runTest {
        val outside = folder.newFolder("outside")
        val elsewhere = File(outside, "elsewhere.mp4").apply { writeText("elsewhere") }
        val folderLink = File(copies.folder, "outside").toPath()
        Files.createSymbolicLink(folderLink, outside.toPath())
        val fileLink = File(copies.folder, "elsewhere.mp4").toPath()
        Files.createSymbolicLink(fileLink, elsewhere.toPath())
        val deeper = File(copies.folder, "deeper/abc.mp4").apply {
            parentFile!!.mkdirs()
            writeText("deeper")
        }
        val partial = copy(".copy123.part")
        val project = repository.create("Opened", Format())
        val open = OpenProjects(repository, backgroundScope)
        open.acquire(project.id)!!

        open.release(project.id)

        assertTrue(elsewhere.exists())
        assertTrue(Files.isSymbolicLink(folderLink))
        assertTrue(Files.isSymbolicLink(fileLink))
        assertTrue(deeper.exists())
        assertTrue(partial.exists())
    }

    /**
     * Voiceovers (#41) follow the same rule: one an Undo unlinked goes, and one another project
     * links stays, also when that project links it as not recorded there (an imported project).
     */
    @Test
    fun aRecordingNoProjectLinksGoesAndALinkedOneStays() = runTest {
        recordings.folder.mkdirs()
        val undone = File(recordings.folder, "undone.m4a").apply { writeText("voice") }
        val imported = File(recordings.folder, "imported.m4a").apply { writeText("voice") }
        val other = repository.create("Imported", Format())
        repository.save(other.copy(media = listOf(linking("imported", imported))))
        val project = repository.create("Voiceover", Format())
        val open = OpenProjects(repository, backgroundScope)
        val session = open.acquire(project.id)!!
        session.edit { it.copy(media = listOf(linking("undone", undone, recorded = true))) }
        session.undo()

        open.release(project.id)

        assertFalse(undone.exists())
        assertTrue(imported.exists())
    }

    /**
     * Two projects closing at once, the first while its autosave is still being written: the
     * second reads the links only after the first has saved its last edits.
     */
    @Test
    fun aProjectClosingMeanwhileSavesBeforeTheLinksAreRead() = runTest {
        // Saves and the clean-up wait for this test to let them run.
        val disk = HeldDispatcher()
        val files = ProjectFiles(directory)
        val slow = ProjectRepository(files, NoIndex, { now }, disk, copies, recordings)
        val copy = copy("abc.mp4")
        files.write(Project(id = "first", name = "First"))
        files.write(Project(id = "second", name = "Second"))
        val open = OpenProjects(slow, backgroundScope)
        val step = {
            repeat(20) {
                runCurrent()
                disk.runHeld()
            }
        }
        val first = async { open.acquire("first")!! }
        launch { open.acquire("second") }
        step()
        val editing = first.await()
        editing.edit { it.copy(name = "Renamed") }
        // The autosave of the rename starts, and waits for the disk.
        advanceTimeBy(1_000)
        editing.edit { it.copy(media = listOf(linking("abc", copy))) }
        val closing = launch { open.release("first") }
        runCurrent()
        val last = launch { open.release("second") }
        runCurrent()

        step()

        assertTrue(closing.isCompleted && last.isCompleted)
        assertTrue(copy.exists())
        assertEquals(copy, copies.copyAt(files.read("first")!!.media.single().uri))
    }

    /** A voiceover (#41) goes with the last project that uses it. */
    @Test
    fun recordingsGoWithTheLastProjectUsingThem() = runTest {
        val recordings = folder.newFolder("recordings")
        val voice = File(recordings, "a.m4a").apply { writeText("voice") }
        val picked = File(recordings, "picked.m4a").apply { writeText("not recorded") }
        val project = repository.create("Voiceover", Format())
        repository.save(
            project.copy(
                media = listOf(
                    MediaAsset("a", voice.toURI().toString(), MediaKind.Audio, recorded = true),
                    MediaAsset("p", picked.toURI().toString(), MediaKind.Audio),
                ),
            ),
        )
        val copy = repository.duplicate(project.id, "Voiceover copy")!!

        repository.delete(project.id)
        // The copy still plays it.
        assertTrue(voice.exists())

        repository.delete(copy.id)
        assertFalse(voice.exists())
        // Media picked from the phone is never deleted.
        assertTrue(picked.exists())
    }

    /**
     * Clipra's copy of a shared item (#338) goes with the last project that uses it, however its
     * link is written, and media picked from the phone stays.
     */
    @Test
    fun sharedCopiesGoWithTheLastProjectUsingThem() = runTest {
        val copy = File(copies.folder, "abc.mp4").apply { writeText("copy") }
        val picked = folder.newFile("picked.mp4").apply { writeText("picked") }
        val project = repository.create("Shared", Format())
        repository.save(
            project.copy(
                media = listOf(
                    MediaAsset("abc", "file://${copy.absolutePath}", MediaKind.Video),
                    MediaAsset("p", picked.toURI().toString(), MediaKind.Video),
                ),
            ),
        )
        val duplicate = repository.duplicate(project.id, "Shared copy")!!
        // A third project links the same copy, written as File.toURI writes it.
        val other = repository.create("Same copy", Format())
        repository.save(
            other.copy(media = listOf(MediaAsset("abc", copy.toURI().toString(), MediaKind.Video))),
        )

        repository.delete(project.id)
        assertTrue(copy.exists())
        repository.delete(duplicate.id)
        assertTrue(copy.exists())

        repository.delete(other.id)
        assertFalse(copy.exists())
        assertTrue(picked.exists())
    }

    /**
     * Only a file directly inside the copies' folder is a copy: a project, here one imported from
     * a file, whose links point anywhere else (another project's document, a path that climbs out
     * of the folder, a folder inside it, a picked file) deletes none of them.
     */
    @Test
    fun aLinkOutsideTheCopiesFolderIsNeverDeleted() = runTest {
        val target = repository.create("Target", Format())
        val document = File(directory, "${target.id}/project.json")
        val deeper = File(copies.folder, "deeper/abc.mp4").apply {
            parentFile!!.mkdirs()
            writeText("deeper")
        }
        val picked = folder.newFile("picked.mp4").apply { writeText("picked") }
        val links = listOf(
            "file://${document.absolutePath}",
            "file://${copies.folder.absolutePath}/../projects/${target.id}/project.json",
            "file://${deeper.absolutePath}",
            picked.toURI().toString(),
        )
        val project = Project(
            id = "links",
            name = "Links",
            media = links.mapIndexed { i, link -> MediaAsset("m$i", link, MediaKind.Video) },
        )
        val imported = repository.import(ProjectJson().encode(project))

        repository.delete(imported.id)

        assertTrue(document.exists())
        assertEquals(target, repository.load(target.id))
        assertTrue(deeper.exists())
        assertTrue(picked.exists())
    }

    /**
     * A project made on Clipra Desktop opens here (#339). The file is the desktop's own: written
     * by its `ProjectJson` (`clipra-model`), with its media linked by a `file://` URI and named
     * by the desktop's fingerprint of the file, which `MediaInspector` computes the same
     * (`MediaInspectorTest.theFingerprintIsTheDesktops`).
     */
    @Test
    fun aProjectFileFromTheDesktopOpensWithItsMediaFoundByFingerprint() = runTest {
        val document = javaClass.getResource("/desktop-night-tram.json")!!.readText()

        val imported = repository.import(document)

        assertNotEquals("6f1c2a9e-0d4b-4c1e-9a7f-3b2d1e0c5a48", imported.id)
        assertEquals(imported, repository.load(imported.id))
        assertEquals(listOf("Night tram"), repository.observeRecent().first().map { it.name })
        assertEquals(AspectRatio.Landscape16x9, imported.format.ratio)
        assertEquals(FrameRate.Fps25, imported.format.frameRate)
        assertEquals(1_765_000_000_000, imported.createdAtMillis)
        val tram = imported.media.single()
        assertEquals(DESKTOP_TRAM_ID, tram.id)
        assertEquals("file:///home/ola/Wideo/tramwaj%20noc%C4%85.mp4", tram.uri)
        assertEquals("tramwaj nocą.mp4", tram.displayName)
        assertEquals(3_145_851, tram.sizeBytes)
        val video = imported.layers[0].clips.single()
        assertEquals(MediaRef(DESKTOP_TRAM_ID, 1_000_000, 7_000_000), video.source)
        assertEquals(listOf(Effect("warm", 0.6f)), video.effects)
        // The desktop's length of In (#332) is kept.
        assertEquals(300_000L, imported.layers[1].clips.single().animation?.enterUs)

        // Found on this phone: the same file has the same fingerprint, so only the link changes
        // and every clip comes back as the desktop left it.
        val found = tram.copy(uri = "content://media/picker/0/video/77")
        val session = repository.open(imported.id, backgroundScope)!!
        assertNull(session.edit(RelinkMedia(DESKTOP_TRAM_ID, found)))
        session.flush()
        val relinked = repository.load(imported.id)!!
        assertEquals(listOf(found), relinked.media)
        assertEquals(imported.layers, relinked.layers)
    }

    @Test
    fun theSameFileImportedTwiceGivesTwoProjects() = runTest {
        val document = javaClass.getResource("/desktop-night-tram.json")!!.readText()

        val first = repository.import(document)
        val second = repository.import(document)

        assertNotEquals(first.id, second.id)
        assertEquals(2, repository.observeRecent().first().size)
    }

    /** A project's own file, saved on this phone and taken back in, is the same project. */
    @Test
    fun aProjectSavedHereImportsAsItWas() = runTest {
        val project = repository.create("Lisbon weekend", Format(ratio = AspectRatio.Square1x1))
        val video = MediaAsset("v", "content://media/picker/0/video/42", MediaKind.Video)
        repository.save(project.copy(media = listOf(video)))
        val saved = repository.load(project.id)!!

        val imported = repository.import(ProjectJson().encode(saved))

        assertEquals(saved.copy(id = imported.id), imported)
    }

    /** Deleting an import never deletes a voiceover: it belongs to the project it came from. */
    @Test
    fun anImportedProjectOwnsNoRecordings() = runTest {
        val voice = File(folder.newFolder("recordings"), "a.m4a").apply { writeText("voice") }
        val project = repository.create("Voiceover", Format())
        val recording = MediaAsset("a", voice.toURI().toString(), MediaKind.Audio, recorded = true)
        val document = ProjectJson().encode(project.copy(media = listOf(recording)))

        val imported = repository.import(document)
        assertFalse(imported.media.single().recorded)
        repository.delete(imported.id)

        assertTrue(voice.exists())
    }

    @Test
    fun aFileFromANewerClipraIsRefused() = runTest {
        val document = javaClass.getResource("/desktop-night-tram.json")!!.readText()
            .replace("\"version\":1", "\"version\":99")

        assertThrows(ProjectJson.NewerVersionException::class.java) {
            runBlocking { repository.import(document) }
        }
        assertEquals(emptyList<ProjectSummary>(), repository.observeRecent().first())
    }

    @Test
    fun aFileThatIsNotAProjectIsRefused() = runTest {
        for (document in listOf("", "not json", "[]", "{}", "{\"name\":\"No id\"}")) {
            assertThrows(document, Exception::class.java) {
                runBlocking { repository.import(document) }
            }
        }
        assertEquals(emptyList<ProjectSummary>(), repository.observeRecent().first())
    }

    /** Ids name files in the caches, so one that is a path would write outside them. */
    @Test
    fun idsThatAreNotPlainNamesAreRefused() = runTest {
        val project = repository.create("Paths", Format())
        val clip = Clip(id = "c1", type = ClipType.Video, startUs = 0, durationUs = 1_000_000)
        val unsafe = listOf(
            project.copy(media = listOf(MediaAsset("../../files/x", "file:///x", MediaKind.Video))),
            project.copy(layers = listOf(Layer("L1", clips = listOf(clip.copy(id = "a/b"))))),
            project.copy(
                layers = listOf(
                    Layer("L1", clips = listOf(clip.copy(source = MediaRef("..", 0, 1)))),
                ),
            ),
        )
        for (document in unsafe.map { ProjectJson().encode(it) }) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.import(document) }
            }
        }
        assertEquals(listOf(project.id), repository.observeRecent().first().map { it.id })
    }

    /** A file in the copies' folder, as the importer leaves a copy there. */
    private fun copy(name: String) = File(copies.folder, name).apply { writeText(name) }

    /** Media linking [file], written as `File.toURI` writes it. */
    private fun linking(id: String, file: File, recorded: Boolean = false) =
        MediaAsset(id, file.toURI().toString(), MediaKind.Audio, recorded = recorded)

    /** Home's index, which the clean-up doesn't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }

    /** A disk that writes only when the test lets it: holds its work until [runHeld]. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(held) { held.addLast(block) }
        }

        /** Runs what was held, in the order it came, and what it hands over meanwhile. */
        fun runHeld() {
            while (true) {
                val next = synchronized(held) { held.removeFirstOrNull() } ?: return
                next.run()
            }
        }
    }

    private companion object {
        /** The desktop's fingerprint of the tram video in `desktop-night-tram.json`. */
        const val DESKTOP_TRAM_ID =
            "5da8c3c3b345dea82b32236150c8894d2036912181cbae24241dc88f0e28d985"
    }
}
