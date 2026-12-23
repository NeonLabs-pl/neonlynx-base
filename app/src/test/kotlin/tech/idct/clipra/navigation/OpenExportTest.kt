package tech.idct.clipra.navigation

import android.content.Context
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.engine.export.ExportFailure
import tech.idct.clipra.core.engine.export.ExportState
import tech.idct.clipra.core.model.export.ExportSettings
import tech.idct.clipra.feature.editor.EditorRoute
import tech.idct.clipra.feature.export.ExportDoneRoute
import tech.idct.clipra.feature.export.ExportProgressRoute
import tech.idct.clipra.feature.home.MainRoute
import tech.idct.clipra.monetization.ProRoute

/** Where a tap on the export notification leads (#431), from the editor open over Home. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OpenExportTest {
    private lateinit var navigation: NavHostController

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        navigation = NavHostController(context)
        navigation.navigatorProvider.addNavigator(ComposeNavigator())
        navigation.graph = navigation.createGraph(startDestination = MainRoute) {
            composable<MainRoute> {}
            composable<EditorRoute> {}
            composable<ExportProgressRoute> {}
            composable<ExportDoneRoute> {}
            composable<ProRoute> {}
        }
        navigation.navigate(EditorRoute("p"))
    }

    @Test
    fun withNoExportTheTapStaysWhereItWas() {
        navigation.openExport(ExportState.Idle)

        assertInTheEditor()
    }

    @Test
    fun aRunningFailedOrFinishedExportOpensItsScreen() {
        for (state in listOf(running, failed, done)) {
            navigation.openExport(state)

            assertEquals(ExportProgressRoute(), progressScreen().toRoute<ExportProgressRoute>())
            navigation.popBackStack()
            assertInTheEditor()
        }
    }

    @Test
    fun anOpenProgressScreenIsNotOpenedASecondTime() {
        navigation.navigate(ExportProgressRoute("p"))

        navigation.openExport(running)

        progressScreen()
        navigation.popBackStack()
        assertInTheEditor()
    }

    @Test
    fun anExportWaitingOpensOverTheSavedScreen() {
        navigation.navigate(ExportDoneRoute)
        val saved = entry().id

        for (state in listOf(running, failed, done)) {
            navigation.openExport(state)

            progressScreen()
            navigation.popBackStack()
            assertEquals(saved, entry().id)
        }
    }

    @Test
    fun withNoExportTheSavedScreenComesToTheFront() {
        navigation.navigate(ExportDoneRoute)
        val saved = entry().id

        navigation.openExport(ExportState.Idle)

        assertEquals(saved, entry().id)
        navigation.navigate(ProRoute)

        navigation.openExport(ExportState.Idle)

        assertEquals(saved, entry().id)
        navigation.popBackStack()
        assertInTheEditor()
    }

    /** A new screen, which goes on to the saved video without an ad. */
    @Test
    fun aProgressScreenOfAFinishedExportIsReplaced() {
        navigation.navigate(ExportProgressRoute("p"))
        val old = entry().id

        navigation.openExport(done)

        assertNotEquals(old, progressScreen().id)
        navigation.popBackStack()
        assertInTheEditor()
    }

    private fun entry(): NavBackStackEntry = navigation.currentBackStackEntry!!

    private fun progressScreen(): NavBackStackEntry = entry().also {
        assertTrue(it.destination.hasRoute<ExportProgressRoute>())
    }

    // Not toRoute<EditorRoute>(): that also decodes a progress screen with a project id.
    private fun assertInTheEditor() {
        assertTrue(entry().destination.hasRoute<EditorRoute>())
    }

    private val settings = ExportSettings()

    private val running = ExportState.Running(
        projectId = "p",
        projectName = "Lisbon",
        fileName = "Lisbon.mp4",
        settings = settings,
        width = 1080,
        height = 1920,
        progress = 0.5f,
        framesTotal = 90,
        paused = false,
        secondsLeft = null,
    )

    private val failed = ExportState.Failed("p", ExportFailure.Storage)

    private val done = ExportState.Done(
        projectId = "p",
        uri = "content://media/external/video/media/1",
        fileName = "Lisbon.mp4",
        sizeBytes = 1_000,
        durationUs = 3_000_000,
        settings = settings,
        width = 1080,
        height = 1920,
    )
}
