package tech.idct.clipra.feature.home

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.data.project.ProjectSummary
import tech.idct.clipra.core.data.project.WallClock
import tech.idct.clipra.core.data.settings.SettingsRepository
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.engine.export.ProjectFileTransfer
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.model.AspectRatio
import tech.idct.clipra.core.model.Layout
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.ProjectJson
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.models.ModelManager
import tech.idct.clipra.core.models.ModelStore
import java.io.File

/** Home moves a project between Clipra apps as a file (#339): Save project file, Import project. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class HomeProjectFileTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val models = mutableListOf<HomeViewModel>()
    private lateinit var files: ProjectFiles

    private val lisbon = ProjectSummary(
        id = "1",
        name = "Lisbon weekend",
        ratio = AspectRatio.Portrait9x16,
        layout = Layout.Single,
        resolution = Resolution.FHD,
        durationUs = 42_000_000,
        updatedAtMillis = 0,
    )

    private val saved = mutableListOf<ProjectSummary>()
    private var imports = 0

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

    private fun showHome() {
        compose.setContent {
            ClipraTheme {
                CompositionLocalProvider(LocalProjectPictures provides DesignPictures) {
                    HomeScreen(
                        recent = listOf(lisbon),
                        nowMillis = 0,
                        aiStatus = null,
                        actions = HomeActions({}, {}, {}, {}, {}, {}, {}, {}),
                        projectActions = ProjectActions(
                            onRename = {},
                            onDuplicate = {},
                            onDelete = {},
                            onSaveFile = { saved += it },
                            onImport = { imports++ },
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun theProjectMenuSavesTheProjectFile() {
        showHome()

        compose.onNodeWithTag("project:1").performTouchInput { longClick() }
        compose.onNodeWithText("Save project file").performClick()

        assertEquals(listOf(lisbon), saved)
    }

    @Test
    fun importProjectSitsBesideTheProjects() {
        showHome()

        compose.onNodeWithTag("import-project").performClick()

        assertEquals(1, imports)
    }

    /**
     * What Home says, through its real route and view model (#383): a test of `messageText`
     * alone would still pass if the snackbar were never shown.
     */
    private fun showRoute(model: HomeViewModel) {
        compose.setContent {
            ClipraTheme {
                HomeRoute(
                    actions = HomeActions({}, {}, {}, {}, {}, {}, {}, {}),
                    newProject = NewProjectActions(onBack = {}, onCreated = { _, _ -> }),
                    viewModel = model,
                )
            }
        }
    }

    private fun awaitSnackbar(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching { compose.onNodeWithText(text).assertExists() }.isSuccess
        }
    }

    @Test
    fun savingAProjectShowsWhereItWasSaved() {
        val model = viewModel()
        val project = Project(id = "p1", name = "Lisbon weekend")
        files.write(project)
        showRoute(model)

        compose.runOnIdle { model.saveFile(project.id) }

        awaitSnackbar("Saved to Download/Clipra as lisbon-weekend.clipra.json")
    }

    @Test
    fun aSaveMediaStoreRefusesSaysItCouldNotBeSaved() {
        Robolectric.setupContentProvider(RefusingMedia::class.java, MediaStore.AUTHORITY)
        val model = viewModel()
        val project = Project(id = "p1", name = "Lisbon weekend")
        files.write(project)
        showRoute(model)

        compose.runOnIdle { model.saveFile(project.id) }

        awaitSnackbar("Couldn't save the project file")
    }

    @Test
    fun aFileThatIsNotAProjectSaysItCouldNotBeRead() {
        val model = viewModel()
        val picked = pick("{\"name\":\"No id\"}")
        showRoute(model)

        compose.runOnIdle { model.import(picked) {} }

        awaitSnackbar("Couldn't read that file")
    }

    @Test
    fun aFileFromANewerClipraSaysSo() {
        val model = viewModel()
        val project = Project(id = "source", name = "Lisbon weekend")
        val text = ProjectJson().encode(project).replace("\"version\":1", "\"version\":2")
        val picked = pick(text)
        showRoute(model)

        compose.runOnIdle { model.import(picked) {} }

        awaitSnackbar("This project is from a newer Clipra. Update the app to open it.")
    }

    /** The view model built with the real classes it uses in the app (#383's correction). */
    private fun viewModel(): HomeViewModel {
        val cache = MediaCache(folder.newFolder("cache"))
        files = ProjectFiles(folder.newFolder("projects"))
        val copies = SharedCopies(folder.newFolder(SharedCopies.FOLDER))
        val recordings = Recordings(File(folder.root, Recordings.FOLDER))
        val repository =
            ProjectRepository(files, NoIndex, WallClock { 0L }, Dispatchers.IO, copies, recordings)
        val store = ModelStore(folder.newFolder("models"))
        val settings = SettingsRepository(dataStore("settings"))
        val model = HomeViewModel(
            projects = repository,
            open = OpenProjects(repository, scope),
            transfer = ProjectFileTransfer(context),
            clock = WallClock { 0L },
            pictures = CachedProjectPictures(context, cache, repository),
            models = ModelManager(context, store, settings),
        )
        models += model
        return model
    }

    private fun dataStore(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(folder.root, "$name.preferences_pb")
    }

    /** A file a picker handed over, with [text] written into it. */
    private fun pick(text: String): Uri = Uri.fromFile(folder.newFile().apply { writeText(text) })

    /** Home's index, which this test doesn't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }

    /** A stand-in for MediaStore that refuses every save. */
    private class RefusingMedia : ContentProvider() {
        override fun onCreate() = true

        override fun getType(uri: Uri): String? = null

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri =
            throw IllegalStateException("No space left")

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }
}
