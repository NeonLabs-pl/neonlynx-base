package tech.idct.clipra.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.designsystem.component.ClipraIcon
import tech.idct.clipra.core.designsystem.component.HeaderNavigation
import tech.idct.clipra.core.designsystem.component.IconAction
import tech.idct.clipra.core.designsystem.component.NavItem
import tech.idct.clipra.core.designsystem.component.PrimaryButton
import tech.idct.clipra.core.designsystem.component.ScreenHeader
import tech.idct.clipra.core.designsystem.component.ToolStrip
import tech.idct.clipra.core.designsystem.icon.ClipraIcons
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.Keyframes
import tech.idct.clipra.core.model.keyframeTimes
import tech.idct.clipra.feature.editor.layers.isVisual
import tech.idct.clipra.feature.editor.timeline.Timeline
import tech.idct.clipra.feature.editor.timeline.TimelineActions
import tech.idct.clipra.feature.editor.voiceover.VoiceoverActions
import tech.idct.clipra.feature.editor.voiceover.VoiceoverPanel
import kotlin.math.abs

/** Tools that open another feature's screen; the app connects them. */
enum class EditorTool {
    Audio,
    Text,
    Filters,
    Transitions,
    Captions,

    /** The project's captions (#45), when it has them. */
    CaptionsEdit,
    Transcript,
    Color,
    Cutout,
    Reframe,
    Masks,
    Layer,

    /** The Speed board (#22) for the selected clip. */
    Speed,

    /** The effect stack (#29) of the selected clip. */
    Effects,

    /** The Animate board (#33) of the selected clip. */
    Animate,

    /** The Stabilize sheet (#54) of the selected video clip. */
    Stabilize,
}

/** Everything the editor screen can ask for. */
class EditorCallbacks(
    val onClose: () -> Unit,
    val onExport: () -> Unit,
    val onTool: (EditorTool) -> Unit,
    val onPlayPause: () -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onPickVisual: () -> Unit,
    val onPickAudio: () -> Unit,
    val onPickReplacement: () -> Unit,
    val onSplit: () -> Unit,
    val onDuplicate: () -> Unit,
    val onDelete: () -> Unit,
    val onFreeze: () -> Unit,
    /** Plays the selected clip backwards, or forwards again (#22). */
    val onReverse: () -> Unit = {},
    val onExtract: () -> Unit,
    /** Linked (#184): unlinks the selected clip, or links it with the clip tapped next. */
    val onLinked: () -> Unit = {},
    val onLayers: () -> Unit,
    val onCrop: () -> Unit,
    val onDismissMessage: () -> Unit,
    val timeline: TimelineActions,
    /** Adds a keyframe to the selected clip at the playhead, or deletes the one there (#21). */
    val onKeyframe: () -> Unit = {},
    /** Opens the voiceover panel (#41). */
    val onVoiceover: () -> Unit = {},
    /** Adds an adjustment clip (#23) at the playhead. */
    val onAddAdjustment: () -> Unit = {},
    val voiceover: VoiceoverActions = VoiceoverActions({}, {}, {}, {}),
    /** Cut left and Cut right (#293) on the selected clip, at the playhead. */
    val onCutLeft: () -> Unit = {},
    val onCutRight: () -> Unit = {},
    /** Moves the playhead by one frame, forward or back (#342). */
    val onStepFrame: (forward: Boolean) -> Unit = {},
    /** Moves a layer to [toIndex] (0 = L1), from the quick actions' Layer order (#293). */
    val onMoveLayer: (layerId: String, toIndex: Int) -> Unit = { _, _ -> },
    /** Copy, Cut and Paste of the selected clip (#340); Paste puts it at the playhead. */
    val onCopy: () -> Unit = {},
    val onCut: () -> Unit = {},
    val onPaste: () -> Unit = {},
    /** Opens Rename project (#421), from the project's name in the header. */
    val onRename: () -> Unit = {},
)

/**
 * The phone editor (Editor board): header with close and Export, the preview, the transport
 * (timecode, play, undo, redo, keyframe), the timeline and the tool strip, which swaps to the
 * clip tools while a clip is selected, with the quick actions above them (#293).
 */
@Composable
fun EditorScreen(
    state: EditorUiState,
    playing: Boolean,
    callbacks: EditorCallbacks,
    preview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    previewOverlay: @Composable () -> Unit = {},
    filmstrip: @Composable (
        tech.idct.clipra.core.model.Clip,
        Float,
        Float,
    ) -> Unit = { _, _, _ -> },
    waveforms: tech.idct.clipra.feature.editor.timeline.WaveformLoader? = null,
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
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .safeDrawingPadding()
            .testTag("screen:Editor"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            ScreenHeader(
                title = project.name,
                subtitle = formatLine(project.format, state.makingProxies),
                // Beside Export a phone cuts the line (#391), and while proxies are made it is
                // cut at every width, so the line gets its own line instead.
                subtitleOwnLine = true,
                navigation = HeaderNavigation.Close,
                onNavigate = callbacks.onClose,
                onTitle = callbacks.onRename,
                onTitleLabel = stringResource(R.string.editor_rename),
                modifier = Modifier.testTag("header"),
                actions = {
                    PrimaryButton(
                        text = stringResource(R.string.editor_export),
                        onClick = callbacks.onExport,
                        leadingIcon = ClipraIcons.Export,
                        compact = true,
                        enabled = project.durationUs > 0,
                        modifier = Modifier.testTag("export"),
                    )
                },
            )
            PreviewArea(project.format, preview, previewOverlay)
            Transport(state, playing, callbacks)
            Timeline(
                project = project,
                playheadUs = state.playheadUs,
                dpPerSecond = state.dpPerSecond,
                selectedClipId = state.selectedClipId,
                missingMedia = state.missingMedia,
                actions = callbacks.timeline,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                filmstrip = filmstrip,
                waveforms = waveforms,
                beats = state.beats,
                previewOnlyMedia = state.previewOnlyMedia,
            )
            val voiceover = state.voiceover
            if (voiceover != null) {
                VoiceoverPanel(voiceover, callbacks.voiceover)
            } else {
                state.selectedClipId?.let { QuickActions(project, it, state.playheadUs, callbacks) }
                Tools(state.selectedClipId != null, state.canPaste, callbacks)
            }
        }
        SnackbarHost(
            snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp),
        )
    }
}

/** "9:16 · FHD · 30 fps · proxies", or "making proxies" while they are made (#217). */
@Composable
private fun formatLine(format: Format, makingProxies: Boolean): String = stringResource(
    R.string.editor_format_line,
    format.ratio.label,
    format.resolution.label,
    format.frameRate.fps,
    proxyState(makingProxies),
)

/** The header's word on the proxies (#217): ready, or still being made. */
@Composable
internal fun proxyState(making: Boolean): String =
    stringResource(if (making) R.string.editor_proxies_making else R.string.editor_proxies)

/**
 * The preview, letterboxed in black at the project's ratio. [overlay] covers the whole area,
 * since a moved clip's handles can sit beyond the frame, and is clipped to it.
 */
@Composable
private fun PreviewArea(
    format: Format,
    content: @Composable () -> Unit,
    overlay: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(360.dp)
            .clipToBounds()
            .background(ClipraTheme.colors.ad.background),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(
                    format.ratio.width.toFloat() / format.ratio.height,
                    matchHeightConstraintsFirst = true,
                )
                .testTag("preview"),
        ) {
            content()
        }
        overlay()
    }
}

@Composable
private fun Transport(state: EditorUiState, playing: Boolean, callbacks: EditorCallbacks) {
    val colors = ClipraTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(start = 16.dp, end = 8.dp)
            .testTag("transport"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportTime(state.playheadUs, state.project?.durationUs ?: 0, Modifier.weight(1f))
        Surface(
            onClick = callbacks.onPlayPause,
            modifier = Modifier
                .size(44.dp)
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
                    size = 20.dp,
                )
            }
        }
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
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
            // On the selected clip at the playhead; lit when a keyframe is there (#21).
            val selected = state.selectedClipId?.let { state.project?.findClip(it)?.second }
            val time = selected?.let { state.playheadUs - it.startUs }
            val keyed = selected != null && time != null &&
                selected.keyframeTimes.any { abs(it - time) <= Keyframes.SNAP_US }
            IconAction(
                icon = ClipraIcons.Keyframe,
                contentDescription = stringResource(
                    if (keyed) R.string.editor_keyframe_delete else R.string.editor_keyframe,
                ),
                onClick = callbacks.onKeyframe,
                enabled = selected != null && selected.isVisual() && time in 0..selected.durationUs,
                tint = if (keyed) colors.accent else colors.textPrimary,
                modifier = Modifier.testTag("keyframe"),
            )
        }
    }
}

/** A tool on a strip and what it does. */
private class Tool(val item: NavItem, val action: () -> Unit)

@Composable
private fun tool(label: Int, icon: Int, action: () -> Unit) =
    Tool(NavItem(stringResource(label), icon), action)

/** Paste (#340): the copied clip at the playhead. */
@Composable
private fun pasteTool(callbacks: EditorCallbacks) =
    tool(R.string.editor_tool_paste, ClipraIcons.Paste, callbacks.onPaste)

/**
 * The tool strip: the main tools with nothing selected, the clip tools with a clip selected.
 * The strips have no disabled state, so Paste (#340) is on them only while a clip is copied.
 */
@Composable
private fun Tools(clipSelected: Boolean, canPaste: Boolean, callbacks: EditorCallbacks) {
    var adding by remember { mutableStateOf(false) }
    val tools = if (clipSelected) {
        clipTools(callbacks, canPaste)
    } else {
        mainTools(callbacks, canPaste) { adding = true }
    }
    Box {
        key(clipSelected) {
            ToolStrip(
                tools = tools.map { it.item },
                onTool = { item -> tools.first { it.item == item }.action() },
                onClose = if (clipSelected) ({ callbacks.timeline.onSelect(null) }) else null,
                modifier = Modifier.testTag(if (clipSelected) "clip-tools" else "main-tools"),
            )
        }
        DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_add_visual)) },
                onClick = {
                    adding = false
                    callbacks.onPickVisual()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_add_audio)) },
                onClick = {
                    adding = false
                    callbacks.onPickAudio()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_add_voiceover)) },
                onClick = {
                    adding = false
                    callbacks.onVoiceover()
                },
                leadingIcon = {
                    ClipraIcon(icon = ClipraIcons.Microphone, contentDescription = null)
                },
                modifier = Modifier.testTag("add-voiceover"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.editor_add_adjustment)) },
                onClick = {
                    adding = false
                    callbacks.onAddAdjustment()
                },
                leadingIcon = {
                    ClipraIcon(icon = ClipraIcons.Effects, contentDescription = null)
                },
                modifier = Modifier.testTag("add-adjustment"),
            )
        }
    }
}

/** With nothing selected (Editor--no-clip-selected); Paste after Add while a clip is copied. */
@Composable
private fun mainTools(
    callbacks: EditorCallbacks,
    canPaste: Boolean,
    onAdd: () -> Unit,
): List<Tool> {
    val open = callbacks.onTool
    return listOfNotNull(
        tool(R.string.editor_tool_add, ClipraIcons.Add, onAdd),
        pasteTool(callbacks).takeIf { canPaste },
        tool(R.string.editor_tool_audio, ClipraIcons.Audio) { open(EditorTool.Audio) },
        tool(R.string.editor_tool_text, ClipraIcons.Text) { open(EditorTool.Text) },
        tool(R.string.editor_tool_layers, ClipraIcons.Layers, callbacks.onLayers),
        tool(R.string.editor_tool_filters, ClipraIcons.Filters) { open(EditorTool.Filters) },
        tool(
            R.string.editor_tool_transitions,
            ClipraIcons.Transition,
        ) { open(EditorTool.Transitions) },
        tool(R.string.editor_tool_captions, ClipraIcons.Captions) { open(EditorTool.Captions) },
        tool(
            R.string.editor_tool_transcript,
            ClipraIcons.EditByText,
        ) { open(EditorTool.Transcript) },
        tool(R.string.editor_tool_color, ClipraIcons.Color) { open(EditorTool.Color) },
        tool(R.string.editor_tool_cutout, ClipraIcons.Cutout) { open(EditorTool.Cutout) },
        tool(R.string.editor_tool_reframe, ClipraIcons.Reframe) { open(EditorTool.Reframe) },
        tool(R.string.editor_tool_masks, ClipraIcons.Mask) { open(EditorTool.Masks) },
    )
}

/**
 * With a clip selected, in the Editor board's order; Copy, Cut and Paste (#340), which no board
 * shows, after Duplicate.
 */
@Composable
private fun clipTools(callbacks: EditorCallbacks, canPaste: Boolean): List<Tool> {
    val open = callbacks.onTool
    return listOfNotNull(
        tool(R.string.editor_tool_split, ClipraIcons.Split, callbacks.onSplit),
        tool(R.string.editor_tool_speed, ClipraIcons.Speed) { open(EditorTool.Speed) },
        tool(R.string.editor_tool_audio, ClipraIcons.Audio) { open(EditorTool.Audio) },
        tool(R.string.editor_tool_filters, ClipraIcons.Filters) { open(EditorTool.Filters) },
        tool(R.string.editor_tool_effects, ClipraIcons.Effects) { open(EditorTool.Effects) },
        tool(R.string.editor_tool_mask, ClipraIcons.Mask) { open(EditorTool.Masks) },
        tool(R.string.editor_tool_layer, ClipraIcons.Layers) { open(EditorTool.Layer) },
        tool(R.string.editor_tool_animate, ClipraIcons.Keyframe) { open(EditorTool.Animate) },
        tool(R.string.editor_tool_text, ClipraIcons.Text) { open(EditorTool.Text) },
        tool(R.string.editor_tool_color, ClipraIcons.Color) { open(EditorTool.Color) },
        tool(R.string.editor_tool_cutout, ClipraIcons.Cutout) { open(EditorTool.Cutout) },
        tool(R.string.editor_tool_stabilize, ClipraIcons.Stabilize) { open(EditorTool.Stabilize) },
        tool(R.string.editor_tool_linked, ClipraIcons.Link, callbacks.onLinked),
        tool(R.string.editor_tool_duplicate, ClipraIcons.Duplicate, callbacks.onDuplicate),
        tool(R.string.editor_tool_copy, ClipraIcons.Copy, callbacks.onCopy),
        tool(R.string.editor_tool_cut, ClipraIcons.Cut, callbacks.onCut),
        pasteTool(callbacks).takeIf { canPaste },
        tool(R.string.editor_tool_delete, ClipraIcons.Delete, callbacks.onDelete),
        tool(R.string.editor_tool_crop, ClipraIcons.Crop, callbacks.onCrop),
        tool(R.string.editor_tool_freeze, ClipraIcons.Freeze, callbacks.onFreeze),
        tool(R.string.editor_tool_reverse, ClipraIcons.Reverse, callbacks.onReverse),
        tool(R.string.editor_tool_extract, ClipraIcons.Music, callbacks.onExtract),
        tool(R.string.editor_tool_replace, ClipraIcons.Replace, callbacks.onPickReplacement),
    )
}

internal fun EditorMessage.textRes(): Int = when (this) {
    EditorMessage.LayerLocked -> R.string.editor_message_locked
    EditorMessage.NoRoom -> R.string.editor_message_no_room
    EditorMessage.CantSplitHere -> R.string.editor_message_out_of_range
    EditorMessage.NotAvailable -> R.string.editor_message_not_available
    EditorMessage.ImportFailed -> R.string.editor_message_import_failed
    EditorMessage.NeedsPicture -> R.string.editor_message_needs_picture
    EditorMessage.NeedsCut -> R.string.editor_message_needs_cut
    EditorMessage.NeedsSound -> R.string.editor_message_needs_sound
    EditorMessage.NeedsMicrophone -> R.string.editor_message_needs_microphone
    EditorMessage.PickClipToLink -> R.string.editor_message_pick_link
    EditorMessage.Unlinked -> R.string.editor_message_unlinked
    EditorMessage.MicrophoneUnavailable -> R.string.editor_message_mic_unavailable
    EditorMessage.NotSaved -> R.string.editor_message_not_saved
    EditorMessage.OriginalMissing -> R.string.editor_message_original_missing
    EditorMessage.Relinked -> R.string.editor_message_relinked
    EditorMessage.RelinkWrongKind -> R.string.editor_message_relink_wrong_kind
}
