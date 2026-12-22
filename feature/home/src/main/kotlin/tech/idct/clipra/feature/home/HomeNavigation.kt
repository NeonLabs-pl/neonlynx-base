package tech.idct.clipra.feature.home

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import tech.idct.clipra.core.data.project.ProjectSummary
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.designsystem.adaptive.LocalWindowLayout
import tech.idct.clipra.core.designsystem.adaptive.WindowLayout
import tech.idct.clipra.core.designsystem.component.RenameProjectDialog
import tech.idct.clipra.core.designsystem.placeholder.Board
import tech.idct.clipra.core.model.Layout

@Serializable
data object MainRoute

/**
 * New project, optionally with a layout preselected ("Mosaic layout" on Home), starting with a
 * text card ("Text card" on Home), going on to Auto captions ("Auto captions" on Home, #231), or
 * with the links another app [shared] to Clipra (#338), which the new project opens with.
 */
@Serializable
data class NewProjectRoute(
    val layout: String? = null,
    val textCard: Boolean = false,
    val captions: Boolean = false,
    val shared: List<String> = emptyList(),
)

/**
 * The boards this module builds, from design/README.md ("Start and edit").
 */
object HomeBoards {
    val main = Board(id = "Main", title = R.string.home_title_main, route = MainRoute)
    val newProject = Board(
        id = "NewProject",
        title = R.string.home_title_new_project,
        route = NewProjectRoute(),
    )

    val all = listOf(main, newProject)
}

/**
 * Where New project leads: back, or into the editor with the created project and, when it
 * starts with a text card, that card's clip.
 */
class NewProjectActions(
    val onBack: () -> Unit,
    val onCreated: (projectId: String, textClipId: String?) -> Unit,
    /** The tablet's "Import from Gallery" (#71): the new project opens on the photo picker. */
    val onCreatedToImport: (projectId: String) -> Unit = { onCreated(it, null) },
    /**
     * Home's "Auto captions" (#231): the new project opens on the photo picker, and Auto
     * captions follows once a clip with sound is in.
     */
    val onCreatedToCaptions: (projectId: String) -> Unit = { onCreated(it, null) },
    /** A share from another app (#338): the new project opens with the [shared] links. */
    val onCreatedWithShared: (projectId: String, shared: List<String>) -> Unit =
        { id, _ -> onCreated(id, null) },
    /** Back from a share's New project (#338): the share is not taken. */
    val onLeaveShare: () -> Unit = onBack,
)

/** Registers this module's destinations: Home and New project. */
fun NavGraphBuilder.homeScreens(actions: HomeActions, newProject: NewProjectActions) {
    composable<MainRoute> { HomeRoute(actions, newProject) }
    composable<NewProjectRoute> { entry ->
        val route = entry.toRoute<NewProjectRoute>()
        NewProjectRoute(newProject, captions = route.captions, shared = route.shared)
    }
}

@Composable
internal fun NewProjectRoute(
    actions: NewProjectActions,
    captions: Boolean,
    shared: List<String>,
    viewModel: NewProjectViewModel = hiltViewModel(),
) {
    val format by viewModel.format.collectAsStateWithLifecycle()
    val name = stringResource(R.string.home_new_default_name)
    val title = stringResource(R.string.home_new_card_title)
    val onCreated: (String, String?) -> Unit = when {
        shared.isNotEmpty() -> { id, _ -> actions.onCreatedWithShared(id, shared) }
        captions -> { id, _ -> actions.onCreatedToCaptions(id) }
        else -> actions.onCreated
    }
    // Back from a share, the system's or the screen's, leaves it untaken (#338).
    val onBack = if (shared.isEmpty()) actions.onBack else actions.onLeaveShare
    BackHandler(enabled = shared.isNotEmpty(), onBack = actions.onLeaveShare)
    NewProjectScreen(
        format = format,
        onFormatChange = viewModel::change,
        onCreate = { viewModel.create(name, title, onCreated) },
        onBack = onBack,
        fourKSupported = viewModel.fourKSupported,
    )
}

@Composable
internal fun HomeRoute(
    actions: HomeActions,
    newProject: NewProjectActions,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val recent by viewModel.recent.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val installed by viewModel.installedModels.collectAsStateWithLifecycle()
    val whisper = stringResource(R.string.home_ai_whisper)
    val locale = LocalConfiguration.current.locales[0]
    val aiStatus = installed?.let { aiStatus(it, whisper, locale) }
    var renaming by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }
    val copyName = stringResource(R.string.home_copy_name)
    // Import project (#339): a project file from Clipra Desktop or another phone.
    val pickProjectFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { viewModel.import(it, actions.onOpenImportedProject) } }
    val projectActions = ProjectActions(
        onRename = { renaming = it },
        onDuplicate = { viewModel.duplicate(it.id, copyName.format(it.name)) },
        onDelete = { deleting = it },
        onSaveFile = { viewModel.saveFile(it.id) },
        onImport = { pickProjectFile.launch(PROJECT_FILE_TYPES) },
    )
    val snackbar = remember { SnackbarHostState() }
    val message by viewModel.message.collectAsStateWithLifecycle()
    val text = message?.let { messageText(it) }
    LaunchedEffect(message) {
        if (text != null) {
            snackbar.showSnackbar(text)
            viewModel.dismissMessage()
        }
    }

    Box {
        CompositionLocalProvider(LocalProjectPictures provides viewModel.pictures) {
            if (LocalWindowLayout.current == WindowLayout.Tablet) {
                // New project sits beside the projects (#71), with its own state.
                val creating: NewProjectViewModel = hiltViewModel()
                val format by creating.format.collectAsStateWithLifecycle()
                val name = stringResource(R.string.home_new_default_name)
                val title = stringResource(R.string.home_new_card_title)
                TabletHomeScreen(
                    recent = recent,
                    nowMillis = now,
                    aiStatus = aiStatus,
                    pro = actions.proOffer(),
                    actions = HomeActions(
                        onNewProject = actions.onNewProject,
                        onOpenProject = actions.onOpenProject,
                        onAutoCaptions = actions.onAutoCaptions,
                        onTextCard = actions.onTextCard,
                        onMosaic = { creating.preset(Layout.Grid2x2) },
                        onModels = actions.onModels,
                        onSettings = actions.onSettings,
                        onPro = actions.onPro,
                    ),
                    projectActions = projectActions,
                    panel = NewProjectPanel(
                        format = format,
                        onFormatChange = creating::change,
                        onCreate = { creating.create(name, title, newProject.onCreated) },
                        fourKSupported = creating.fourKSupported,
                        onTextCard = {
                            creating.create(name, title, newProject.onCreated, withTextCard = true)
                        },
                        onImport = {
                            creating.create(
                                name,
                                title,
                                { id, _ -> newProject.onCreatedToImport(id) },
                                withTextCard = false,
                            )
                        },
                    ),
                )
            } else {
                HomeScreen(
                    recent = recent,
                    nowMillis = now,
                    aiStatus = aiStatus,
                    actions = actions,
                    projectActions = projectActions,
                )
            }
        }
        SnackbarHost(
            snackbar,
            // Above the bottom navigation on the phone.
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 84.dp),
        )
    }

    renaming?.let { project ->
        RenameProjectDialog(
            current = project.name,
            onRename = {
                viewModel.rename(project.id, it)
                renaming = null
            },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { project ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.home_delete_title, project.name)) },
            text = { Text(stringResource(R.string.home_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(project.id)
                    deleting = null
                }) {
                    Text(
                        stringResource(R.string.home_menu_delete),
                        color = ClipraTheme.colors.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(stringResource(R.string.home_cancel))
                }
            },
        )
    }
}

@Composable
private fun messageText(message: HomeMessage): String = when (message) {
    is HomeMessage.Saved -> stringResource(R.string.home_file_saved, message.fileName)
    HomeMessage.SaveFailed -> stringResource(R.string.home_file_save_failed)
    HomeMessage.ImportFailed -> stringResource(R.string.home_import_failed)
    HomeMessage.ImportNewer -> stringResource(R.string.home_import_newer)
}

/**
 * What Import project offers: Desktop saves `.json`, and a file that came over a cable or
 * through another app may say only that it is text, or bytes.
 */
private val PROJECT_FILE_TYPES =
    arrayOf("application/json", "text/plain", "application/octet-stream")
