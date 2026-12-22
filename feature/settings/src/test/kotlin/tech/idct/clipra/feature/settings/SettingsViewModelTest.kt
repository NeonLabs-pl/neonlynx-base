package tech.idct.clipra.feature.settings

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.os.LocaleListCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.idct.clipra.core.data.settings.SettingsRepository
import tech.idct.clipra.core.engine.export.ExportManager
import tech.idct.clipra.core.engine.media.Cutouts
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.Stabilizer
import tech.idct.clipra.core.engine.media.VoiceCleaner
import tech.idct.clipra.core.models.ModelManager
import tech.idct.clipra.core.models.ModelStore
import tech.idct.clipra.monetization.Entitlement
import tech.idct.clipra.monetization.ads.AdConsent
import tech.idct.clipra.monetization.ads.ConsentGateway
import tech.idct.clipra.monetization.billing.BillingGateway
import tech.idct.clipra.monetization.billing.LaunchResult
import tech.idct.clipra.monetization.billing.ProStore
import tech.idct.clipra.monetization.billing.PurchaseUpdate
import tech.idct.clipra.monetization.billing.PurchaseVerifier
import tech.idct.clipra.monetization.billing.StorePurchase
import java.io.File

/**
 * Settings' language (#337) through the real view model, with a fake in place of AppCompat:
 * the state shows the stored choice, and each choice is handed to the store as a locale list,
 * the phone's language as the empty one.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SettingsViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val models = mutableListOf<SettingsViewModel>()

    /** The language store as AppCompat keeps it, with every list set on it, as tags. */
    private class FakeLanguages(var current: LocaleListCompat) : AppLanguages {
        val set = mutableListOf<String>()

        override fun get(): LocaleListCompat = current

        override fun set(locales: LocaleListCompat) {
            set += locales.toLanguageTags()
            current = locales
        }
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        scope.cancel()
    }

    @Test
    fun theStoredLanguageIsShown() {
        val model = settings(FakeLanguages(LocaleListCompat.forLanguageTags("pl")))
        model.awaitLanguage(AppLanguage.Polish)
    }

    @Test
    fun eachChoiceIsHandedToTheStore() {
        val languages = FakeLanguages(LocaleListCompat.getEmptyLocaleList())
        val model = settings(languages)
        model.awaitLanguage(AppLanguage.System)

        model.setLanguage(AppLanguage.Polish)
        model.awaitLanguage(AppLanguage.Polish)
        model.setLanguage(AppLanguage.English)
        model.awaitLanguage(AppLanguage.English)
        model.setLanguage(AppLanguage.System)
        model.awaitLanguage(AppLanguage.System)

        assertEquals(listOf("pl", "en", ""), languages.set)
    }

    /** Android 13's per-app language page can change it while Settings' view model lives. */
    @Test
    fun aLanguageChosenElsewhereIsReadAgain() {
        val languages = FakeLanguages(LocaleListCompat.getEmptyLocaleList())
        val model = settings(languages)
        model.awaitLanguage(AppLanguage.System)

        languages.current = LocaleListCompat.forLanguageTags("en-GB")
        model.readLanguage()
        model.awaitLanguage(AppLanguage.English)
        assertEquals(emptyList<String>(), languages.set)
    }

    /**
     * Through the real destination (#337, #369): a tap on the segmented control hands the
     * choice on through [SettingsNavigationActions]'s `onLanguage`, and a new composition (as
     * the one after Android's per-app language page recreates the activity) reads a choice made
     * elsewhere again, through the destination's own `LaunchedEffect`.
     */
    @Test
    fun theDestinationAppliesAndRereadsTheLanguage() {
        val languages = FakeLanguages(LocaleListCompat.getEmptyLocaleList())
        val model = settings(languages)
        val actions = SettingsNavigationActions(
            onBack = {},
            onPro = {},
            onModels = {},
            onLicenses = {},
            onLicense = {},
            onAbout = {},
        )
        var shown by mutableStateOf(true)
        compose.setContent { if (shown) SettingsDestination(actions, model) }

        compose.onNodeWithText("Polski").performClick()
        assertEquals(listOf("pl"), languages.set)

        // Leaving Settings and coming back, as a recreation by the system's per-app language
        // page does: the destination must read the language again on its own, not only when
        // told to.
        languages.current = LocaleListCompat.forLanguageTags("en")
        shown = false
        compose.waitForIdle()
        shown = true
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("English").assertIsSelected() }.isSuccess
        }
    }

    /** The view model as Settings gets it, its state collected as the screen collects it. */
    private fun settings(languages: AppLanguages): SettingsViewModel {
        val cache = MediaCache(folder.newFolder("cache"))
        val store = ModelStore(folder.newFolder("models"))
        val settings = SettingsRepository(store("settings"))
        val entitlement = object : Entitlement {
            override val isPro: Flow<Boolean> = flowOf(false)
        }
        val model = SettingsViewModel(
            context = context,
            settings = settings,
            cache = cache,
            proStore = ProStore(
                NoBilling,
                PurchaseVerifier("", trustUnsigned = true),
                store("pro"),
                scope,
            ),
            consent = AdConsent(NoConsent, entitlement),
            exports = ExportManager(
                context,
                cache,
                VoiceCleaner(context, cache, store),
                Cutouts(context, cache),
                Stabilizer(context, cache),
            ),
            models = ModelManager(context, store, settings),
            languages = languages,
        )
        models += model
        model.viewModelScope.launch { model.state.collect {} }
        return model
    }

    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(folder.root, "$name.preferences_pb")
    }

    /** Runs the main looper until the state shows [language], while the work elsewhere ends. */
    private fun SettingsViewModel.awaitLanguage(language: AppLanguage) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (state.value.language == language) return
            Thread.sleep(10)
        }
        assertEquals(language, state.value.language)
    }

    private object NoBilling : BillingGateway {
        override val updates: Flow<PurchaseUpdate> = emptyFlow()

        override suspend fun queryPurchases(): List<StorePurchase>? = null

        override suspend fun proPrice(): String? = null

        override suspend fun launchPurchase(activity: Activity) = LaunchResult.Unavailable

        override suspend fun acknowledge(token: String) = false
    }

    private object NoConsent : ConsentGateway {
        override suspend fun update(activity: Activity) = false

        override suspend fun showFormIfRequired(activity: Activity) = Unit

        override suspend fun showPrivacyOptions(activity: Activity) = Unit

        override val canRequestAds = false
        override val privacyOptionsRequired = false
    }
}
