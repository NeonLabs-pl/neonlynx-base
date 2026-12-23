package tech.idct.clipra

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import tech.idct.clipra.core.engine.export.ExportManager
import tech.idct.clipra.core.engine.export.ExportState
import tech.idct.clipra.core.engine.export.SavedExtra
import tech.idct.clipra.core.model.export.ExportExtra
import tech.idct.clipra.core.model.export.ExportSettings
import tech.idct.clipra.feature.export.ExportProgressViewModel
import tech.idct.clipra.feature.export.ExportService

/**
 * The export screens after Android ended Clipra, or only its activity, and brought them back
 * (#433), and what a tap on the export notification then opens, through the real activity.
 *
 * Robolectric can't render, so an export made here fails. The other states are put into the
 * [ExportManager] by reflection. Both activities share that one manager, so ending the process as
 * well means clearing it.
 */
@RunWith(AndroidJUnit4::class)
// A phone tall enough for the whole Saved screen, Clipra Pro's card included.
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ExportScreenRestoreTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var activity: ActivityController<MainActivity>

    private val exports: ExportManager get() = activity.get().exports

    /** The editor's preview goes with its test: left alive, it can block the next one for good. */
    @After
    fun endActivity() {
        activity.pause().stop().destroy()
    }

    @Test
    fun anEndedExportIsNotStartedAgainAfterAndroidEndedClipra() {
        exportToGallery()

        restore { endProcess() }

        waitFor("screen:Editor")
        settle()
        assertEquals(ExportState.Idle, exports.state.value)
        assertGone("screen:ExportProgress")
    }

    @Test
    fun exportingOpenedByATapClosesAfterAndroidEndedClipra() {
        startAtHome()
        put(running)
        tap()
        waitFor("screen:ExportProgress")

        restore { endProcess() }

        waitFor("screen:Main")
        settle()
        assertGone("screen:ExportProgress")
    }

    @Test
    fun savedComesBackWithItsVideoAfterAndroidEndedClipra() {
        openSaved(
            first.copy(
                extras = listOf(SavedExtra(ExportExtra.Cover, "first.jpg", "content://media/2")),
                leftOutClips = 2,
            ),
        )

        restore { endProcess() }

        waitFor("screen:ExportDone")
        compose.onNodeWithText("first.mp4").assertExists()
        compose.onNodeWithText("first.jpg", substring = true).assertExists()
        compose.onNodeWithTag("saved-left-out").assertExists()
        back()
        waitFor("screen:Main")
        assertGone("screen:ExportDone")
    }

    @Test
    fun cancelLeavesTheEditorOpen() {
        openEditor()
        put(running)
        tap()
        waitFor("screen:ExportProgress")

        compose.onNodeWithTag("cancel").performClick()

        waitFor("screen:Editor")
        settle()
        compose.onNodeWithTag("screen:Editor").assertExists()
    }

    @Test
    fun aFailedExportIsStillShownAfterOnlyTheActivityEnded() {
        exportToGallery()
        val failed = exports.state.value

        restore()

        waitFor("failure")
        settle()
        assertSame(failed, exports.state.value)
    }

    @Test
    fun aRunningExportIsStillShownAfterOnlyTheActivityEnded() {
        startAtHome()
        put(running)
        tap()
        waitFor("screen:ExportProgress")

        restore()

        waitFor("percent")
        settle()
        compose.onNodeWithTag("percent").assertTextEquals("50%")
        assertSame(running, exports.state.value)
    }

    @Test
    fun theScreenIndexKeepsBothExportScreensOpen() {
        startAtHome()
        compose.onNodeWithTag("home").performScrollToNode(hasTestTag("link:BoardIndex"))
        compose.onNodeWithTag("link:BoardIndex").performClick()

        openFromIndex("index:ExportProgress", "screen:ExportProgress")
        back()
        openFromIndex("index:ExportDone", "placeholder:ExportDone")
    }

    @Test
    fun aFinishedExportOnExportingShowsItsVideoAfterOnlyTheActivityEnded() {
        exportToGallery()
        put(first)

        restore()

        waitFor("screen:ExportDone")
        compose.onNodeWithText("first.mp4").assertExists()
        settle()
        assertEquals(ExportState.Idle, exports.state.value)
    }

    @Test
    fun aTapOnAVideoAlreadySeenOpensNothing() {
        openSaved(first)

        tap()
        settle()
        back()

        waitFor("screen:Main")
        assertGone("screen:ExportDone")
        tap()
        settle()
        compose.onNodeWithTag("screen:Main").assertExists()
        assertGone("screen:ExportDone")
        assertGone("screen:ExportProgress")
    }

    @Test
    fun aTapUnderClipraProBringsSavedToTheFront() {
        openSaved(first)
        compose.onNodeWithText("Export without ads next time").performClick()
        waitFor("screen:Pro")

        tap()

        waitFor("screen:ExportDone")
        settle()
        assertGone("screen:Pro")
        compose.onNodeWithText("first.mp4").assertExists()
    }

    @Test
    fun aSecondFinishedExportOpensOverTheFirst() {
        openSaved(first)
        put(second)

        tap()

        waitForText("second.mp4")
        back()
        waitForText("first.mp4")
        back()
        waitFor("screen:Main")
        assertGone("screen:ExportDone")
    }

    @Test
    fun closingSavedKeepsTheNextFinishedExport() {
        openSaved(first)
        put(second)

        back()
        waitFor("screen:Main")
        settle()
        tap()

        waitForText("second.mp4")
    }

    @Test
    fun anExportFinishedWhileTheActivityWasGoneWaitsForTheTap() {
        openSaved(first)

        restore { put(second) }

        waitForText("first.mp4")
        settle()
        tap()
        waitForText("second.mp4")
    }

    @Test
    fun exportingClosesWhenAnotherTaskHasShownItsVideo() {
        openEditor()
        put(running)
        tap()
        waitFor("screen:ExportProgress")

        activity.pause().stop()
        put(first)
        put(ExportState.Idle)
        activity.restart().start().resume()

        waitFor("screen:Editor")
        settle()
        assertGone("screen:ExportProgress")
        compose.onNodeWithTag("screen:Editor").assertExists()
    }

    @Test
    fun exportingStaysWhileItsExportRunsInTheBackground() {
        startAtHome()
        put(running)
        tap()
        waitFor("screen:ExportProgress")

        activity.pause().stop()
        activity.restart().start().resume()

        settle()
        compose.onNodeWithTag("percent").assertTextEquals("50%")
    }

    /** A result nobody watched is not this export's: the new screen must not close for it. */
    @Test
    fun aNewExportingScreenDoesNotTakeTheLastResultForItsOwn() {
        startAtHome()
        put(first)

        val store = ViewModelStore()
        compose.runOnUiThread {
            val extras = MutableCreationExtras(activity.get().defaultViewModelCreationExtras)
            extras[DEFAULT_ARGS_KEY] = Bundle().apply { putString("projectId", "p") }
            val screen = ViewModelProvider
                .create(store, activity.get().defaultViewModelProviderFactory, extras)
                .get(ExportProgressViewModel::class)

            assertFalse(screen.shownElsewhere)
            store.clear()
        }
    }

    /** Starts Clipra, skips onboarding and stops on the projects. */
    private fun startAtHome() {
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitFor("screen:Onboarding")
        compose.onNodeWithTag("onboarding-skip").performClick()
        waitFor("screen:Main")
        compose.waitForIdle()
    }

    /** A new project from a text card, so it has a length to export, in the editor. */
    private fun openEditor() {
        startAtHome()
        compose.onNodeWithText("Text card").performClick()
        waitFor("create-project")
        compose.onNodeWithTag("create-project").performClick()
        waitFor("text-done")
        compose.onNodeWithTag("text-done").performClick()
        waitFor("screen:Editor")
        compose.waitForIdle()
    }

    /** Export to Gallery, to the end of the export, which fails here. */
    private fun exportToGallery() {
        openEditor()
        compose.onNodeWithTag("export").performClick()
        waitFor("screen:Export")
        compose.onNodeWithText("Export to Gallery").performClick()
        waitFor("failure")
    }

    /** Saved to Gallery over the projects, opened by the tap on [done]'s notification. */
    private fun openSaved(done: ExportState.Done) {
        startAtHome()
        put(done)
        tap()
        waitForText(done.fileName)
    }

    private fun openFromIndex(card: String, screen: String) {
        waitFor("index")
        compose.onNodeWithTag("index").performScrollToNode(hasTestTag(card))
        compose.onNodeWithTag(card).performClick()
        waitFor(screen)
        settle()
        compose.onNodeWithTag(screen).assertExists()
    }

    /**
     * Android ends the activity, keeping its saved state, and later starts a new one from it.
     * [whileGone] is what happens in between.
     */
    private fun restore(whileGone: () -> Unit = {}) {
        val state = Bundle()
        activity.pause().stop().saveInstanceState(state).destroy()
        whileGone()
        activity = Robolectric.buildActivity(MainActivity::class.java).setup(throughParcel(state))
    }

    /** The saved state as another process gets it. */
    private fun throughParcel(state: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(state)
            parcel.setDataPosition(0)
            return parcel.readBundle(MainActivity::class.java.classLoader)!!
        } finally {
            parcel.recycle()
        }
    }

    /** A new process has a manager with no export. */
    private fun endProcess() {
        exports.cancel()
        exports.dismiss()
    }

    private fun put(state: ExportState) {
        val field = ExportManager::class.java.getDeclaredField("mutableState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(exports) as MutableStateFlow<ExportState>
        compose.runOnUiThread { flow.value = state }
    }

    /** A tap on the export notification. */
    private fun tap() {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(ExportService.EXTRA_OPEN, ExportService.OPEN_EXPORT)
        compose.runOnUiThread { activity.newIntent(intent) }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { activity.get().onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    /** Gives a screen half a second to do what it should not. */
    private fun settle() {
        compose.waitForIdle()
        Thread.sleep(SETTLE_MS)
        compose.waitForIdle()
    }

    private fun waitFor(tag: String) {
        compose.waitUntil(WAIT_MS) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Waits until the screen with [text] is the only Saved screen left. */
    private fun waitForText(text: String) {
        compose.waitUntil(WAIT_MS) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("screen:ExportDone").fetchSemanticsNodes().size == 1
        }
    }

    private fun assertGone(tag: String) {
        compose.onNodeWithTag(tag).assertDoesNotExist()
    }

    private val running = ExportState.Running(
        projectId = "p",
        projectName = "Lisbon",
        fileName = "lisbon.mp4",
        settings = ExportSettings(),
        width = 1080,
        height = 1920,
        progress = 0.5f,
        framesTotal = 90,
        paused = false,
        secondsLeft = null,
    )

    private val first = done("first.mp4")

    private val second = done("second.mp4")

    private fun done(fileName: String) = ExportState.Done(
        projectId = "p",
        uri = "content://media/external/video/media/1",
        fileName = fileName,
        sizeBytes = 1_000,
        durationUs = 3_000_000,
        settings = ExportSettings(),
        width = 1080,
        height = 1920,
    )

    private companion object {
        const val WAIT_MS = 10_000L
        const val SETTLE_MS = 500L
    }
}
