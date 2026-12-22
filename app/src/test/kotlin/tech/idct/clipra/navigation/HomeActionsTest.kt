package tech.idct.clipra.navigation

import android.content.Context
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.feature.editor.EditorRoute
import tech.idct.clipra.feature.home.MainRoute

/**
 * Where Home's buttons lead (#339, #383), through a real [NavHostController]: a test of a
 * narrower helper that only wraps `navigate` would still pass if `onOpenImportedProject` were
 * dropped from [tech.idct.clipra.feature.home.HomeActions] altogether, since Home falls back to
 * `onOpenProject` then. This builds the whole [homeActions] instead.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class HomeActionsTest {
    private lateinit var navigation: NavHostController

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        navigation = NavHostController(context)
        navigation.navigatorProvider.addNavigator(ComposeNavigator())
        navigation.graph = navigation.createGraph(startDestination = MainRoute) {
            composable<MainRoute> {}
            composable<EditorRoute> {}
        }
    }

    @Test
    fun anImportedProjectOpensTheEditorOnTheMissingMediaSheet() {
        homeActions(navigation).onOpenImportedProject("imported")

        assertEquals(
            EditorRoute("imported", findMissing = true),
            navigation.currentBackStackEntry!!.toRoute<EditorRoute>(),
        )
    }

    @Test
    fun openingARecentProjectDoesNotAskToFindMissingMedia() {
        homeActions(navigation).onOpenProject("recent")

        assertEquals(
            EditorRoute("recent"),
            navigation.currentBackStackEntry!!.toRoute<EditorRoute>(),
        )
    }
}
