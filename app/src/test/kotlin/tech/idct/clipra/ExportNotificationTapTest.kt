package tech.idct.clipra

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.export.ExportSettings
import tech.idct.clipra.feature.export.ExportService

/**
 * A tap on the export notification (#431), through the real activity: it opens the export's
 * screen only when [MainActivity] has an export to show.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ExportNotificationTapTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val tap = Intent(context, MainActivity::class.java)
        .putExtra(ExportService.EXTRA_OPEN, ExportService.OPEN_EXPORT)

    @Test
    fun aTapThatStartsClipraWithNoExportOpensNoExportScreen() {
        start(tap)

        compose.onNodeWithTag("screen:Onboarding").assertExists()
        compose.onNodeWithTag("screen:ExportProgress").assertDoesNotExist()
    }

    @Test
    fun aTapWhileAnExportRunsOpensItsScreen() {
        val controller = start(Intent(context, MainActivity::class.java))
        val exports = controller.get().exports

        compose.runOnUiThread {
            exports.start(Project(id = "p", name = "Lisbon"), ExportSettings())
            controller.newIntent(tap)
        }

        waitFor("screen:ExportProgress")
        compose.runOnUiThread { exports.cancel() }
    }

    /** Starts the activity with [intent] and waits for the first run's onboarding. */
    private fun start(intent: Intent): ActivityController<MainActivity> {
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        waitFor("screen:Onboarding")
        compose.waitForIdle()
        return controller
    }

    private fun waitFor(tag: String) {
        compose.waitUntil(START_MS) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private companion object {
        const val START_MS = 10_000L
    }
}
