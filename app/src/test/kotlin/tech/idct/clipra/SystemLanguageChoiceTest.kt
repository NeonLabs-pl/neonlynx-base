package tech.idct.clipra

import android.app.Application
import android.app.LocaleManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppLocalesMetadataHolderService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A language chosen on Android's per-app page before Clipra's first start (#367) outlives
 * AppCompat's one-time sync, and a language AppCompat stored on Android 12 or earlier is still
 * handed to the system after an update to 13. Each test calls the guard as
 * [ClipraApplication.onCreate] does, then AppCompat's own sync as its first `attachBaseContext`
 * runs it, with no activity registered yet.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class SystemLanguageChoiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val holder = ComponentName(context, AppLocalesMetadataHolderService::class.java)

    @Test
    fun aChoiceOnTheSystemPageOutlivesAppCompatsSync() {
        systemLocales = "pl"

        keepTheSystemsLanguageChoice(context)
        val marked = holderState()
        // Android stops an app whose component state changes, unless told not to (#369): a
        // first start after a choice on the system page would otherwise end at once.
        assertEquals(
            PackageManager.DONT_KILL_APP,
            shadowOf(context.packageManager).getComponentEnabledSettingFlags(holder),
        )
        syncAsAppCompatDoes()

        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, marked)
        assertEquals("pl", systemLocales)
    }

    @Test
    fun aLanguageAppCompatStoredBefore13IsStillHandedOver() {
        storeAsAppCompatDoes("pl")

        keepTheSystemsLanguageChoice(context)
        val marked = holderState()
        syncAsAppCompatDoes()

        assertNotEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, marked)
        assertEquals("pl", systemLocales)
    }

    /** Below 13 the mark stays off, so AppCompat hands its stored language over after an update. */
    @Test
    @Config(sdk = [29])
    fun below13TheMarkIsLeftForTheUpdate() {
        storeAsAppCompatDoes("pl")

        keepTheSystemsLanguageChoice(context)

        assertNotEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, holderState())
    }

    @Test
    fun withNothingChosenTheSyncIsLeftToAppCompat() {
        keepTheSystemsLanguageChoice(context)
        val marked = holderState()
        syncAsAppCompatDoes()

        assertNotEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, marked)
        assertEquals("", systemLocales)
    }

    private fun holderState() = context.packageManager.getComponentEnabledSetting(holder)

    /** The system's per-app language list, as `cmd locale get-app-locales` reads it. */
    private var systemLocales: String
        get() = context.getSystemService(LocaleManager::class.java)
            .applicationLocales.toLanguageTags()
        set(tags) {
            context.getSystemService(LocaleManager::class.java).applicationLocales =
                LocaleList.forLanguageTags(tags)
        }

    /** The file androidx.core's AppLocalesStorageHelper writes on Android 12 and earlier. */
    private fun storeAsAppCompatDoes(tags: String) {
        context.openFileOutput(
            "androidx.appcompat.app.AppCompatDelegate.application_locales_record_file",
            Context.MODE_PRIVATE,
        ).use {
            it.write(
                (
                    "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" +
                        "<locales application_locales=\"$tags\" />\n"
                    ).toByteArray(),
            )
        }
    }

    /**
     * AppCompat's one-time sync, the task its first `attachBaseContext` queues on Android 13 and
     * later. This is AppCompat's private method: a NoSuchMethodException here after an AppCompat
     * update means the guard in SystemLanguageChoice.kt needs checking again.
     */
    private fun syncAsAppCompatDoes() {
        AppCompatDelegate::class.java
            .getDeclaredMethod("syncLocalesToFramework", Context::class.java)
            .apply { isAccessible = true }
            .invoke(null, context)
    }
}
