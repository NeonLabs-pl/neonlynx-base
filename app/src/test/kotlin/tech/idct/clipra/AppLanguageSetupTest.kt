package tech.idct.clipra

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppLocalesMetadataHolderService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * The app's language set-up (#337, #369): the activity's AppCompat theme, its AppCompatActivity
 * base, the holder service that keeps a choice made in Settings on Android 10 to 12, and the
 * generated locale config Android 13's per-app language page reads. No test reached any of
 * these lines before (#369); each one here goes red on its own when the line behind it is
 * undone.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class AppLanguageSetupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theActivityUsesAppCompatsTheme() {
        val info = context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0,
        )
        val attributes = ContextThemeWrapper(context, info.themeResource)
            .obtainStyledAttributes(androidx.appcompat.R.styleable.AppCompatTheme)
        assertTrue(
            attributes.hasValue(androidx.appcompat.R.styleable.AppCompatTheme_windowActionBar),
        )
    }

    @Test
    fun theActivityIsAnAppCompatActivity() {
        assertTrue(AppCompatActivity::class.java.isAssignableFrom(MainActivity::class.java))
    }

    @Test
    fun theHolderServiceAutoStoresTheChoice() {
        val info = context.packageManager.getServiceInfo(
            ComponentName(context, AppLocalesMetadataHolderService::class.java),
            PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS,
        )
        assertTrue(info.metaData.getBoolean("autoStoreLocales"))
    }

    @Test
    fun theGeneratedLocaleConfigListsEnglishAndPolishWithEnglishDefault() {
        val id = context.resources.getIdentifier(
            "_generated_res_locale_config",
            "xml",
            context.packageName,
        )
        val parser = context.resources.getXml(id)
        val locales = mutableListOf<String>()
        var defaultLocale: String? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "locale-config" ->
                        defaultLocale = parser.getAttributeValue(ANDROID_NS, "defaultLocale")

                    "locale" -> locales += parser.getAttributeValue(ANDROID_NS, "name")
                }
            }
            event = parser.next()
        }
        assertEquals(listOf("en", "pl"), locales)
        assertEquals("en", defaultLocale)
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
