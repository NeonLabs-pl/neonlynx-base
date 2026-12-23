package tech.idct.clipra.feature.editor

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.idct.clipra.core.data.di.ApplicationScope
import tech.idct.clipra.core.data.project.OpenProjects
import tech.idct.clipra.core.data.project.ProjectSession
import tech.idct.clipra.core.engine.media.Cutouts
import tech.idct.clipra.core.engine.media.DecodedSounds
import tech.idct.clipra.core.engine.media.Loudness
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.MediaImporter
import tech.idct.clipra.core.engine.media.ProjectMediaResolver
import tech.idct.clipra.core.engine.media.Proxies
import tech.idct.clipra.core.engine.media.Recording
import tech.idct.clipra.core.engine.media.ReversedSounds
import tech.idct.clipra.core.engine.media.ReversedVideos
import tech.idct.clipra.core.engine.media.SoundAnalyzer
import tech.idct.clipra.core.engine.media.Stabilizer
import tech.idct.clipra.core.engine.media.Thumbnails
import tech.idct.clipra.core.engine.media.VoiceCleaner
import tech.idct.clipra.core.engine.media.VoiceRecorder
import tech.idct.clipra.core.model.Animation
import tech.idct.clipra.core.model.AudioSettings
import tech.idct.clipra.core.model.AutoColor
import tech.idct.clipra.core.model.BlendMode
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.ColorGrade
import tech.idct.clipra.core.model.ColorStats
import tech.idct.clipra.core.model.Easing
import tech.idct.clipra.core.model.Keyframed
import tech.idct.clipra.core.model.LoudnessTargets
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Speed
import tech.idct.clipra.core.model.Stabilization
import tech.idct.clipra.core.model.TextColors
import tech.idct.clipra.core.model.TextFonts
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.core.model.Transform
import tech.idct.clipra.core.model.VoiceCleanup
import tech.idct.clipra.core.model.VoiceEngine
import tech.idct.clipra.core.model.edit.AddAdjustment
import tech.idct.clipra.core.model.edit.AddClip
import tech.idct.clipra.core.model.edit.AddLayer
import tech.idct.clipra.core.model.edit.AddSound
import tech.idct.clipra.core.model.edit.AddText
import tech.idct.clipra.core.model.edit.AddToMosaic
import tech.idct.clipra.core.model.edit.CopiedClips
import tech.idct.clipra.core.model.edit.CutClip
import tech.idct.clipra.core.model.edit.DeleteClip
import tech.idct.clipra.core.model.edit.DuplicateClip
import tech.idct.clipra.core.model.edit.Edge
import tech.idct.clipra.core.model.edit.EditCommand
import tech.idct.clipra.core.model.edit.EditRejected
import tech.idct.clipra.core.model.edit.ExtractAudio
import tech.idct.clipra.core.model.edit.FreezeFrame
import tech.idct.clipra.core.model.edit.KeyframeTarget
import tech.idct.clipra.core.model.edit.LayerTarget
import tech.idct.clipra.core.model.edit.LinkClips
import tech.idct.clipra.core.model.edit.MoveClip
import tech.idct.clipra.core.model.edit.MoveKeyframe
import tech.idct.clipra.core.model.edit.MoveLayer
import tech.idct.clipra.core.model.edit.PasteClips
import tech.idct.clipra.core.model.edit.PasteColor
import tech.idct.clipra.core.model.edit.RelinkMedia
import tech.idct.clipra.core.model.edit.RenameProject
import tech.idct.clipra.core.model.edit.ReplaceMedia
import tech.idct.clipra.core.model.edit.SetAnimation
import tech.idct.clipra.core.model.edit.SetAudio
import tech.idct.clipra.core.model.edit.SetBlend
import tech.idct.clipra.core.model.edit.SetCell
import tech.idct.clipra.core.model.edit.SetColor
import tech.idct.clipra.core.model.edit.SetKeyframeEasing
import tech.idct.clipra.core.model.edit.SetLayerHidden
import tech.idct.clipra.core.model.edit.SetLayerLocked
import tech.idct.clipra.core.model.edit.SetLayerMuted
import tech.idct.clipra.core.model.edit.SetSpeed
import tech.idct.clipra.core.model.edit.SetStabilize
import tech.idct.clipra.core.model.edit.SetTransform
import tech.idct.clipra.core.model.edit.SplitClip
import tech.idct.clipra.core.model.edit.ToggleKeyframe
import tech.idct.clipra.core.model.edit.TrimClip
import tech.idct.clipra.core.model.edit.UnlinkClip
import tech.idct.clipra.core.model.edit.linkedPartners
import tech.idct.clipra.core.model.edit.randomId
import tech.idct.clipra.core.model.mediaTimeAt
import tech.idct.clipra.core.model.timelineAt
import tech.idct.clipra.feature.editor.stabilize.StabilizeAnalysis
import tech.idct.clipra.feature.editor.timeline.TimelineGeometry
import javax.inject.Inject

/** What the editor shows. [project] is null while the project loads, or if it is gone. */
data class EditorUiState(
    val project: Project? = null,
    val loaded: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val selectedClipId: String? = null,
    val playheadUs: Long = 0,
    val dpPerSecond: Float = TimelineGeometry.DEFAULT_DP_PER_SECOND,
    /** Media whose original can't be read (#213): the export leaves their clips out. */
    val missingMedia: Set<String> = emptySet(),
    /** Of [missingMedia], those the preview still plays from their cached proxy. */
    val previewOnlyMedia: Set<String> = emptySet(),
    /** Proxies of the project's media are queued or being made (#217), as after a cache clear. */
    val makingProxies: Boolean = false,
    val importing: Boolean = false,
    /**
     * Media picked for Home's "Auto captions" (#231) brought sound: Auto captions opens next,
     * see [EditorViewModel.captionsOpened].
     */
    val captionsNext: Boolean = false,
    val message: EditorMessage? = null,
    /** Beat markers (#40): each clip's beats on the timeline, for clips that show them. */
    val beats: Map<String, List<Long>> = emptyMap(),
    /** The voiceover panel (#41), while it is open. */
    val voiceover: VoiceoverState? = null,
    /** The tablet toolbar's Snap and Ripple (#69): moves snap to cuts; deleting closes the gap. */
    val snap: Boolean = true,
    val ripple: Boolean = true,
    /** Linked (#184) was tapped on this clip, which has no links: the next clip tapped joins it. */
    val linkingFrom: String? = null,
    /**
     * A file picked for missing media (#216) that isn't the same file: the editor asks before
     * it takes the missing media's place.
     */
    val relinkCandidate: RelinkCandidate? = null,
    /** Copy or Cut (#340) kept a clip, which Paste puts at the playhead. */
    val canPaste: Boolean = false,
)

/**
 * A file picked for the missing media [mediaId] (#216) whose content differs: [refitted] of its
 * [clips] clips would play another part of it, since it is shorter.
 */
data class RelinkCandidate(
    val mediaId: String,
    val asset: MediaAsset,
    val refitted: Int,
    val clips: Int,
)

/**
 * The voiceover panel (#41): ready, recording (for how long, with the meter's last levels in
 * dBFS, oldest first), or placing what was recorded.
 */
data class VoiceoverState(
    val recording: Boolean = false,
    val elapsedUs: Long = 0,
    val levels: List<Float> = emptyList(),
    val saving: Boolean = false,
)

/** A short note for the user after an edit was refused or media couldn't be read. */
enum class EditorMessage {
    LayerLocked,
    NoRoom,
    CantSplitHere,
    NotAvailable,
    ImportFailed,
    NeedsPicture,
    NeedsCut,
    NeedsSound,
    NeedsMicrophone,
    MicrophoneUnavailable,

    /** Linked (#184) on a clip with no links: the clip tapped next is linked with it. */
    PickClipToLink,

    /** Linked on a linked clip: it moves and gets cut on its own now. */
    Unlinked,

    /** Edits couldn't be saved, as when the phone's storage is full; they are tried again. */
    NotSaved,

    /** The selected clip's original is gone (#213): it plays from its proxy, not in the export. */
    OriginalMissing,

    /** Missing media (#216) got its file back: its clips play again. */
    Relinked,

    /** The file picked for missing media is another kind of media (a photo for a video). */
    RelinkWrongKind,
}

@HiltViewModel
class EditorViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val projects: OpenProjects,
    private val importer: MediaImporter,
    val mediaCache: MediaCache,
    private val proxies: Proxies,
    private val voices: VoiceCleaner,
    private val analyzer: SoundAnalyzer,
    private val recorder: VoiceRecorder,
    private val cutouts: Cutouts,
    private val stabilizer: Stabilizer,
    private val reversedSounds: ReversedSounds,
    private val reversedVideos: ReversedVideos,
    private val decodedSounds: DecodedSounds,
    @param:ApplicationScope private val appScope: CoroutineScope,
    savedState: SavedStateHandle,
) : ViewModel() {
    private val projectId: String? = savedState.get<String>("projectId")
    private var session: ProjectSession? = null
    private val mutableState = MutableStateFlow(EditorUiState())

    /** The voiceover being recorded (#41), where it started, and its meter. */
    private var recording: Recording? = null
    private var recordingStartUs = 0L
    private var meter: Job? = null

    /** Counts the requests to look at the media files again (#213), see [recheckMedia]. */
    private val mediaChecks = MutableStateFlow(0)

    /**
     * What Copy or Cut (#340) kept for Paste. It belongs to the open editor and goes with it:
     * there is no paste into another project.
     */
    private var clipboard: CopiedClips? = null

    /** A Close was refused while saves failed (#402): the next one leaves. See [close]. */
    private var closeRefused = false

    /** The Close whose save is being written, see [close]. */
    private var closing: Job? = null

    val state: StateFlow<EditorUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            val opened = projectId?.let { projects.acquire(it) }
            session = opened
            if (opened == null) {
                mutableState.update { it.copy(loaded = true) }
                return@launch
            }
            // Saving can fail, as when the phone is full; the edits are kept and tried again.
            launch {
                opened.saveFailing.collect { failing ->
                    if (failing) {
                        mutableState.update { it.copy(message = EditorMessage.NotSaved) }
                    } else {
                        // Saved again: the next Close while saves fail is refused again (#402).
                        closeRefused = false
                    }
                }
            }
            // Media that can't be read (#213), when the project's media change and when asked
            // to look again. Every check opens each original, so it stays off the main thread.
            launch {
                combine(
                    opened.state.map { it.project.media }.distinctUntilChanged(),
                    mediaChecks,
                ) { media, _ -> media }
                    .collectLatest { media ->
                        val found = withContext(Dispatchers.IO) {
                            MissingMedia.check(context, mediaCache, media)
                        }
                        mutableState.update {
                            it.copy(missingMedia = found.ids, previewOnlyMedia = found.previewOnly)
                        }
                        // Thumbnails and proxies the cache lost (#217), of the media that can
                        // be read: made again, a proxy not queued twice.
                        val readable = media.filterNot { it.id in found.ids }
                        appScope.launch(Dispatchers.IO) { importer.restore(readable) }
                    }
            }
            // The header says so while proxies of the project's media are made (#217).
            launch {
                combine(
                    opened.state.map { it.project.media }.distinctUntilChanged(),
                    proxies.making,
                ) { media, making -> media.any { it.id in making } }
                    .distinctUntilChanged()
                    .collect { making -> mutableState.update { it.copy(makingProxies = making) } }
            }
            // Beat markers (#40) follow the project and each finished analysis.
            launch {
                combine(opened.state.map { it.project }, mediaCache.voiceVersion) { p, _ -> p }
                    .collectLatest { loadBeats(it) }
            }
            // Reversed clips' sound (#22), made again once a cleaned voice they play is ready,
            // and their picture laid out back to front for the preview (#229), queued once the
            // proxy it is made from is ready. Below Android 12, the media's sound decoded to PCM
            // (#268), which the preview and the export play, queued as clips start to play it.
            launch {
                combine(opened.state.map { it.project }, mediaCache.voiceVersion) { p, _ -> p }
                    .collectLatest {
                        withContext(Dispatchers.IO) {
                            importer.renew(it.media)
                            reversedVideos.requestAll(it)
                            decodedSounds.requestAll(it)
                            reversedSounds.requestAll(it)
                        }
                    }
            }
            // What the cache lost, or was asked for elsewhere, and again once old files were
            // deleted (#437): cleaned voices (#39), person masks (#50), camera motion (#54) and
            // the speech a clip set to duck under all speech goes down for.
            launch {
                combine(
                    opened.state.map { it.project }.distinctUntilChanged(),
                    mediaCache.pictureVersions,
                ) { project, _ -> project }
                    .collect { project ->
                        appScope.launch(Dispatchers.IO) {
                            importer.renew(project.media)
                            voices.requestAll(project)
                            cutouts.requestAll(project)
                            stabilizer.requestAll(project)
                            analyzer.requestSpeech(project)
                        }
                    }
            }
            opened.state.collect { session ->
                mutableState.update { state ->
                    state.copy(
                        project = session.project,
                        loaded = true,
                        canUndo = session.canUndo,
                        canRedo = session.canRedo,
                        selectedClipId = state.selectedClipId?.takeIf {
                            session.project.findClip(it) !=
                                null
                        },
                        // A shorter project (the last clip moved or deleted) ends earlier.
                        playheadUs = state.playheadUs.coerceAtMost(session.project.durationUs),
                    )
                }
            }
        }
    }

    fun select(clipId: String?) {
        val from = state.value.linkingFrom
        if (from != null) {
            // Linked (#184): the clip tapped after it is linked with it; anything else lets go.
            mutableState.update { it.copy(linkingFrom = null) }
            if (clipId != null && clipId != from) {
                edit(LinkClips(from, clipId))
                mutableState.update { it.copy(selectedClipId = from) }
                return
            }
        }
        mutableState.update { state ->
            // A clip whose original is gone says what that means once it is picked (#213).
            val media = clipId?.let { state.project?.findClip(it)?.second?.source?.mediaId }
            val newlyPicked = clipId != state.selectedClipId
            val gone = newlyPicked && media != null && media in state.previewOnlyMedia
            state.copy(
                selectedClipId = clipId,
                message = if (gone) EditorMessage.OriginalMissing else state.message,
            )
        }
    }

    /**
     * Looks at the media files again (#213), as when the editor comes back to the foreground:
     * originals and proxies can go while Clipra is in the background, and access can come back
     * through a picker.
     */
    fun recheckMedia() = mediaChecks.update { it + 1 }

    /**
     * Linked (#184): the selected clip, when linked, goes its own way; when not, the clip tapped
     * next is linked with it.
     */
    fun toggleLinked() {
        val clipId = state.value.selectedClipId ?: return
        val project = state.value.project ?: return
        if (project.linkedPartners(clipId).isNotEmpty()) {
            edit(UnlinkClip(clipId))
            if (state.value.message == null) {
                mutableState.update { it.copy(message = EditorMessage.Unlinked) }
            }
        } else {
            mutableState.update {
                it.copy(linkingFrom = clipId, message = EditorMessage.PickClipToLink)
            }
        }
    }

    fun seek(timeUs: Long) {
        val end = state.value.project?.durationUs ?: 0
        mutableState.update { it.copy(playheadUs = timeUs.coerceIn(0, end)) }
    }

    fun zoom(factor: Float) = mutableState.update {
        val dps = (it.dpPerSecond * factor)
            .coerceIn(TimelineGeometry.MIN_DP_PER_SECOND, TimelineGeometry.MAX_DP_PER_SECOND)
        it.copy(dpPerSecond = dps)
    }

    fun dismissMessage() = mutableState.update { it.copy(message = null) }

    /**
     * The beats (#40) of every clip with beat markers on, on the timeline: from the cache, found
     * now where they are missing (once per media).
     */
    private suspend fun loadBeats(project: Project) {
        val shown = project.layers.flatMap {
            it.clips
        }.filter { it.audio.beats && it.source != null }
        val beats = withContext(Dispatchers.IO) {
            shown.associate { clip ->
                val media = clip.source!!
                val asset = project.asset(media.mediaId)
                val found = asset?.let { analyzer.beats(it) ?: analyzer.prepareBeats(it) }
                clip.id to found?.timesUs.orEmpty()
                    .filter { it in media.inPointUs..media.outPointUs }
                    .mapNotNull { clip.timelineAt(it) }
                    .filter { it in clip.startUs..clip.endUs }
            }
        }
        mutableState.update { it.copy(beats = beats) }
    }

    /** Shows [message], such as why a tool has nothing to work on yet. */
    fun say(message: EditorMessage) = mutableState.update { it.copy(message = message) }

    fun undo() = session?.undo()

    fun redo() = session?.redo()

    /**
     * Renames the project (#421), as an edit: Undo takes it back and autosave writes it. An empty
     * name changes nothing.
     */
    fun rename(name: String) {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) edit(RenameProject(trimmed))
    }

    // Clip tools, on the selected clip.

    fun split() = onSelected { SplitClip(it, state.value.playheadUs) }

    fun delete() = onSelected { DeleteClip(it, ripple = state.value.ripple) }

    /**
     * Cut left (#293): removes the part of the selected clip before the playhead. What is left
     * stays selected, and the playhead goes to its start, so the preview shows the same frame.
     */
    fun cutLeft() = cut(Edge.Start)

    /** Cut right (#293): removes the part of the selected clip after the playhead. */
    fun cutRight() = cut(Edge.End)

    private fun cut(edge: Edge) {
        val clipId = state.value.selectedClipId ?: return
        val opened = session ?: return
        // The clip's right part gets the first new id: Cut left keeps it, Cut right the clip.
        val rightId = randomId()
        val ids = (sequenceOf(rightId) + generateSequence(::randomId)).iterator()
        val keptId = if (edge == Edge.Start) rightId else clipId
        val command = CutClip(clipId, state.value.playheadUs, edge, state.value.ripple, ids::next)
        val refused = opened.edit(command)
        if (refused != null) {
            mutableState.update { it.copy(message = refused.toMessage()) }
            return
        }
        // A caption cut where it shows no words has no part left.
        val kept = opened.project.findClip(keptId)?.second
        mutableState.update { state ->
            state.copy(
                selectedClipId = kept?.id,
                playheadUs = kept?.takeIf { edge == Edge.Start }?.startUs ?: state.playheadUs,
            )
        }
    }

    /**
     * Copy (#340): keeps the selected clip for Paste, with the clips Delete would take along with
     * it, as they are now. A locked layer's clip can be copied too, since nothing changes.
     */
    fun copyClip() {
        val copied = selectedCopy() ?: return
        clipboard = copied
        mutableState.update { it.copy(canPaste = true) }
    }

    /**
     * Cut (#340): Copy, then Delete, as Delete has it (one undo step). The clipboard changes
     * only when the Delete went through: on a locked layer it keeps what it had.
     */
    fun cutClip() {
        val opened = session ?: return
        val copied = selectedCopy() ?: return
        val refused = opened.edit(DeleteClip(copied.clipId, ripple = state.value.ripple))
        if (refused != null) {
            mutableState.update { it.copy(message = refused.toMessage()) }
            return
        }
        clipboard = copied
        mutableState.update { it.copy(canPaste = true) }
    }

    /**
     * Paste (#340): the copied clip at the playhead, and the clips that came with it at their
     * offsets from it, as one undo step. Its copy is selected.
     */
    fun pasteClip() {
        val copied = clipboard ?: return
        val opened = session ?: return
        // The copied clip's copy gets the first new id.
        val pastedId = randomId()
        val ids = (sequenceOf(pastedId) + generateSequence(::randomId)).iterator()
        val refused = opened.edit(PasteClips(copied, state.value.playheadUs, ids::next))
        if (refused != null) {
            mutableState.update { it.copy(message = refused.toMessage()) }
            return
        }
        mutableState.update { it.copy(selectedClipId = pastedId, linkingFrom = null) }
    }

    /** The selected clip and what goes with it, from the project as the session has it now. */
    private fun selectedCopy(): CopiedClips? {
        val clipId = state.value.selectedClipId ?: return null
        val project = session?.project ?: return null
        return try {
            CopiedClips.of(project, clipId)
        } catch (refused: EditRejected) {
            mutableState.update { it.copy(message = refused.toMessage()) }
            null
        }
    }

    fun setSnap(on: Boolean) = mutableState.update { it.copy(snap = on) }

    fun setRipple(on: Boolean) = mutableState.update { it.copy(ripple = on) }

    /** Moves the playhead by one frame of the project's frame rate, forward or back (#342). */
    fun stepFrame(forward: Boolean) {
        val project = state.value.project ?: return
        val frameUs = project.format.frameRate.frameUs
        val now = state.value.playheadUs
        seek(if (forward) now + frameUs else now - frameUs)
    }

    /**
     * Adds an adjustment clip (#23) at the playhead, over every layer, and selects it, ready for
     * a grade or a filter.
     */
    fun addAdjustment() {
        val clip = Clip(randomId(), ClipType.Adjustment, state.value.playheadUs, ADJUSTMENT_US)
        val opened = session ?: return
        val refused = opened.edit(AddAdjustment(clip, randomId()))
        if (refused == null) {
            select(clip.id)
        } else {
            mutableState.update { it.copy(message = refused.toMessage()) }
        }
    }

    /** Grades a picture clip (#28), from the tablet's Color tab; null takes the grade away. */
    fun setColor(clipId: String, grade: ColorGrade?) = edit(SetColor(clipId, grade))

    /** Gives every other picture clip the grade of [clipId] (#28). */
    fun pasteColor(clipId: String) = edit(PasteColor(clipId))

    /** A clip's sound (#36), from the tablet's Audio tab. */
    fun setAudio(clipId: String, audio: AudioSettings) = edit(SetAudio(clipId, audio))

    /**
     * Balances the frame of [clipId] at the playhead, as the Color board's Auto does (#28):
     * exposure, contrast, saturation and casts; the LUT stays.
     */
    fun autoColor(clipId: String) {
        val project = state.value.project ?: return
        val clip = project.findClip(clipId)?.second ?: return
        val asset = mediaOf(clipId) ?: return
        viewModelScope.launch {
            val offset = (state.value.playheadUs - clip.startUs).coerceIn(0, clip.durationUs - 1)
            val time = clip.mediaTimeAt(offset) ?: 0
            val still = withContext(Dispatchers.IO) {
                Thumbnails.still(context, asset, mediaCache, time, AUTO_SIDE)
            } ?: return@launch
            val pixels = IntArray(still.width * still.height)
            still.getPixels(pixels, 0, still.width, 0, 0, still.width, still.height)
            val auto = withContext(Dispatchers.Default) { AutoColor.grade(ColorStats.of(pixels)) }
            val now = state.value.project?.findClip(clipId)?.second ?: return@launch
            val grade = (now.color ?: ColorGrade()).copy(
                exposure = auto.exposure,
                contrast = auto.contrast,
                saturation = auto.saturation,
                temperature = auto.temperature,
                tint = auto.tint,
            )
            edit(SetColor(clipId, grade))
        }
    }

    /**
     * Normalizes a clip's loudness to the social target (#37), from the tablet's Audio tab; the
     * clip is measured on the device first. Off leaves the level alone.
     */
    fun setNormalize(clipId: String, on: Boolean) {
        val project = state.value.project ?: return
        val clip = project.findClip(clipId)?.second ?: return
        if (!on) return edit(SetAudio(clipId, clip.audio.copy(loudnessTarget = null)))
        val source = clip.source ?: return
        val asset = mediaOf(clipId) ?: return
        viewModelScope.launch {
            val measured = withContext(Dispatchers.Default) {
                val media =
                    ProjectMediaResolver(context, mediaCache, forExport = true, maxImageSide = 0)
                val original = media.source(asset) ?: return@withContext null
                runCatching {
                    Loudness.measure(context, original, source.inPointUs, source.outPointUs)
                }.getOrNull()
            }
            if (measured == null) return@launch say(EditorMessage.NeedsSound)
            val now = state.value.project?.findClip(clipId)?.second ?: return@launch
            edit(
                SetAudio(
                    clipId,
                    now.audio.copy(
                        measuredLufs = measured.lufs,
                        truePeakDb = measured.truePeakDb,
                        loudnessTarget = LoudnessTargets.SOCIAL,
                    ),
                ),
            )
        }
    }

    /**
     * Puts the project's media [mediaId] on the timeline at the playhead (the tablet's media
     * bin, #69): on the lowest layer with room for it there, or on a new layer on top.
     */
    fun addToTimeline(mediaId: String) {
        val project = state.value.project ?: return
        val asset = project.asset(mediaId) ?: return
        val duration = if (asset.kind == MediaKind.Photo) PHOTO_DURATION_US else asset.durationUs
        val type = when (asset.kind) {
            MediaKind.Video -> ClipType.Video
            MediaKind.Photo -> ClipType.Photo
            MediaKind.Audio -> ClipType.Audio
        }
        val outPoint = if (asset.kind == MediaKind.Photo) 0 else duration
        // Whole on a Blur project, so the blurred fill shows around it (#334).
        val fit = project.format.background.fitFor(asset.kind)
        val clip = Clip(
            randomId(),
            type,
            state.value.playheadUs,
            duration,
            MediaRef(asset.id, 0, outPoint),
            transform = Keyframed(Transform(fit = fit)),
        )
        val free = project.layers.firstOrNull { layer ->
            !layer.locked && layer.clips.none { it.startUs < clip.endUs && clip.startUs < it.endUs }
        }
        val target = free?.let { LayerTarget.Existing(it.id) } ?: LayerTarget.NewOnTop(randomId())
        val opened = session ?: return
        val refused = opened.edit(AddClip(clip, target))
        if (refused == null) {
            select(clip.id)
        } else {
            mutableState.update { it.copy(message = refused.toMessage()) }
        }
    }

    fun duplicate() = onSelected { DuplicateClip(it) }

    fun freeze() = onSelected { FreezeFrame(it, state.value.playheadUs) }

    fun setSpeed(clipId: String, speed: Speed) = edit(SetSpeed(clipId, speed))

    fun setAnimation(clipId: String, animation: Animation) = edit(SetAnimation(clipId, animation))

    /**
     * Steadies a video clip (#54), or stops; turned on, its media's camera motion is analysed in
     * the background unless it is known.
     */
    fun setStabilize(clipId: String, stabilization: Stabilization?) {
        edit(SetStabilize(clipId, stabilization))
        if (stabilization != null) {
            mediaOf(clipId)?.let { appScope.launch(Dispatchers.IO) { stabilizer.request(it) } }
        }
    }

    /** Stops the analysis for a clip's stabilization, and turns it off. */
    fun cancelStabilize(clipId: String) {
        mediaOf(clipId)?.let(stabilizer::cancel)
        edit(SetStabilize(clipId, null))
    }

    /** Analyses a clip's media again after it failed. */
    fun retryStabilize(clipId: String) {
        mediaOf(clipId)?.let { appScope.launch(Dispatchers.IO) { stabilizer.request(it) } }
    }

    /** How far the analysis for [clip]'s stabilization (#54) is; null while it is off. */
    fun stabilizeAnalysis(clip: Clip): Flow<StabilizeAnalysis?> {
        val asset = mediaOf(clip.id)
        if (clip.stabilize == null || asset == null) return flowOf(null)
        return combine(
            stabilizer.progress,
            stabilizer.failed,
            mediaCache.voiceVersion,
        ) { progress, failed, _ ->
            val motion = stabilizer.motion(asset)
            when {
                motion != null -> StabilizeAnalysis.Ready(motion.playedBy(clip), motion.aspect)
                asset.id in progress -> StabilizeAnalysis.Working(progress.getValue(asset.id))
                asset.id in failed -> StabilizeAnalysis.Failed
                else -> StabilizeAnalysis.Waiting
            }
        }.flowOn(Dispatchers.IO)
    }

    private fun mediaOf(clipId: String): MediaAsset? {
        val project = state.value.project ?: return null
        return project.findClip(clipId)?.second?.source?.let { project.asset(it.mediaId) }
    }

    fun reverse() {
        val clipId = state.value.selectedClipId ?: return
        val clip = state.value.project?.findClip(clipId)?.second ?: return
        edit(SetSpeed(clipId, clip.speed.copy(reverse = !clip.speed.reverse)))
    }

    fun extractAudio() = onSelected { ExtractAudio(it) }

    fun move(clipId: String, startUs: Long, target: LayerTarget) =
        edit(MoveClip(clipId, startUs, target))

    fun trim(clipId: String, edge: Edge, toUs: Long) = edit(TrimClip(clipId, edge, toUs))

    // Voiceover (#41).

    fun openVoiceover() =
        mutableState.update { it.copy(voiceover = VoiceoverState(), selectedClipId = null) }

    fun closeVoiceover() {
        if (recording == null) mutableState.update { it.copy(voiceover = null) }
    }

    /** Starts recording at the playhead. The editor holds RECORD_AUDIO by now. */
    fun startRecording() {
        if (recording != null || state.value.voiceover?.saving == true) return
        val started = try {
            recorder.start()
        } catch (_: Exception) {
            return say(EditorMessage.MicrophoneUnavailable)
        }
        recording = started
        recordingStartUs = state.value.playheadUs
        mutableState.update { it.copy(voiceover = VoiceoverState(recording = true)) }
        meter = viewModelScope.launch {
            while (isActive) {
                delay(METER_INTERVAL_MS)
                val level = started.peakDb()
                mutableState.update { state ->
                    val panel = state.voiceover ?: return@update state
                    state.copy(
                        voiceover = panel.copy(
                            elapsedUs = started.elapsedUs,
                            levels = (panel.levels + level).takeLast(METER_LEVELS),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Stops and places the voiceover where recording started, on the first free layer above the
     * main one, with AI voice cleanup on: it runs in the background while editing goes on.
     */
    fun stopRecording() {
        val active = recording ?: return
        recording = null
        meter?.cancel()
        val file = active.stop()
        if (file == null) {
            mutableState.update { it.copy(voiceover = VoiceoverState()) }
            return
        }
        mutableState.update { it.copy(voiceover = VoiceoverState(saving = true)) }
        val startUs = recordingStartUs
        viewModelScope.launch {
            val name = voiceoverName(state.value.project)
            val asset = try {
                importer.importRecording(file, name)
            } catch (_: Exception) {
                file.delete()
                mutableState.update {
                    it.copy(voiceover = null, message = EditorMessage.ImportFailed)
                }
                return@launch
            }
            val clip = voiceoverClip(asset, startUs)
            edit { project -> AddSound(clip).apply(project.withAsset(asset)) }
            mutableState.update { state ->
                val placed = state.project?.findClip(clip.id) != null
                state.copy(voiceover = null, selectedClipId = clip.id.takeIf { placed })
            }
        }
    }

    /** Throws the recording away, or closes the panel. */
    fun discardRecording() {
        meter?.cancel()
        recording?.cancel()
        recording = null
        mutableState.update { it.copy(voiceover = null) }
    }

    private fun voiceoverClip(asset: MediaAsset, startUs: Long): Clip {
        val engine = if (voices.isAvailable(VoiceEngine.DeepFilterNet)) {
            VoiceEngine.DeepFilterNet
        } else {
            VoiceEngine.RNNoise
        }
        val length = asset.durationUs.coerceAtLeast(MIN_VOICEOVER_US)
        return Clip(
            id = randomId(),
            type = ClipType.Audio,
            startUs = startUs,
            durationUs = length,
            source = MediaRef(asset.id, 0, length),
            audio = AudioSettings(voiceCleanup = VoiceCleanup(engine)),
        )
    }

    /** "voiceover.m4a", then "voiceover 2.m4a" and on, in the project. */
    private fun voiceoverName(project: Project?): String {
        val number = (project?.media?.count { it.recorded } ?: 0) + 1
        return if (number == 1) {
            context.getString(R.string.editor_voiceover_file)
        } else {
            context.getString(R.string.editor_voiceover_file_n, number)
        }
    }

    // Layers board (#19, #20).

    /** At the playhead: an animated clip gets the change in its keyframe there (#21). */
    fun setTransform(clipId: String, transform: Transform) =
        edit(SetTransform(clipId, transform, atUs = state.value.playheadUs))

    fun toggleKeyframe(clipId: String) =
        edit(ToggleKeyframe(clipId, state.value.playheadUs, KeyframeTarget.Transform))

    fun moveKeyframe(clipId: String, fromUs: Long, toUs: Long) =
        edit(MoveKeyframe(clipId, fromUs, toUs))

    fun setKeyframeEasing(clipId: String, atUs: Long, easing: Easing) =
        edit(SetKeyframeEasing(clipId, atUs, easing))

    fun setCell(clipId: String, cell: Int?) = edit(SetCell(clipId, cell))

    fun setBlend(clipId: String, blend: BlendMode, opacity: Float) =
        edit(SetBlend(clipId, blend, opacity, atUs = state.value.playheadUs))

    /**
     * Adds text saying [words] at the playhead, for three seconds, over the video; returns its
     * clip id, or null when it couldn't be added.
     */
    fun addText(words: String): String? {
        val project = state.value.project ?: return null
        val start = state.value.playheadUs.coerceIn(0, maxOf(0, project.durationUs))
        val clip = Clip(
            id = randomId(),
            type = ClipType.Text,
            startUs = start,
            durationUs = TEXT_DURATION_US,
            text = TextSpec(
                text = words,
                font = TextFonts.BRICOLAGE,
                weight = 800,
                size = 0.08f,
                color = TextColors.WHITE,
            ),
        )
        val session = session ?: return null
        val refused = session.edit(AddText(clip)) ?: return clip.id
        mutableState.update { it.copy(message = refused.toMessage()) }
        return null
    }

    /** Selects the clip [layerId] shows at the playhead, if any. */
    fun selectOnLayer(layerId: String) {
        val project = state.value.project ?: return
        val layer = project.layers.firstOrNull { it.id == layerId } ?: return
        val clip = layer.clips.firstOrNull { it.contains(state.value.playheadUs) } ?: return
        select(clip.id)
    }

    // Layers.

    fun setHidden(layerId: String, hidden: Boolean) = edit(SetLayerHidden(layerId, hidden))

    fun setMuted(layerId: String, muted: Boolean) = edit(SetLayerMuted(layerId, muted))

    fun setLocked(layerId: String, locked: Boolean) = edit(SetLayerLocked(layerId, locked))

    fun addLayer() = edit(AddLayer(randomId()))

    fun moveLayer(layerId: String, toIndex: Int) = edit(MoveLayer(layerId, toIndex))

    /**
     * Imports picked media: videos and photos go to the end of the main layer (L1), sounds to the
     * first free layer above it at the playhead. Each import is one undo step. With
     * [thenCaptions] (Home's "Auto captions", #231), Auto captions opens next once the project
     * has sound ([EditorUiState.captionsNext]); without it, the editor asks for a clip with sound.
     */
    fun import(uris: List<Uri>, thenCaptions: Boolean = false) =
        importAll(uris, thenCaptions, shared = false)

    /**
     * Imports what another app shared to Clipra (#338), as [import] does, in the order it was
     * shared. An item that can't be read, or a link a share may not bring
     * ([MediaImporter.importShared]), is left out, and the editor says so.
     */
    fun importShared(links: List<String>) = importAll(links.map(Uri::parse), false, shared = true)

    private fun importAll(uris: List<Uri>, thenCaptions: Boolean, shared: Boolean) {
        if (uris.isEmpty()) return
        mutableState.update { it.copy(importing = true) }
        viewModelScope.launch {
            // A share is imported as the editor opens: the project comes first.
            state.first { it.loaded }
            for (uri in uris) {
                val asset = try {
                    importMedia(uri, shared)
                } catch (_: Exception) {
                    mutableState.update { it.copy(message = EditorMessage.ImportFailed) }
                    continue
                }
                edit { project -> placeImported(project, asset) }
            }
            // The session has every edit already; the state's project can follow a moment later.
            val sound = session?.project?.hasSound == true
            mutableState.update {
                when {
                    !thenCaptions -> it.copy(importing = false)

                    sound -> it.copy(importing = false, captionsNext = true)

                    else -> it.copy(
                        importing = false,
                        message = it.message ?: EditorMessage.NeedsSound,
                    )
                }
            }
        }
    }

    /** Auto captions opened after the import that asked for it (#231). */
    fun captionsOpened() = mutableState.update { it.copy(captionsNext = false) }

    /** Replaces the selected clip's media with [uri]. */
    fun replace(uri: Uri) {
        val clipId = state.value.selectedClipId ?: return
        viewModelScope.launch {
            val asset = try {
                importMedia(uri)
            } catch (_: Exception) {
                mutableState.update { it.copy(message = EditorMessage.ImportFailed) }
                return@launch
            }
            edit { project -> ReplaceMedia(clipId, asset.id).apply(project.withAsset(asset)) }
        }
    }

    /**
     * Finds the file of the missing media [mediaId] again (#216): [uri] was picked for it. The
     * same file (the same fingerprint) is relinked at once, which brings every clip of it back
     * as it was. Another file waits in [EditorUiState.relinkCandidate] until [confirmRelink].
     */
    fun relink(mediaId: String, uri: Uri) {
        viewModelScope.launch {
            val asset = try {
                importMedia(uri)
            } catch (_: Exception) {
                mutableState.update { it.copy(message = EditorMessage.ImportFailed) }
                return@launch
            }
            val project = state.value.project ?: return@launch
            val missing = project.asset(mediaId) ?: return@launch
            when {
                asset.kind != missing.kind -> say(EditorMessage.RelinkWrongKind)

                asset.id == mediaId -> applyRelink(mediaId, asset)

                else -> {
                    val (refitted, clips) = RelinkMedia.refitted(project, mediaId, asset)
                    mutableState.update {
                        it.copy(relinkCandidate = RelinkCandidate(mediaId, asset, refitted, clips))
                    }
                }
            }
        }
    }

    /** Uses the other file picked for missing media after all (#216). */
    fun confirmRelink() {
        val candidate = state.value.relinkCandidate ?: return
        mutableState.update { it.copy(relinkCandidate = null) }
        applyRelink(candidate.mediaId, candidate.asset)
    }

    /** Keeps the media missing rather than use the other file picked for it. */
    fun cancelRelink() = mutableState.update { it.copy(relinkCandidate = null) }

    private fun applyRelink(mediaId: String, asset: MediaAsset) {
        val opened = session ?: return
        val refused = opened.edit(RelinkMedia(mediaId, asset))
        mutableState.update { it.copy(message = refused?.toMessage() ?: EditorMessage.Relinked) }
    }

    /** Saves at once, for example when the app goes to the background. */
    fun flush() {
        viewModelScope.launch { session?.flush() }
    }

    /**
     * Close and Back (#402): saves first, then calls [leave]. While saves fail, the first Close
     * stays in the editor and says again that the edits couldn't be saved; the next one leaves,
     * and the project stays open with its edits, tried again every 5 s (`OpenProjects`). A Close
     * while the save of the one before is still being written does nothing.
     */
    fun close(leave: () -> Unit) {
        if (closing?.isActive == true) return
        closing = viewModelScope.launch {
            val saved = session?.flush() ?: true
            if (saved || closeRefused) {
                leave()
            } else {
                closeRefused = true
                mutableState.update { it.copy(message = EditorMessage.NotSaved) }
            }
        }
    }

    override fun onCleared() {
        // Lets go of the microphone; the editor stops a recording itself (back, background).
        recording?.cancel()
        // The session saves in the app's scope, so the last edits are kept after the editor goes.
        if (session != null && projectId != null) appScope.launch { projects.release(projectId) }
    }

    private fun onSelected(command: (String) -> EditCommand) {
        state.value.selectedClipId?.let { edit(command(it)) }
    }

    private fun edit(command: EditCommand) {
        val refused = session?.edit(command) ?: return
        mutableState.update { it.copy(message = refused.toMessage()) }
    }

    /**
     * Imports [uri], as another app's share when [shared]. Media the photo picker hands over
     * under a number is named by its kind and date taken (#215), unless the project has it
     * already under a name of its own.
     */
    private suspend fun importMedia(uri: Uri, shared: Boolean = false): MediaAsset {
        val asset = if (shared) importer.importShared(uri) else importer.import(uri)
        return PickerNames.named(context, asset, known = state.value.project?.asset(asset.id))
    }

    private fun placeImported(project: Project, asset: MediaAsset): Project {
        val withAsset = project.withAsset(asset)
        val duration = if (asset.kind == MediaKind.Photo) PHOTO_DURATION_US else asset.durationUs
        val type = when (asset.kind) {
            MediaKind.Video -> ClipType.Video
            MediaKind.Photo -> ClipType.Photo
            MediaKind.Audio -> ClipType.Audio
        }
        val outPoint = if (asset.kind == MediaKind.Photo) 0 else duration
        if (asset.kind == MediaKind.Audio) {
            val start = state.value.playheadUs
            val clip = Clip(randomId(), type, start, duration, MediaRef(asset.id, 0, outPoint))
            return AddSound(clip).apply(withAsset)
        }
        // After the main layer's clips, or into the next empty mosaic cell (#17); whole on a Blur
        // project, so the blurred fill shows around it (#334).
        val fit = project.format.background.fitFor(asset.kind)
        val clip = Clip(
            randomId(),
            type,
            0,
            duration,
            MediaRef(asset.id, 0, outPoint),
            transform = Keyframed(Transform(fit = fit)),
        )
        return AddToMosaic(clip, randomId()).apply(withAsset)
    }

    private fun EditRejected.toMessage(): EditorMessage = when (reason) {
        EditRejected.Reason.LayerLocked -> EditorMessage.LayerLocked
        EditRejected.Reason.Overlap -> EditorMessage.NoRoom
        EditRejected.Reason.OutOfRange -> EditorMessage.CantSplitHere
        EditRejected.Reason.WrongKind -> EditorMessage.RelinkWrongKind
        else -> EditorMessage.NotAvailable
    }

    private companion object {
        const val PHOTO_DURATION_US = 3_000_000L
        const val TEXT_DURATION_US = 3_000_000L
        const val METER_INTERVAL_MS = 50L

        /** About two seconds of levels on the meter. */
        const val METER_LEVELS = 40

        /** A voiceover is never shorter than a clip can be. */
        const val MIN_VOICEOVER_US = 100_000L

        /** The side of the frame Auto looks at. */
        const val AUTO_SIDE = 256

        /** A new adjustment clip's length. */
        const val ADJUSTMENT_US = 5_000_000L
    }
}
