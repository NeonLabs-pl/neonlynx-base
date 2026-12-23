package tech.idct.clipra.feature.editor

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tech.idct.clipra.core.designsystem.adaptive.LocalWindowLayout
import tech.idct.clipra.core.designsystem.adaptive.WindowLayout
import tech.idct.clipra.core.designsystem.component.RenameProjectDialog
import tech.idct.clipra.core.designsystem.placeholder.Board
import tech.idct.clipra.core.engine.preview.PreviewPlayer
import tech.idct.clipra.core.model.Cells
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Cut
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.Transform
import tech.idct.clipra.core.model.cutAfter
import tech.idct.clipra.core.model.cuts
import tech.idct.clipra.core.model.edit.takesFilters
import tech.idct.clipra.core.model.opacityAt
import tech.idct.clipra.core.model.transformAt
import tech.idct.clipra.feature.editor.animate.AnimateActions
import tech.idct.clipra.feature.editor.animate.AnimateScreen
import tech.idct.clipra.feature.editor.layers.LayerTab
import tech.idct.clipra.feature.editor.layers.LayersActions
import tech.idct.clipra.feature.editor.layers.LayersScreen
import tech.idct.clipra.feature.editor.layers.LayersUiState
import tech.idct.clipra.feature.editor.layers.TransformOverlay
import tech.idct.clipra.feature.editor.layers.isVisual
import tech.idct.clipra.feature.editor.layers.sourceSize
import tech.idct.clipra.feature.editor.speed.SpeedActions
import tech.idct.clipra.feature.editor.speed.SpeedScreen
import tech.idct.clipra.feature.editor.stabilize.StabilizeActions
import tech.idct.clipra.feature.editor.stabilize.StabilizeScreen
import tech.idct.clipra.feature.editor.tablet.InspectorActions
import tech.idct.clipra.feature.editor.tablet.TabletEditorActions
import tech.idct.clipra.feature.editor.tablet.TabletEditorScreen
import tech.idct.clipra.feature.editor.tablet.TabletPanels
import tech.idct.clipra.feature.editor.timeline.Filmstrip
import tech.idct.clipra.feature.editor.timeline.FilmstripLoader
import tech.idct.clipra.feature.editor.timeline.LayerHeaderActions
import tech.idct.clipra.feature.editor.timeline.TimelineActions
import tech.idct.clipra.feature.editor.timeline.TimelineGeometry
import tech.idct.clipra.feature.editor.timeline.WaveformLoader
import tech.idct.clipra.feature.editor.voiceover.VoiceoverActions
import kotlin.math.abs

/**
 * The editor for [projectId]; null opens the placeholder board (debug screen index). With
 * [pickMedia] it opens on the photo picker, and with [autoCaptions] too, Auto captions follows
 * once the media picked there brings sound (Home's "Auto captions", #231). With [findMissing]
 * the Missing media sheet opens once, when media is missing: a project imported from a file
 * (#339), whose media is on another device until it is found here. [shared] are the links
 * another app shared to Clipra (#338), imported once as the editor opens.
 */
@Serializable
data class EditorRoute(
    val projectId: String? = null,
    val pickMedia: Boolean = false,
    val autoCaptions: Boolean = false,
    val findMissing: Boolean = false,
    val shared: List<String> = emptyList(),
)

@Serializable
data object LayersRoute

/**
 * The boards this module builds, from design/README.md ("Start and edit").
 */
object EditorBoards {
    val editor = Board(id = "Editor", title = R.string.editor_title_editor, route = EditorRoute())
    val layers = Board(id = "Layers", title = R.string.editor_title_layers, route = LayersRoute)

    val all = listOf(editor, layers)
}

/**
 * What a tool screen opens on: the project (shared through `OpenProjects`), the clip it works
 * on, if any, and the playhead.
 */
data class ToolTarget(val projectId: String, val clipId: String?, val playheadUs: Long)

/** Where the editor leads; the app connects it to the other features. */
class EditorActions(
    val onClose: () -> Unit,
    /** Export, with where the playhead is: the cover's frame (#59). */
    val onExport: (projectId: String, playheadUs: Long) -> Unit,
    val onTool: (EditorTool, ToolTarget) -> Unit,
    /** An effect's name for the tablet inspector (#69), as the Effects screens call it. */
    val effectName: @Composable (type: String) -> String = { it },
    /** The feature panels the tablet editor hosts (#70). */
    val tabletPanels: TabletPanels = TabletPanels(),
)

/** Registers this module's destinations. [screen] draws a board until its real screen is built. */
fun NavGraphBuilder.editorScreens(screen: @Composable (Board) -> Unit, actions: EditorActions) {
    composable<EditorRoute> { entry ->
        val route = entry.toRoute<EditorRoute>()
        if (route.projectId == null) {
            screen(EditorBoards.editor)
        } else {
            val saved = entry.savedStateHandle
            // The route asks once: the sheet shown, the saved state says no more.
            val findMissing by saved.getStateFlow(FIND_MISSING, route.findMissing)
                .collectAsStateWithLifecycle()
            EditorRoute(
                actions,
                pickMedia = route.pickMedia,
                autoCaptions = route.autoCaptions,
                findMissing = findMissing,
                onFindMissingShown = { saved[FIND_MISSING] = false },
                shared = route.shared,
            )
        }
    }
    composable<LayersRoute> { screen(EditorBoards.layers) }
}

/**
 * Goes back to the editor below and opens its Missing media sheet there (#212, #216): Export's
 * Find files, for the clips an export would leave out. False when there is no editor below.
 */
fun NavController.findMissingMediaInEditor(): Boolean {
    val editor = runCatching { getBackStackEntry<EditorRoute>() }.getOrNull() ?: return false
    editor.savedStateHandle[FIND_MISSING] = true
    return popBackStack<EditorRoute>(inclusive = false)
}

/** The editor's saved state key for [findMissingMediaInEditor]. */
private const val FIND_MISSING = "findMissingMedia"

/** How long the sheet waits for the editor to look at the files again once it is back. */
private const val FIND_MISSING_WAIT_MS = 3_000L

@Composable
internal fun EditorRoute(
    actions: EditorActions,
    pickMedia: Boolean = false,
    autoCaptions: Boolean = false,
    findMissing: Boolean = false,
    onFindMissingShown: () -> Unit = {},
    shared: List<String> = emptyList(),
    viewModel: EditorViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Back closes the editor as Close does, saving first (#402). The boards and the voiceover
    // panel below register their own Back later, so while one is open, Back closes it first.
    BackHandler { viewModel.close(actions.onClose) }
    var playing by remember { mutableStateOf(false) }
    var layers by remember { mutableStateOf(false) }
    // The Layers board (#19, #20) over the editor, on the selected clip; null when closed.
    var board by remember { mutableStateOf<LayerTab?>(null) }
    var speedBoard by remember { mutableStateOf(false) }
    var stabilizeBoard by remember { mutableStateOf(false) }
    var animateBoard by remember { mutableStateOf(false) }
    var cropping by remember { mutableStateOf(false) }
    // Values a gesture is changing, shown before they are committed as one edit.
    var liveTransform by remember { mutableStateOf<Transform?>(null) }
    var liveOpacity by remember { mutableStateOf<Float?>(null) }
    val context = LocalContext.current
    val filmstrips = remember { FilmstripLoader(context.applicationContext, viewModel.mediaCache) }
    val waveforms = remember { WaveformLoader(context.applicationContext, viewModel.mediaCache) }
    val currentState by rememberUpdatedState(state)

    // Photos and videos come from the system photo picker, or from the system file picker on
    // phones without it: the picker Google Play services offers there gives links that don't
    // last (#226). Media picked on the picker the editor opens on for Home's "Auto captions"
    // (#231) leads on to Auto captions.
    var captionsAfterPick by rememberSaveable { mutableStateOf(false) }
    val pickVisual = rememberLauncherForActivityResult(PickMultipleMedia()) {
        viewModel.import(it, thenCaptions = captionsAfterPick)
        captionsAfterPick = false
    }
    // A project made by the tablet's "Import from Gallery" (#71) or by Home's "Auto captions"
    // (#231) opens on the picker, once.
    var picked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pickMedia) {
        if (pickMedia && !picked) {
            picked = true
            captionsAfterPick = autoCaptions
            pickVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        }
    }
    // A project made from a share (#338) takes the shared items in, once.
    var sharedTaken by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(shared) {
        if (shared.isNotEmpty() && !sharedTaken) {
            sharedTaken = true
            viewModel.importShared(shared)
        }
    }
    val pickAudio =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            viewModel.import(it)
        }
    val pickReplacement = rememberLauncherForActivityResult(PickMedia()) {
        it?.let(viewModel::replace)
    }
    // Missing media (#216): the sheet that lists it, and the media a picker was opened for, kept
    // while the picker is in front (the editor can be recreated meanwhile).
    var missingSheet by rememberSaveable { mutableStateOf(false) }
    // Rename project (#421), over the phone's and the tablet's editor alike.
    var renaming by rememberSaveable { mutableStateOf(false) }
    var relinking by rememberSaveable { mutableStateOf<String?>(null) }
    val relinkPicked = { uri: Uri? ->
        val mediaId = relinking
        relinking = null
        if (uri != null && mediaId != null) viewModel.relink(mediaId, uri)
    }
    val pickRelinkVisual = rememberLauncherForActivityResult(PickMedia(), relinkPicked)
    val pickRelinkSound =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), relinkPicked)
    // The picker that fits the media: photos or videos as Add media picks them, sounds from the
    // system file picker.
    val findFile = { asset: MediaAsset ->
        relinking = asset.id
        when (asset.kind) {
            MediaKind.Video -> pickRelinkVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
            )

            MediaKind.Photo -> pickRelinkVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )

            MediaKind.Audio -> pickRelinkSound.launch(arrayOf("audio/*"))
        }
    }
    // The microphone is asked for only when a voiceover starts recording (#41).
    val askMicrophone =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                viewModel.startRecording()
            } else {
                viewModel.say(
                    EditorMessage.NeedsMicrophone,
                )
            }
        }
    val recording = state.voiceover?.recording == true

    // Saves when the app goes to the background, so a killed app loses nothing (#10).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        playing = false
        // A voiceover keeps what was recorded (the microphone stops in the background).
        viewModel.stopRecording()
        viewModel.flush()
    }
    // Files can go while Clipra is in the background, the system can clear the proxies, and a
    // picker (often a sheet that only pauses the editor) can give access back: the editor looks
    // at the media again each time it resumes (#213).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.recheckMedia() }
    // Back from Export's Find files (#212): the sheet opens once the editor knows what is
    // missing. It looks again on resume, so a file that came back meanwhile opens nothing.
    LaunchedEffect(findMissing) {
        if (!findMissing) return@LaunchedEffect
        val missing = withTimeoutOrNull(FIND_MISSING_WAIT_MS) {
            viewModel.state.first { it.missingMedia.isNotEmpty() }
        }
        if (missing != null) missingSheet = true
        onFindMissingShown()
    }

    // The preview player (#14): the composition follows every edit; while playing, the player
    // drives the playhead, and while paused, the playhead (scrubbing) seeks the player.
    val player = remember { PreviewPlayer(context, viewModel.mediaCache) }
    DisposableEffect(player) {
        player.onEnded = { playing = false }
        onDispose { player.release() }
    }
    // A cleaned voice (#39) that becomes ready also rebuilds, so the preview plays it.
    val voiceVersion by viewModel.mediaCache.voiceVersion.collectAsStateWithLifecycle()
    LaunchedEffect(state.project, voiceVersion) {
        liveTransform = null
        liveOpacity = null
        val project = state.project ?: return@LaunchedEffect
        // Edits come in bursts while dragging; rebuild once they settle.
        delay(150)
        player.setProject(project, currentState.playheadUs)
        if (playing) player.play()
    }
    LaunchedEffect(playing) {
        if (!playing) {
            player.pause()
            return@LaunchedEffect
        }
        player.play()
        while (playing) {
            withFrameNanos { }
            // Stopped during the frame, as by Cut left (#293): the playhead is the editor's now.
            if (!playing) break
            viewModel.seek(player.positionUs)
        }
    }
    LaunchedEffect(state.playheadUs, playing) {
        if (playing) return@LaunchedEffect
        // Coalesce the seeks of a fast scrub.
        delay(16)
        player.seekTo(state.playheadUs)
    }
    // While a voiceover records (#41), the project plays along without sound, so the speaker
    // doesn't get into the recording.
    LaunchedEffect(recording) {
        player.setVolume(if (recording) 0f else 1f)
        playing = recording
    }

    if (state.loaded && state.project == null) {
        // The project is gone (deleted elsewhere): back to Home.
        LaunchedEffect(Unit) { actions.onClose() }
        return
    }
    val project = state.project ?: return
    // The picked media brought sound (Home's "Auto captions", #231): on to Auto captions, with
    // the editor below for Back.
    if (state.captionsNext) {
        LaunchedEffect(Unit) {
            viewModel.captionsOpened()
            playing = false
            actions.onTool(EditorTool.Captions, ToolTarget(project.id, null, state.playheadUs))
        }
    }
    val selected = state.selectedClipId?.let { project.findClip(it)?.second }
    val newText = stringResource(R.string.editor_new_text)
    val openBoard = { tab: LayerTab, crop: Boolean ->
        selected?.let { clip ->
            playing = false
            // The handles need the clip on screen.
            if (!clip.contains(state.playheadUs)) viewModel.seek(clip.startUs)
            board = if (clip.isVisual()) tab else LayerTab.Layers
            cropping = crop && clip.isVisual()
        }
    }
    val transformLive = { clipId: String, transform: Transform ->
        liveTransform = transform
        player.setLiveTransform(clipId, transform)
    }
    if (speedBoard && selected != null) {
        BackHandler { speedBoard = false }
        SpeedScreen(
            project = project,
            clip = selected,
            actions = SpeedActions(
                onDone = { speedBoard = false },
                onSpeed = { viewModel.setSpeed(selected.id, it) },
            ),
            preview = { PreviewSurface(player = player) },
        )
        return
    }
    if (speedBoard) speedBoard = false
    if (stabilizeBoard && selected != null) {
        BackHandler { stabilizeBoard = false }
        val analysis by remember(selected.id, selected.stabilize != null, selected.source) {
            viewModel.stabilizeAnalysis(selected)
        }.collectAsStateWithLifecycle(null)
        StabilizeScreen(
            project = project,
            clip = selected,
            analysis = analysis,
            actions = StabilizeActions(
                onDone = { stabilizeBoard = false },
                onStabilize = { viewModel.setStabilize(selected.id, it) },
                onCancel = { viewModel.cancelStabilize(selected.id) },
                onRetry = { viewModel.retryStabilize(selected.id) },
            ),
            preview = { PreviewSurface(player = player) },
        )
        return
    }
    if (stabilizeBoard) stabilizeBoard = false
    if (animateBoard && selected != null) {
        BackHandler { animateBoard = false }
        AnimateScreen(
            project = project,
            clip = selected,
            actions = AnimateActions(
                onDone = { animateBoard = false },
                onAnimation = { viewModel.setAnimation(selected.id, it) },
            ),
            preview = { PreviewSurface(player = player) },
        )
        return
    }
    if (animateBoard) animateBoard = false
    val currentBoard = board
    if (currentBoard != null && selected != null) {
        BackHandler { board = null }
        LayersScreen(
            state = LayersUiState(
                project = project,
                clip = selected,
                playheadUs = state.playheadUs,
                tab = currentBoard,
                cropping = cropping,
                transform =
                liveTransform ?: selected.transformAt(state.playheadUs - selected.startUs),
                opacity = liveOpacity ?: selected.opacityAt(state.playheadUs - selected.startUs),
            ),
            actions = LayersActions(
                onDone = {
                    board = null
                    cropping = false
                },
                onTab = {
                    board = it
                    if (it != LayerTab.Transform) cropping = false
                },
                onCrop = { cropping = it },
                onTransformLive = { transformLive(selected.id, it) },
                onTransform = { viewModel.setTransform(selected.id, it) },
                onCell = { viewModel.setCell(selected.id, it) },
                onBlend = {
                    viewModel.setBlend(
                        selected.id,
                        it,
                        selected.opacityAt(state.playheadUs - selected.startUs),
                    )
                },
                onKeyframe = { viewModel.toggleKeyframe(selected.id) },
                onEasing = {
                    viewModel.setKeyframeEasing(
                        selected.id,
                        state.playheadUs - selected.startUs,
                        it,
                    )
                },
                onOpacityLive = {
                    liveOpacity = it
                    player.setLiveOpacity(selected.id, it)
                },
                onOpacityDone = {
                    liveOpacity?.let { viewModel.setBlend(selected.id, selected.blend, it) }
                },
                onSelectLayer = viewModel::selectOnLayer,
                layers = layerActions(viewModel),
            ),
            preview = { PreviewSurface(player = player) },
        )
        return
    }
    if (currentBoard != null) board = null
    if (state.voiceover != null) {
        BackHandler {
            if (recording) viewModel.stopRecording() else viewModel.closeVoiceover()
        }
    }
    // While recording, the timeline stays as it is; the playhead follows the recording.
    val whenNotRecording = { action: () -> Unit -> if (!recording) action() }
    // The tablet's timeline is wider at the same zoom (#69), and its filmstrips follow.
    val tablet = LocalWindowLayout.current == WindowLayout.Tablet
    val timelineDps = if (tablet) {
        state.dpPerSecond * TimelineGeometry.TABLET_DP_PER_SECOND /
            TimelineGeometry.DEFAULT_DP_PER_SECOND
    } else {
        state.dpPerSecond
    }
    val callbacks = EditorCallbacks(
        onClose = { viewModel.close(actions.onClose) },
        onExport = {
            viewModel.flush()
            actions.onExport(project.id, state.playheadUs)
        },
        onPlayPause = play@{
            if (recording) return@play
            if (!playing && state.playheadUs >= project.durationUs) {
                viewModel.seek(0)
                player.seekTo(0)
            }
            playing = !playing
        },
        onUndo = viewModel::undo,
        onRedo = viewModel::redo,
        onPickVisual = {
            pickVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        },
        onPickAudio = { pickAudio.launch(arrayOf("audio/*")) },
        onPickReplacement = {
            pickReplacement.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        },
        onSplit = viewModel::split,
        onDuplicate = viewModel::duplicate,
        onDelete = viewModel::delete,
        // The cuts stop playback: Cut left moves the playhead, which playing would overwrite.
        onCutLeft = {
            playing = false
            viewModel.cutLeft()
        },
        onCutRight = {
            playing = false
            viewModel.cutRight()
        },
        onStepFrame = {
            playing = false
            viewModel.stepFrame(it)
        },
        onMoveLayer = viewModel::moveLayer,
        onCopy = viewModel::copyClip,
        onCut = viewModel::cutClip,
        onPaste = viewModel::pasteClip,
        onRename = {
            whenNotRecording {
                playing = false
                renaming = true
            }
        },
        onFreeze = viewModel::freeze,
        onReverse = {
            if (selected?.hasSpeed() == true) {
                viewModel.reverse()
            } else {
                viewModel.say(EditorMessage.NotAvailable)
            }
        },
        onExtract = viewModel::extractAudio,
        onLinked = viewModel::toggleLinked,
        onTool = { tool ->
            when (tool) {
                EditorTool.Layer -> openBoard(LayerTab.Blend, false)

                EditorTool.Animate -> if (selected?.isVisual() == true &&
                    selected.type != ClipType.Caption
                ) {
                    playing = false
                    animateBoard = true
                } else {
                    viewModel.say(EditorMessage.NotAvailable)
                }

                EditorTool.Speed -> if (selected?.hasSpeed() == true) {
                    playing = false
                    speedBoard = true
                } else {
                    viewModel.say(EditorMessage.NotAvailable)
                }

                EditorTool.Stabilize -> if (selected?.type == ClipType.Video) {
                    playing = false
                    if (!selected.contains(state.playheadUs)) viewModel.seek(selected.startUs)
                    stabilizeBoard = true
                } else {
                    viewModel.say(EditorMessage.NotAvailable)
                }

                EditorTool.Filters,
                EditorTool.Masks,
                EditorTool.Color,
                EditorTool.Effects,
                EditorTool.Cutout,
                -> {
                    // The selected clip, or the one on top at the playhead. A cutout needs a
                    // picture of its own; adjustment clips (#23) have none.
                    val fits = { c: Clip ->
                        c.takesFilters() && (tool != EditorTool.Cutout || c.source != null)
                    }
                    val clip = selected?.takeIf(fits)
                        ?: project.layers.reversed().flatMap { it.clips }
                            .firstOrNull { fits(it) && it.contains(state.playheadUs) }
                        ?: project.layers.flatMap { it.clips }.firstOrNull(fits)
                    if (clip == null) {
                        viewModel.say(EditorMessage.NeedsPicture)
                    } else {
                        playing = false
                        val playhead = if (clip.contains(state.playheadUs)) {
                            state.playheadUs
                        } else {
                            clip.startUs
                        }
                        actions.onTool(tool, ToolTarget(project.id, clip.id, playhead))
                    }
                }

                EditorTool.Text -> {
                    playing = false
                    val clipId = selected?.takeIf {
                        it.type == ClipType.Text || it.type == ClipType.TextCard
                    }?.id ?: viewModel.addText(newText)
                    if (clipId != null) {
                        val clip = project.findClip(clipId)?.second
                        val playhead = clip?.takeIf { !it.contains(state.playheadUs) }
                            ?.startUs ?: state.playheadUs
                        actions.onTool(tool, ToolTarget(project.id, clipId, playhead))
                    }
                }

                EditorTool.Audio -> {
                    // The selected clip, or the one on top with sound at the playhead.
                    val sound = { c: Clip ->
                        c.type == ClipType.Audio || (
                            c.type == ClipType.Video &&
                                c.source?.let { project.asset(it.mediaId) }?.hasAudio == true
                            )
                    }
                    val clip = selected?.takeIf(sound)
                        ?: project.layers.reversed().flatMap { it.clips }
                            .firstOrNull { sound(it) && it.contains(state.playheadUs) }
                        ?: project.layers.flatMap { it.clips }.firstOrNull(sound)
                    if (clip == null) {
                        viewModel.say(EditorMessage.NeedsSound)
                    } else {
                        playing = false
                        actions.onTool(tool, ToolTarget(project.id, clip.id, state.playheadUs))
                    }
                }

                EditorTool.Transitions -> {
                    // The cut at either end of the selected clip, or the one nearest the
                    // playhead.
                    val cuts = project.cuts()
                    val near = { cut: Cut -> abs(cut.timeUs - state.playheadUs) }
                    val cut = selected?.let { clip ->
                        cuts.filter { it.from.id == clip.id || it.to.id == clip.id }
                            .minByOrNull(near)
                    } ?: cuts.minByOrNull(near)
                    if (cut == null) {
                        viewModel.say(EditorMessage.NeedsCut)
                    } else {
                        playing = false
                        actions.onTool(tool, ToolTarget(project.id, cut.from.id, cut.timeUs))
                    }
                }

                EditorTool.Captions -> {
                    playing = false
                    val captioned = project.layers.any { layer ->
                        layer.clips.any { it.type == ClipType.Caption }
                    }
                    val open = if (captioned) EditorTool.CaptionsEdit else EditorTool.Captions
                    actions.onTool(open, ToolTarget(project.id, null, state.playheadUs))
                }

                else -> actions.onTool(tool, ToolTarget(project.id, null, state.playheadUs))
            }
        },
        onLayers = { layers = true },
        onCrop = { openBoard(LayerTab.Transform, true) },
        onDismissMessage = viewModel::dismissMessage,
        onKeyframe = {
            playing = false
            state.selectedClipId?.let(viewModel::toggleKeyframe)
        },
        onAddAdjustment = { whenNotRecording { viewModel.addAdjustment() } },
        onVoiceover = {
            playing = false
            viewModel.openVoiceover()
        },
        voiceover = VoiceoverActions(
            onRecord = {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    viewModel.startRecording()
                } else {
                    askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onStop = viewModel::stopRecording,
            onDiscard = viewModel::discardRecording,
            onClose = viewModel::closeVoiceover,
        ),
        timeline = TimelineActions(
            onSeek = {
                whenNotRecording {
                    playing = false
                    viewModel.seek(it)
                }
            },
            onZoom = viewModel::zoom,
            onSelect = { whenNotRecording { viewModel.select(it) } },
            onMove = { id, start, target ->
                whenNotRecording { viewModel.move(id, start, target) }
            },
            onTrim = { id, edge, to -> whenNotRecording { viewModel.trim(id, edge, to) } },
            onMoveKeyframe = viewModel::moveKeyframe,
            onTransition = { fromClipId ->
                project.cutAfter(fromClipId)?.let { cut ->
                    playing = false
                    actions.onTool(
                        EditorTool.Transitions,
                        ToolTarget(project.id, cut.from.id, cut.timeUs),
                    )
                }
            },
            onAddMedia = {
                pickVisual.launch(
                    PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageAndVideo,
                    ),
                )
            },
            onMissing = { missingSheet = true },
        ),
    )
    val previewOverlay: @Composable () -> Unit = {
        // Handles on the selected clip while it is on screen and the preview is paused.
        // An adjustment clip (#23) has no picture of its own to move.
        if (selected != null && selected.isVisual() && selected.type != ClipType.Adjustment &&
            !playing && selected.contains(state.playheadUs)
        ) {
            TransformOverlay(
                transform =
                liveTransform ?: selected.transformAt(state.playheadUs - selected.startUs),
                frame = project.format.outputSize,
                source = sourceSize(project, selected),
                onChange = { transformLive(selected.id, it) },
                onCommit = { viewModel.setTransform(selected.id, it) },
                cell = Cells.rect(project.format, selected.cell),
            )
        }
    }
    val filmstrip: @Composable (Clip, Float, Float) -> Unit = { clip, width, height ->
        Filmstrip(filmstrips, project, clip, width, height, timelineDps)
    }
    if (tablet) {
        val pictureVersions by filmstrips.versions.collectAsStateWithLifecycle()
        TabletEditorScreen(
            state = state,
            playing = playing,
            callbacks = callbacks,
            actions = TabletEditorActions(
                onAddMedia = { whenNotRecording { viewModel.addToTimeline(it) } },
                onSnap = viewModel::setSnap,
                onRipple = viewModel::setRipple,
                onAddLayer = viewModel::addLayer,
                onStabilize = {
                    if (selected?.type == ClipType.Video) {
                        playing = false
                        if (!selected.contains(state.playheadUs)) viewModel.seek(selected.startUs)
                        stabilizeBoard = true
                    }
                },
                layers = LayerHeaderActions(
                    onHidden = viewModel::setHidden,
                    onMuted = viewModel::setMuted,
                    onLocked = viewModel::setLocked,
                ),
                inspector = InspectorActions(
                    onTransform = viewModel::setTransform,
                    onBlend = viewModel::setBlend,
                    onColor = viewModel::setColor,
                    onAutoColor = viewModel::autoColor,
                    onPasteColor = viewModel::pasteColor,
                    onAudio = viewModel::setAudio,
                    onNormalize = viewModel::setNormalize,
                    onSpeed = viewModel::setSpeed,
                    onAnimation = viewModel::setAnimation,
                    effectName = actions.effectName,
                ),
            ),
            preview = { PreviewSurface(player = player) },
            previewOverlay = previewOverlay,
            filmstrip = filmstrip,
            waveforms = waveforms,
            thumbnail = { filmstrips.thumbnail(project, it) },
            pictureVersions = pictureVersions,
            panels = actions.tabletPanels,
        )
    } else {
        EditorScreen(
            state = state,
            playing = playing,
            callbacks = callbacks,
            preview = { PreviewSurface(player = player) },
            previewOverlay = previewOverlay,
            filmstrip = filmstrip,
            waveforms = waveforms,
        )
    }
    if (layers) {
        LayersSheet(
            project = project,
            playheadUs = state.playheadUs,
            actions = layerActions(viewModel),
            onDismiss = { layers = false },
        )
    }
    val missing = missingFiles(project, state.missingMedia)
    // Once every file is found again, the sheet has nothing left to show.
    if (missingSheet && missing.isEmpty()) missingSheet = false
    if (missingSheet) {
        MissingMediaSheet(
            files = missing,
            onFind = findFile,
            onDismiss = { missingSheet = false },
        )
    }
    if (renaming) {
        RenameProjectDialog(
            current = project.name,
            onRename = {
                viewModel.rename(it)
                renaming = false
            },
            onDismiss = { renaming = false },
        )
    }
    state.relinkCandidate?.let { candidate ->
        RelinkDialog(
            candidate = candidate,
            onUse = viewModel::confirmRelink,
            onCancel = viewModel::cancelRelink,
        )
    }
}

private fun layerActions(viewModel: EditorViewModel) = LayerActions(
    onHidden = viewModel::setHidden,
    onMuted = viewModel::setMuted,
    onLocked = viewModel::setLocked,
    onMove = viewModel::moveLayer,
    onAdd = viewModel::addLayer,
)

/** Video and sound play at a speed (#22); stills, text and held frames don't. */
private fun Clip.hasSpeed(): Boolean = (type == ClipType.Video || type == ClipType.Audio) &&
    source != null && (speed.rate > 0 || speed.ramp != null)
