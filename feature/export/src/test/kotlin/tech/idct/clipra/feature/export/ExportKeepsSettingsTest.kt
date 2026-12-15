package tech.idct.clipra.feature.export

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.data.project.ProjectSession
import tech.idct.clipra.core.data.settings.SettingsRepository
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.model.edit.DeleteClip
import tech.idct.clipra.core.model.edit.SetLayerHidden
import tech.idct.clipra.core.model.export.CaptionMode
import tech.idct.clipra.core.model.export.ExportExtra
import tech.idct.clipra.core.model.export.ExportQuality
import tech.idct.clipra.core.model.export.ExportSettings
import tech.idct.clipra.monetization.Entitlement
import tech.idct.clipra.monetization.ads.AdConsent
import tech.idct.clipra.monetization.ads.AdsGateway
import tech.idct.clipra.monetization.ads.ConsentGateway
import tech.idct.clipra.monetization.ads.ExportAds
import tech.idct.clipra.monetization.billing.BillingGateway
import tech.idct.clipra.monetization.billing.LaunchResult
import tech.idct.clipra.monetization.billing.ProStore
import tech.idct.clipra.monetization.billing.PurchaseUpdate
import tech.idct.clipra.monetization.billing.PurchaseVerifier
import tech.idct.clipra.monetization.billing.StorePurchase
import java.io.File

/**
 * Export to Gallery remembers the chosen settings in the project (#58), past the editor's open
 * session and its autosave (#406): the Export screen reads and writes them through the same
 * `ProjectSession` the editor holds, instead of loading and saving the project file on its own.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ExportKeepsSettingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The view models' own release on `onCleared`, joinable, unlike [scope] (#406). */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sec = 1_000_000L
    private lateinit var files: ProjectFiles
    private lateinit var originals: File
    private lateinit var project: Project
    private lateinit var projects: OpenProjects

    /** The project ids the export was handed over for. */
    private val started = mutableListOf<String>()

    /** A fresh name per [export], so its settings and Pro datastores never share a file. */
    private var exportsMade = 0

    @Before
    fun setUp() {
        files = ProjectFiles(folder.newFolder("projects"))
        originals = folder.newFolder("originals")
        project = Project(
            id = "lisbon",
            name = "Lisbon weekend",
            media = listOf(asset("tram")),
            layers = listOf(Layer("L1", clips = listOf(clip("tram")))),
        )
        files.write(project)
        projects = OpenProjects(
            ProjectRepository(
                files,
                NoIndex,
                clock = { 0L },
                io = Dispatchers.IO,
                copies = SharedCopies(File(folder.root, "shared")),
                recordings = Recordings(File(folder.root, Recordings.FOLDER)),
            ),
            scope,
        )
    }

    @After
    fun tearDown() {
        projectFolder().setWritable(true)
        scope.cancel()
        appScope.cancel()
    }

    @Test
    fun settingsSurviveAnEditAfterTheExport() {
        val session = openAsEditor()
        val export = export()
        val chosen = chooseSettings(export)

        export.start { started += it }
        await { started.isNotEmpty() }

        // Keep editing, then an edit the session autosaves.
        session.edit(SetLayerHidden("L1", hidden = true))
        assertTrue(flushNow(session))
        assertEquals(chosen, files.read(project.id)!!.exportSettings)

        // A new Export screen, as tapping Export again opens one.
        val reopened = export()
        assertEquals(chosen, reopened.awaitState { it.settings == chosen }.settings)
    }

    @Test
    fun anUnsavedEditIsOnTheScreenAndInTheExport() {
        val session = openAsEditor()
        assertTrue(projectFolder().setWritable(false))
        session.edit(SetLayerHidden("L1", hidden = true))

        val export = export()
        assertTrue(export.state.value.project!!.layers.first { it.id == "L1" }.hidden)
        val chosen = chooseSettings(export)

        assertTrue(projectFolder().setWritable(true))
        export.start { id ->
            val read = files.read(id)!!
            assertTrue(read.layers.first { it.id == "L1" }.hidden)
            assertEquals(chosen, read.exportSettings)
            started += id
        }
        await { started.isNotEmpty() }
    }

    @Test
    fun undoAndRedoAfterTheExportKeepTheSettings() {
        val session = openAsEditor()
        val clipId = project.layers.first().clips.first().id
        session.edit(DeleteClip(clipId, ripple = false))
        val export = export()
        val chosen = chooseSettings(export)

        export.start { started += it }
        await { started.isNotEmpty() }

        session.undo()
        assertNotNull(session.project.findClip(clipId))
        assertEquals(chosen, session.project.exportSettings)

        session.redo()
        assertNull(session.project.findClip(clipId))
        assertEquals(chosen, session.project.exportSettings)

        assertTrue(flushNow(session))
        assertEquals(chosen, files.read(project.id)!!.exportSettings)
    }

    @Test
    fun leavingExportHandsTheProjectBack() {
        val original = openAsEditor()
        val export = export()

        export.leave()
        await { appScope.coroutineContext[Job]!!.children.none { it.isActive } }

        // The editor's own hold: once it lets go too, the session closes.
        runBlocking { projects.release(project.id) }
        val next = runBlocking { projects.acquire(project.id)!! }
        assertNotSame(original, next)
    }

    /** Acquires the project's session, as the editor does, keeping it open behind Export. */
    private fun openAsEditor(): ProjectSession = runBlocking { projects.acquire(project.id)!! }

    /** The folder of [project]'s document, which a read-only edit stands in for not saved. */
    private fun projectFolder() = File(folder.root, "projects/${project.id}")

    /**
     * Saves [session] now, from the main thread. A save that waits for the main thread fails
     * the test instead of hanging the run.
     */
    private fun flushNow(session: ProjectSession): Boolean =
        runBlocking { withTimeout(5_000) { session.flush() } }

    /**
     * Chooses High, a custom 20 Mbps, captions Off and the cover as an extra, as the Export
     * screen would. Waits for the screen's own first [ExportViewModel.change] (the project's
     * defaults) to land first, so it does not overwrite this one (#406); under Robolectric
     * there are no encoders, so every choice fits to 720p H.264.
     */
    private fun chooseSettings(export: ExportViewModel): ExportSettings {
        export.awaitState { it.settings.resolution == Resolution.HD }
        export.change(
            export.state.value.settings.copy(
                quality = ExportQuality.High,
                customMbps = 20.0,
                captions = CaptionMode.Off,
                extras = setOf(ExportExtra.Cover),
            ),
        )
        return export.awaitState { it.settings.quality == ExportQuality.High }.settings
    }

    /** The Export screen on the shared [project], once it has acquired the session. */
    private fun export(playheadUs: Long = 0L): ExportViewModel {
        val seq = exportsMade++
        val settings = SettingsRepository(store("settings-$seq"))
        val proStore = ProStore(
            NoBilling,
            PurchaseVerifier("", trustUnsigned = true),
            store("pro-$seq"),
            scope,
        )
        val entitlement = object : Entitlement {
            override val isPro: Flow<Boolean> = flowOf(false)
        }
        val exportAds = ExportAds(
            ads = NoAds,
            consent = AdConsent(NoConsent, entitlement),
            entitlement = entitlement,
            online = { false },
            clock = { 0L },
            scope = scope,
        )
        return ExportViewModel(
            context = context,
            cache = MediaCache(folder.newFolder()),
            projects = projects,
            proStore = proStore,
            settings = settings,
            exportAds = exportAds,
            appScope = appScope,
            savedState = SavedStateHandle(
                mapOf("projectId" to project.id, "playheadUs" to playheadUs),
            ),
        ).also { model -> model.awaitState { it.project != null } }
    }

    /** Clears the Export view model's store, as leaving the screen does. */
    private fun ExportViewModel.leave() {
        val model = this
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
        }
        ViewModelProvider(store, factory)[ExportViewModel::class.java]
        store.clear()
    }

    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(folder.root, "$name.preferences_pb")
    }

    private fun asset(id: String) = MediaAsset(
        id = id,
        uri = Uri.fromFile(original(id)).toString(),
        kind = MediaKind.Video,
        displayName = "$id.media",
        durationUs = 8 * sec,
        hasAudio = true,
    ).also { original(id).writeBytes(ByteArray(64)) }

    private fun original(id: String) = File(originals, "$id.media")

    private fun clip(media: String) =
        Clip("$media-clip", ClipType.Video, 0, 4 * sec, MediaRef(media, 0, 4 * sec))

    private fun ExportViewModel.awaitState(done: (ExportUiState) -> Boolean): ExportUiState {
        await { done(state.value) }
        return state.value
    }

    /** Runs the main looper until [done], while the work off the main thread ends. */
    private fun await(done: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        error("Never got there")
    }

    private object NoBilling : BillingGateway {
        override val updates: Flow<PurchaseUpdate> = emptyFlow()

        override suspend fun queryPurchases(): List<StorePurchase>? = null

        override suspend fun proPrice(): String? = null

        override suspend fun launchPurchase(activity: Activity) = LaunchResult.Unavailable

        override suspend fun acknowledge(token: String) = false
    }

    private object NoAds : AdsGateway {
        override suspend fun preload() = Unit

        override fun stop() = Unit

        override suspend fun show(
            activity: Activity,
            timeoutMs: Long,
            stillWatching: () -> Boolean,
        ) = false
    }

    private object NoConsent : ConsentGateway {
        override suspend fun update(activity: Activity) = false

        override suspend fun showFormIfRequired(activity: Activity) = Unit

        override suspend fun showPrivacyOptions(activity: Activity) = Unit

        override val canRequestAds = false
        override val privacyOptionsRequired = false
    }

    /** Home's index, which Export doesn't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }
}
