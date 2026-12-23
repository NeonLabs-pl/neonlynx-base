package tech.idct.clipra.core.models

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A tap on the model download's notification opens Clipra as it was left (#423). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OpenAppTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val launcher = ComponentName(context.packageName, "tech.idct.clipra.MainActivity")

    /** A library module has no launcher activity, so the test adds one, as the app declares. */
    @Before
    fun addLauncher() {
        val packages = shadowOf(context.packageManager)
        packages.addActivityIfNotPresent(launcher)
        packages.addIntentFilterForActivity(
            launcher,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
    }

    private fun downloadTap(): PendingIntent {
        val tap = ModelDownloadWorker.notification(context, ModelCatalog.whisperBase, 0)
            .contentIntent
        assertNotNull("The notification has no content intent", tap)
        return tap
    }

    @Test
    fun theDownloadNotificationOpensTheLauncherActivity() {
        val tap = downloadTap()
        assertTrue(shadowOf(tap).isActivity)
        assertTrue(tap.isImmutable)
        val intent = shadowOf(tap).savedIntent
        assertEquals(launcher, intent.component)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test
    fun itIsNotTheExportNotificationsPendingIntent() {
        // Made as ExportService makes its own, which the download must neither take nor replace.
        val export = PendingIntent.getActivity(
            context,
            0,
            context.packageManager.getLaunchIntentForPackage(context.packageName)!!
                .putExtra("tech.idct.clipra.OPEN", "export")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val tap = downloadTap()
        assertNotEquals(export, tap)
        assertFalse(shadowOf(tap).savedIntent.hasExtra("tech.idct.clipra.OPEN"))
    }

    @Test
    fun itsIntentMatchesTheLaunchersOwn() {
        val fromLauncher = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(launcher)
        assertTrue(fromLauncher.filterEquals(shadowOf(downloadTap()).savedIntent))
    }
}
