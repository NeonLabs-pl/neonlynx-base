package tech.idct.clipra.feature.editor.tablet

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.designsystem.component.ClipraIcon
import tech.idct.clipra.core.designsystem.component.HeaderTitleButton
import tech.idct.clipra.core.designsystem.component.IconAction
import tech.idct.clipra.core.designsystem.component.NavItem
import tech.idct.clipra.core.designsystem.component.PrimaryButton
import tech.idct.clipra.core.designsystem.component.ToolRail
import tech.idct.clipra.core.designsystem.icon.ClipraIcons
import tech.idct.clipra.core.designsystem.theme.ClipraDimens
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.feature.editor.EditorCallbacks
import tech.idct.clipra.feature.editor.EditorTool
import tech.idct.clipra.feature.editor.EditorUiState
import tech.idct.clipra.feature.editor.R
import tech.idct.clipra.feature.editor.TransportTime
import tech.idct.clipra.feature.editor.proxyState
import tech.idct.clipra.feature.editor.textRes
import tech.idct.clipra.feature.editor.timeline.LayerHeaderActions
import tech.idct.clipra.feature.editor.timeline.Timeline
import tech.idct.clipra.feature.editor.timeline.TimelineActions
import tech.idct.clipra.feature.editor.timeline.TimelineGeometry
import tech.idct.clipra.feature.editor.timeline.WaveformLoader
import tech.idct.clipra.feature.editor.transportTextStyle
import tech.idct.clipra.feature.editor.voiceover.VoiceoverPanel
import kotlin.math.roundToInt

/** What only the tablet editor asks for (#69), next to the phone editor's [EditorCallbacks]. */
class TabletEditorActions(
    /** Puts the project's media on the timeline at the playhead. */
    val onAddMedia: (mediaId: String) -> Unit,
    val onSnap: (Boolean) -> Unit,
    val onRipple: (Boolean) -> Unit,
    val onAddLayer: () -> Unit,
    /** Opens the Stabilize sheet on the selected video clip. */
    val onStabilize: () -> Unit,
    val layers: LayerHeaderActions,
    val inspector: InspectorActions,
)

/** The tool rail's places past the media bin, and the tools they open. */
private val railTools = listOf(
    EditorTool.Audio,
    EditorTool.Text,
    EditorTool.Filters,
    EditorTool.Transitions,
    EditorTool.Captions,
)

/**
 * The tablet editor (TabletEditor board, #69): the tool rail and media bin, the preview with its
 * transport, the inspector of the selected clip (Clip, Color, Audio, Speed and Animate tabs),
 * then the toolbar over the full-width timeline with its layer headers. It shares the phone
 * editor's state, so a window that changes size keeps the selection, playhead and edits.
 *
 * In a window narrower than 1200 dp (#354), the rail's place and the inspector take turns beside
 * the preview: a rail place opens in place of the inspector, the open place tapped again gives
 * the side back, and tapping a clip brings its inspector.
 */
@Composable
fun TabletEditorScreen(
    state: EditorUiState,
    playing: Boolean,
    callbacks: EditorCallbacks,
    actions: TabletEditorActions,
    preview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    previewOverlay: @Composable () -> Unit = {},
    filmstrip: @Composable (Clip, Float, Float) -> Unit = { _, _, _ -> },
    waveforms: WaveformLoader? = null,
    thumbnail: suspend (mediaId: String) -> ImageBitmap? = { null },
    pictureVersions: Map<String, Int> = emptyMap(),
    panels: TabletPanels = TabletPanels(),
) {
    val colors = ClipraTheme.colors
    val project = state.project ?: return
    val snackbar = remember { SnackbarHostState() }
    val message = state.message?.let { stringResource(it.textRes()) }
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            callbacks.onDismissMessage()
        }
    }
    var tab by rememberSaveable { mutableStateOf(InspectorTab.Clip) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    // The rail's place: the media bin (null) or a feature's library (#70).
    var pane by rememberSaveable { mutableStateOf<EditorTool?>(null) }
    // In a window narrower than THREE_PANES_MIN_WIDTH, the rail's place and the inspector take
    // turns beside the preview (#354): true while the inspector has that side.
    var inspecting by rememberSaveable { mutableStateOf(state.selectedClipId != null) }
    val library = pane?.let(panels.library)
    // The Audio place is the editor's own: the project's sounds, Import and Record (#70).
    val audio = pane == EditorTool.Audio && library == null
    val place = pane.takeIf { library != null || audio }
    val wide = place?.let(panels.wide) == true
    // What a panel marks on the timeline, such as Edit by text's cuts.
    var marks by remember { mutableStateOf<List<LongRange>>(emptyList()) }
    LaunchedEffect(place) { marks = emptyList() }
    val selected = state.selectedClipId?.let { project.findClip(it) }
    // Tapping a clip, on the timeline or in a panel's list, also brings its inspector (#354).
    val select: (String?) -> Unit = { id ->
        if (id != null) inspecting = true
        callbacks.timeline.onSelect(id)
    }
    val timelineActions = remember(callbacks.timeline) {
        val actions = callbacks.timeline
        TimelineActions(
            onSeek = actions.onSeek,
            onZoom = actions.onZoom,
            onSelect = select,
            onMove = actions.onMove,
            onTrim = actions.onTrim,
            onAddMedia = actions.onAddMedia,
            onTransition = actions.onTransition,
            onMoveKeyframe = actions.onMoveKeyframe,
            onMissing = actions.onMissing,
        )
    }
    val scope = PanelScope(
        clipId = selected?.second?.id,
        playheadUs = state.playheadUs,
        onSelect = { select(it) },
        onSeek = { callbacks.timeline.onSeek(it) },
        onOpen = { tool ->
            if (panels.library(tool) != null) {
                pane = tool
                inspecting = false
            } else {
                callbacks.onTool(tool)
            }
        },
        onMarks = { marks = it },
    )
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .safeDrawingPadding()
            .testTag("screen:TabletEditor"),
    ) {
        // Below Material's large width class, one pane beside the preview: the rail's place
        // (always while recording a voiceover) or the inspector (#354).
        val turns = maxWidth < THREE_PANES_MIN_WIDTH.dp
        val voiceover = state.voiceover
        val showPlace = !fullscreen && (!turns || wide || voiceover != null || !inspecting)
        val showInspector = !fullscreen && !wide && (!turns || !showPlace)
        Column(modifier = Modifier.fillMaxSize()) {
            Header(project, state, callbacks)
            Row(modifier = Modifier.weight(MAIN_WEIGHT).fillMaxWidth()) {
                if (!fullscreen) {
                    val rail = listOf(
                        NavItem(stringResource(R.string.editor_tablet_media), ClipraIcons.Image),
                        NavItem(stringResource(R.string.editor_tool_audio), ClipraIcons.Music),
                        NavItem(stringResource(R.string.editor_tool_text), ClipraIcons.Text),
                        NavItem(stringResource(R.string.editor_tool_effects), ClipraIcons.Effects),
                        NavItem(
                            stringResource(R.string.editor_tool_transitions),
                            ClipraIcons.Transition,
                        ),
                        NavItem(
                            stringResource(R.string.editor_tool_captions),
                            ClipraIcons.Captions,
                        ),
                    )
                    // Edit by text belongs to Captions, as on TabletTranscript.
                    val open = place?.let {
                        val shown = if (it == EditorTool.Transcript) EditorTool.Captions else it
                        railTools.indexOf(shown) + 1
                    } ?: 0
                    ToolRail(
                        items = rail,
                        // While the inspector has the side, no place is open.
                        selectedIndex = if (showPlace) open else -1,
                        onSelect = { index ->
                            val tool = railTools.getOrNull(index - 1)
                            when {
                                tool != null && tool != EditorTool.Audio &&
                                    panels.library(tool) == null -> callbacks.onTool(tool)

                                // The open place again gives the side back to the inspector.
                                turns && showPlace && !wide && index == open -> inspecting = true

                                else -> {
                                    pane = tool
                                    inspecting = false
                                }
                            }
                        },
                        modifier = Modifier.edge(colors.borderSubtle, end = true),
                    )
                }
                if (showPlace) {
                    val width = if (wide) {
                        Modifier.weight(WIDE_WEIGHT)
                    } else {
                        Modifier.width(BIN_WIDTH.dp)
                    }
                    val left = width
                        .fillMaxHeight()
                        .edge(colors.borderSubtle, end = true)
                    if (voiceover != null) {
                        // Recording a voiceover (#41) takes the left pane, as on TabletAudio.
                        VoiceoverPanel(voiceover, callbacks.voiceover, left)
                    } else if (library != null) {
                        library(scope, left)
                    } else if (audio) {
                        AudioLibrary(
                            project = project,
                            selectedClipId = state.selectedClipId,
                            onSelect = { select(it) },
                            onImport = callbacks.onPickAudio,
                            onRecord = callbacks.onVoiceover,
                            modifier = left,
                        )
                    } else {
                        MediaBin(
                            project = project,
                            onImport = callbacks.onPickVisual,
                            onAdd = actions.onAddMedia,
                            thumbnail = thumbnail,
                            pictureVersions = pictureVersions,
                            modifier = left,
                        )
                    }
                }
                PreviewPane(
                    project = project,
                    state = state,
                    playing = playing,
                    callbacks = callbacks,
                    fullscreen = fullscreen,
                    onFullscreen = { fullscreen = it },
                    preview = preview,
                    overlay = previewOverlay,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                if (showInspector) {
                    val right = Modifier
                        .width(INSPECTOR_WIDTH.dp)
                        .fillMaxHeight()
                        .edge(colors.borderSubtle, start = true)
                    // A feature's own inspector for the clips it edits, such as text (#70).
                    val inspector = panels.inspector(place, selected?.second)
                    if (inspector != null) {
                        inspector(scope, right)
                    } else {
                        Inspector(
                            project = project,
                            selected = selected,
                            tab = tab,
                            onTab = { tab = it },
                            callbacks = callbacks,
                            actions = actions.inspector,
                            playheadUs = state.playheadUs,
                            modifier = right,
                        )
                    }
                }
            }
            if (!fullscreen) {
                Column(
                    modifier = Modifier
                        .weight(TIMELINE_WEIGHT)
                        .fillMaxWidth()
                        .background(colors.timelineBackground)
                        .edge(colors.borderSubtle, top = true),
                ) {
                    TabletToolbar(
                        state = state,
                        selected = selected?.second,
                        callbacks = callbacks,
                        actions = actions,
                        onSpeed = {
                            tab = InspectorTab.Speed
                            inspecting = true
                        },
                    )
                    Timeline(
                        project = project,
                        playheadUs = state.playheadUs,
                        // Wider than the phone's at the same zoom, as on the board.
                        dpPerSecond = state.dpPerSecond * TABLET_SCALE,
                        selectedClipId = state.selectedClipId,
                        missingMedia = state.missingMedia,
                        actions = timelineActions,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        filmstrip = filmstrip,
                        waveforms = waveforms,
                        beats = state.beats,
                        headers = actions.layers,
                        snap = state.snap,
                        marked = marks,
                        previewOnlyMedia = state.previewOnlyMedia,
                    )
                }
            }
        }
        SnackbarHost(
            snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp),
        )
    }
}

/**
 * Close, the project and its format, undo and redo, the format chip and Export. The name and the
 * format under it are one button that renames the project (#421): the name alone is too low for a
 * touch target.
 */
@Composable
private fun Header(project: Project, state: EditorUiState, callbacks: EditorCallbacks) {
    val colors = ClipraTheme.colors
    val type = ClipraTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .edge(colors.borderSubtle, bottom = true)
            .padding(start = 8.dp, end = 16.dp)
            .testTag("header"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconAction(
            icon = ClipraIcons.Close,
            contentDescription = stringResource(R.string.editor_tablet_close),
            onClick = callbacks.onClose,
            modifier = Modifier.testTag("close"),
        )
        Image(
            painter = painterResource(ClipraIcons.Logo),
            contentDescription = null,
            modifier = Modifier.size(32.dp),
        )
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HeaderTitleButton(
                title = project.name,
                style = type.headerTitle,
                onClickLabel = stringResource(R.string.editor_rename),
                onClick = callbacks.onRename,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                val whole = formatLine(project.format, state.makingProxies, short = false)
                BoxWithConstraints {
                    val measurer = rememberTextMeasurer()
                    // The line gets its short form, without "auto-saved", only when the whole
                    // line still does not fit the room the header leaves it (#379).
                    val fits = measurer.measure(whole, type.meta, softWrap = false, maxLines = 1)
                        .size.width <= constraints.maxWidth
                    Text(
                        text = if (fits) {
                            whole
                        } else {
                            formatLine(project.format, state.makingProxies, short = true)
                        },
                        style = type.meta,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconAction(
                icon = ClipraIcons.Undo,
                contentDescription = stringResource(R.string.editor_undo),
                onClick = callbacks.onUndo,
                enabled = state.canUndo,
                modifier = Modifier.testTag("undo"),
            )
            IconAction(
                icon = ClipraIcons.Redo,
                contentDescription = stringResource(R.string.editor_redo),
                onClick = callbacks.onRedo,
                enabled = state.canRedo,
                modifier = Modifier.testTag("redo"),
            )
        }
        FormatChip(project.format)
        PrimaryButton(
            text = stringResource(R.string.editor_export),
            onClick = callbacks.onExport,
            leadingIcon = ClipraIcons.Export,
            compact = true,
            enabled = project.durationUs > 0,
            modifier = Modifier.testTag("export"),
        )
    }
}

/**
 * "16:9 · 3840×2160 · 30 fps · proxies · auto-saved", with "making proxies" while they are made
 * (#217). The [short] form drops the last part ("auto-saved"), for when the whole line does not
 * fit the room the header leaves it (#379).
 */
@Composable
private fun formatLine(format: Format, makingProxies: Boolean, short: Boolean): String {
    val size = format.outputSize
    val stringRes = if (short) {
        R.string.editor_tablet_format_line_short
    } else {
        R.string.editor_tablet_format_line
    }
    return stringResource(
        stringRes,
        format.ratio.label,
        size.width,
        size.height,
        format.frameRate.fps,
        proxyState(makingProxies),
    )
}

/** The project's ratio and resolution, as a chip beside Export. */
@Composable
private fun FormatChip(format: Format) {
    val colors = ClipraTheme.colors
    Row(
        modifier = Modifier
            .height(40.dp)
            .clip(ClipraTheme.shapes.button)
            .background(colors.surfaceRaised)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ClipraIcon(icon = ClipraIcons.Reframe, contentDescription = null, size = 18.dp)
        Text(
            text = stringResource(
                R.string.editor_tablet_format_chip,
                format.ratio.label,
                format.resolution.label,
            ),
            style = ClipraTheme.typography.chip,
            color = colors.textPrimary,
        )
    }
}

/** The preview at the project's ratio, then the timecode, transport and fit readout. */
@Composable
private fun PreviewPane(
    project: Project,
    state: EditorUiState,
    playing: Boolean,
    callbacks: EditorCallbacks,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
    preview: @Composable () -> Unit,
    overlay: @Composable () -> Unit,
    modifier: Modifier,
) {
    val colors = ClipraTheme.colors
    var shownWidth by remember { mutableIntStateOf(0) }
    Column(
        modifier = modifier
            .padding(start = 24.dp, end = 24.dp, top = 12.dp)
            .testTag("preview-pane"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            val format = project.format
            Box(
                modifier = Modifier
                    .aspectRatio(
                        format.ratio.width.toFloat() / format.ratio.height,
                        matchHeightConstraintsFirst = true,
                    )
                    .onSizeChanged { shownWidth = it.width }
                    .testTag("preview"),
            ) {
                preview()
            }
            overlay()
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("transport"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportTime(state.playheadUs, project.durationUs, Modifier.weight(1f))
            IconAction(
                icon = ClipraIcons.SkipBack,
                contentDescription = stringResource(R.string.editor_previous_frame),
                onClick = { callbacks.onStepFrame(false) },
                modifier = Modifier.testTag("previous-frame"),
            )
            PlayButton(playing, callbacks.onPlayPause)
            IconAction(
                icon = ClipraIcons.SkipForward,
                contentDescription = stringResource(R.string.editor_next_frame),
                onClick = { callbacks.onStepFrame(true) },
                modifier = Modifier.testTag("next-frame"),
            )
            BoxWithConstraints(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                // How big the preview is against the output: "Fit · 14%".
                val percent = if (shownWidth > 0) {
                    (shownWidth * 100f / project.format.outputSize.width).roundToInt()
                        .coerceAtLeast(1)
                } else {
                    null
                }
                val fit = percent?.let { stringResource(R.string.editor_tablet_fit, it) }
                val style = transportTextStyle()
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                // The readout gives way, whole, when Full screen leaves it no room (#354).
                val fits = fit != null && with(density) {
                    val text = measurer.measure(fit, style, softWrap = false, maxLines = 1).size
                    val padding = FIT_PADDING_H.dp.roundToPx() * 2
                    text.width + padding + ClipraDimens.TouchTarget.roundToPx() <=
                        constraints.maxWidth &&
                        text.height + FIT_PADDING_V.dp.roundToPx() * 2 <= constraints.maxHeight
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (fit != null && fits) {
                        Text(
                            text = fit,
                            style = style,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(ClipraTheme.shapes.button)
                                .background(colors.surface)
                                .padding(horizontal = FIT_PADDING_H.dp, vertical = FIT_PADDING_V.dp)
                                .testTag("fit"),
                        )
                    }
                    IconAction(
                        icon = ClipraIcons.Reframe,
                        contentDescription = stringResource(
                            if (fullscreen) {
                                R.string.editor_tablet_exit_fullscreen
                            } else {
                                R.string.editor_tablet_fullscreen
                            },
                        ),
                        onClick = { onFullscreen(!fullscreen) },
                        tint = if (fullscreen) colors.accent else colors.textPrimary,
                        modifier = Modifier.testTag("fullscreen"),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayButton(playing: Boolean, onClick: () -> Unit) {
    val colors = ClipraTheme.colors
    Surface(
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = 8.dp)
            .size(56.dp)
            .semantics { role = Role.Button }
            .testTag("play"),
        shape = CircleShape,
        color = colors.textPrimary,
        contentColor = colors.background,
    ) {
        Box(contentAlignment = Alignment.Center) {
            ClipraIcon(
                icon = if (playing) ClipraIcons.Pause else ClipraIcons.Play,
                contentDescription = stringResource(
                    if (playing) R.string.editor_pause else R.string.editor_play,
                ),
                size = 24.dp,
            )
        }
    }
}

/** A 1 dp line along one or more edges, as the board divides its panes. */
internal fun Modifier.edge(
    color: Color,
    start: Boolean = false,
    top: Boolean = false,
    end: Boolean = false,
    bottom: Boolean = false,
): Modifier = drawBehind {
    val width = 1.dp.toPx()
    val half = width / 2
    if (start) drawLine(color, Offset(half, 0f), Offset(half, size.height), width)
    if (end) {
        drawLine(
            color,
            Offset(size.width - half, 0f),
            Offset(size.width - half, size.height),
            width,
        )
    }
    if (top) drawLine(color, Offset(0f, half), Offset(size.width, half), width)
    if (bottom) {
        drawLine(
            color,
            Offset(0f, size.height - half),
            Offset(size.width, size.height - half),
            width,
        )
    }
}

/**
 * The board's 400 dp of panes over 320 dp of timeline, as shares of the height; the panes get a
 * little more, so the rail still fits above a system navigation bar.
 */
private const val MAIN_WEIGHT = 420f
private const val TIMELINE_WEIGHT = 300f
private const val BIN_WIDTH = 300

/** A wide library against the preview's 1, as TabletTranscript's text beside its preview. */
private const val WIDE_WEIGHT = 1.05f
private const val INSPECTOR_WIDTH = 320

/**
 * Material's large width class (1200 dp). Narrower windows are its expanded class, for which
 * Material recommends two panes, so the rail's place and the inspector take turns beside the
 * preview (#354): with both, an 840 dp window left the preview 100 dp.
 */
private const val THREE_PANES_MIN_WIDTH = 1200

/** The Fit readout's padding, sideways and up and down, in dp. */
private const val FIT_PADDING_H = 12
private const val FIT_PADDING_V = 10

/** The tablet timeline is 48 dp a second where the phone's is 32. */
private const val TABLET_SCALE =
    TimelineGeometry.TABLET_DP_PER_SECOND / TimelineGeometry.DEFAULT_DP_PER_SECOND
