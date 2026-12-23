package tech.idct.clipra.feature.export

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The export notification's tap is not the one of Clipra's grouped notifications (#426). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OpenExportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** A library module has no launcher activity, so the test adds one, as the app declares. */
    @Before
    fun addLauncher() {
        val launcher = ComponentName(context.packageName, "tech.idct.clipra.MainActivity")
        val packages = shadowOf(context.packageManager)
        packages.addActivityIfNotPresent(launcher)
        packages.addIntentFilterForActivity(
            launcher,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    /** The tap Android makes, in the app's name, for the app's grouped notifications. */
    private fun groupTap(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        context.packageManager.getLaunchIntentForPackage(context.packageName)!!,
        PendingIntent.FLAG_IMMUTABLE,
    )

    @Test
    fun theExportTapMadeAfterTheGroupTapStaysApart() {
        val group = groupTap()
        val export = ExportService.openExport(context)

        assertApart(group, export)
    }

    @Test
    fun theExportTapMadeBeforeTheGroupTapStaysApart() {
        val export = ExportService.openExport(context)
        val group = groupTap()

        assertApart(group, export)
    }

    private fun assertApart(group: PendingIntent, export: PendingIntent) {
        assertNotEquals(group, export)
        assertFalse(shadowOf(group).savedIntent.hasExtra(ExportService.EXTRA_OPEN))
        assertEquals(
            ExportService.OPEN_EXPORT,
            shadowOf(export).savedIntent.getStringExtra(ExportService.EXTRA_OPEN),
        )
    }
}
