package tech.idct.clipra.feature.captions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.idct.clipra.core.models.openApp

/** A tap on the Auto captions notification opens Clipra as it was left (#423). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TranscriptionNotificationTest {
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

    private fun tap() = TranscriptionWorker.notification(context, 0).contentIntent

    @Test
    fun theNotificationOpensTheLauncherActivity() {
        val tap = tap()
        assertNotNull("The notification has no content intent", tap)
        assertTrue(shadowOf(tap).isActivity)
        assertTrue(tap.isImmutable)
        val intent = shadowOf(tap).savedIntent
        assertEquals(launcher, intent.component)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test
    fun itOpensClipraAsTheModelDownloadsDoes() {
        assertEquals(openApp(context), tap())
    }
}
