package tech.idct.clipra.core.model.edit

import tech.idct.clipra.core.model.Animation
import tech.idct.clipra.core.model.AudioSettings
import tech.idct.clipra.core.model.BlendMode
import tech.idct.clipra.core.model.CaptionOptions
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Keyframed
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Speed
import tech.idct.clipra.core.model.SpeedCurve
import tech.idct.clipra.core.model.Transcript
import tech.idct.clipra.core.model.Transform
import tech.idct.clipra.core.model.VoiceCleanup
import tech.idct.clipra.core.model.maskAt
import tech.idct.clipra.core.model.mediaTimeAt
import tech.idct.clipra.core.model.opacityAt
import tech.idct.clipra.core.model.set
import tech.idct.clipra.core.model.timelineAt
import tech.idct.clipra.core.model.transformAt
import java.util.UUID
import kotlin.math.roundToLong

// Clip commands (#15). New clips, layers and link groups get ids from [newId], so tests can
// predict them; the editor uses random ids.

/** The shortest a clip can get by trimming or splitting: about one frame at 30 fps. */
const val MIN_CLIP_US: Long = 33_334

/**
 * Whether the clip can be split at [atUs] (timeline time): at least [MIN_CLIP_US] inside it
 * from both edges. Split, Cut left and Cut right follow this rule, and the editor offers them
 * only where it holds (#293).
 */
fun Clip.canSplitAt(atUs: Long): Boolean =
    atUs - startUs >= MIN_CLIP_US && endUs - atUs >= MIN_CLIP_US

/** A random id for clips, layers and link groups. */
fun randomId(): String = UUID.randomUUID().toString()

/** Which edge a trim moves. */
enum class Edge { Start, End }

/**
 * The clip cut down to what plays from [fromUs] to [toUs] of it (offsets from its start): its
 * media and its window of a speed ramp (#22), forwards or reversed. Stills have no media to cut.
 */
internal fun Clip.played(fromUs: Long, toUs: Long): Clip {
    val media = source ?: return copy(durationUs = toUs - fromUs)
    if (speed.rate <= 0 && speed.ramp == null) return copy(durationUs = toUs - fromUs)
    val span = media.outPointUs - media.inPointUs
    val from = SpeedCurve.forwardOffset(speed, span, fromUs)
    val to = SpeedCurve.forwardOffset(speed, span, toUs)
    val cut = if (speed.reverse) {
        media.copy(inPointUs = media.outPointUs - to, outPointUs = media.outPointUs - from)
    } else {
        media.copy(inPointUs = media.inPointUs + from, outPointUs = media.inPointUs + to)
    }
    return copy(
        durationUs = toUs - fromUs,
        source = cut,
        speed = SpeedCurve.window(speed, span, from, to),
    )
}

/**
 * Splits a clip at [atUs] into two, and its linked partners with it. Partners across the cut are
 * cut too; one the cut misses goes with the part it mostly plays in, so a caption after the cut
 * moves and goes with the right part (#293). The right parts get new ids (the clip's right part
 * the first one [newId] returns) and a link group of their own. A caption part left without
 * words goes. [splitTogether] does the cutting; a plain split passes it the clip and its own
 * partners that can be split, so it still cuts only those. [FreezeFrame] and [CutClip] pass a
 * wider list, so a caption reached only through a detached sound is cut too (#331).
 */
class SplitClip(
    private val clipId: String,
    private val atUs: Long,
    private val newId: () -> String = ::randomId,
) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        if (!clip.canSplitAt(atUs)) throw EditRejected(EditRejected.Reason.OutOfRange)
        val across = project.linkedPartners(clipId)
            .mapNotNull { project.findClip(it)?.second }
            .filter { it.canSplitAt(atUs) }
        return splitTogether(project, listOf(clip) + across)
    }

    /**
     * Splits every clip in [pieces] at [atUs], together, as one undo step. A partner of ANY
     * piece that [canSplitAt] refuses goes with the part it mostly plays in (its middle at or
     * past [atUs]) and leaves every link group that holds a piece, not only [clipId]'s own
     * (#331): a caption reached only through a detached sound follows the sound's own partners
     * this way, instead of only the clip that was asked to split.
     */
    internal fun splitTogether(project: Project, pieces: List<Clip>): Project {
        val pieceIds = pieces.map { it.id }.toSet()
        // Mostly after the cut: its middle is there.
        val after = pieces.flatMap { project.linkedPartners(it.id) }
            .mapNotNull { project.findClip(it)?.second }
            .filter { !it.canSplitAt(atUs) && it.startUs + it.endUs >= 2 * atUs }
            .map { it.id }.toSet()
        var edited = project
        val rightIds = mutableListOf<String>()
        val wordless = mutableSetOf<String>()
        for (piece in pieces) {
            val pieceLayer = project.clipWithLayer(piece.id).first.requireUnlocked()
            val (left, right) = piece.splitAt(atUs, newId())
            edited = edited.replaceClip(left).updateLayer(pieceLayer.id) { it.withClip(right) }
            // The transcript is in media time, so the right part keeps the same one (#44).
            project.transcripts.firstOrNull { it.clipId == piece.id }?.let { transcript ->
                edited =
                    edited.copy(
                        transcripts =
                        edited.transcripts + transcript.copy(clipId = right.id),
                    )
            }
            rightIds += right.id
            // A caption part without words, such as the time a caption stays up after its last
            // word, has nothing to show (#293).
            wordless += listOf(left, right).filter { it.caption?.words?.isEmpty() == true }
                .map { it.id }
        }
        if (after.isNotEmpty()) {
            val links = edited.links.map { group ->
                if (group.clipIds.none { it in pieceIds }) return@map group
                group.copy(clipIds = group.clipIds - after)
            }
            edited = edited.copy(links = links.filter { it.clipIds.size > 1 })
        }
        val group = rightIds + after
        if (group.size > 1) edited = edited.addLink(newId(), group)
        return if (wordless.isEmpty()) edited else edited.removeClips(wordless)
    }

    private fun Clip.splitAt(atUs: Long, rightId: String): Pair<Clip, Clip> {
        // A caption's words are timed from its start: each part keeps its own (#45).
        val cut = atUs - startUs
        // The animation in stays at the start, and the one out at the end (#33), each with its
        // length (#332).
        val left = played(0, cut).copy(
            caption = caption?.let { c -> c.copy(words = c.words.filter { it.startUs < cut }) },
            animation = animation?.copy(exit = null, exitUs = null)?.takeIf { !it.isEmpty },
        )
        // Both parts keep every keyframe (#21), so the animation goes on where it was.
        val right = played(cut, durationUs).withKeyframesShifted(-cut).copy(
            id = rightId,
            startUs = atUs,
            animation = animation?.copy(enter = null, enterUs = null)?.takeIf { !it.isEmpty },
            caption = caption?.let { c ->
                c.copy(
                    words = c.words.filter { it.startUs >= cut }.map {
                        it.copy(startUs = it.startUs - cut, endUs = it.endUs - cut)
                    },
                )
            },
        )
        return left to right
    }
}

/**
 * Deletes a clip and everything linked to it, as far as the links reach (#352). With [ripple]
 * (on by default in the editor), the clips after it on its layer close the gap, and everything
 * linked to them moves with them. A caption goes alone and never ripples: its source and the
 * other captions stay on their words (#179).
 */
data class DeleteClip(val clipId: String, val ripple: Boolean = true) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        if (clip.type == ClipType.Caption) return project.removeClips(setOf(clipId))
        val removed = project.removeClips(project.takenAlong(clip) + clipId)
        if (!ripple) return removed
        val later = removed.layer(layer.id).clips.filter {
            it.startUs >= clip.endUs
        }.map { it.id }.toSet()
        val withPartners = later + later.flatMap { removed.linkedChain(it) }
        return removed.shiftClips(withPartners, -clip.durationUs)
    }
}

/**
 * Cut left ([Edge.Start]) and Cut right ([Edge.End]) (#293): removes the part of a clip before or
 * after [atUs], with the matching parts of everything linked to it, as far as the links reach
 * (#352), as one undo step. It splits that whole chain as [FreezeFrame] does
 * ([SplitClip.splitTogether] with [Project.splittableWith]), then [DeleteClip]s the cut-off part,
 * with [ripple] as Delete has it: Cut left moves what is left of the clip, and the rest of its
 * layer, earlier by the length removed. The part kept after Cut left gets the first id [newId]
 * returns; after Cut right it keeps the clip's id.
 */
class CutClip(
    private val clipId: String,
    private val atUs: Long,
    private val edge: Edge,
    private val ripple: Boolean = true,
    private val newId: () -> String = ::randomId,
) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        if (!clip.canSplitAt(atUs)) throw EditRejected(EditRejected.Reason.OutOfRange)
        var rightId: String? = null
        val split = SplitClip(clipId, atUs) {
            newId().also { if (rightId == null) rightId = it }
        }.splitTogether(project, project.splittableWith(clip, atUs))
        val gone = if (edge == Edge.Start) clipId else rightId!!
        // A caption part without words is gone already.
        if (split.findClip(gone) == null) return split
        return DeleteClip(gone, ripple).apply(split)
    }
}

/**
 * Duplicates a clip right after itself on its layer, or, when that space is taken, at the same
 * time on a new layer above the top one.
 */
class DuplicateClip(private val clipId: String, private val newId: () -> String = ::randomId) :
    EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val after = clip.copy(id = newId(), startUs = clip.endUs)
        return try {
            project.updateLayer(layer.id) { it.withClip(after) }
        } catch (_: EditRejected) {
            AddClip(
                after.copy(startUs = clip.startUs),
                LayerTarget.NewOnTop(newId()),
            ).apply(project)
        }
    }
}

/**
 * Moves a clip's start or end edge to [toUs] on the timeline, taking or giving back source media.
 * A video or sound clip can't reach past its media; no clip gets shorter than [MIN_CLIP_US] or
 * overlaps its neighbours. A clip with a caption keeps each word where it is said, by the same
 * rule [Clip.splitAt] uses, and a trim that would leave it with no words is refused (#412).
 */
data class TrimClip(val clipId: String, val edge: Edge, val toUs: Long) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val start = if (edge == Edge.Start) toUs else clip.startUs
        val end = if (edge == Edge.End) toUs else clip.endUs
        if (start < 0 ||
            end - start < MIN_CLIP_US
        ) {
            throw EditRejected(EditRejected.Reason.OutOfRange)
        }
        val source = clip.source
        val asset = source?.let { project.asset(it.mediaId) }
        // Keyframes stay where they are on the timeline (#21); the media and any ramp follow the
        // edge (#22).
        val shifted = clip.withKeyframesShifted(clip.startUs - start)
        // A caption's words are timed from its start: moved by the same distance and kept only
        // where splitAt's left part would keep them, so each word stays on its own speech (#412).
        val keyed = shifted.caption?.let { c ->
            val by = clip.startUs - start
            val words = c.words
                .map { it.copy(startUs = it.startUs + by, endUs = it.endUs + by) }
                .filter { it.startUs >= 0 && it.startUs < end - start }
            if (words.isEmpty() && c.words.isNotEmpty()) {
                throw EditRejected(EditRejected.Reason.OutOfRange)
            }
            shifted.copy(caption = c.copy(words = words))
        } ?: shifted
        val trimmed = if (source == null || asset == null || asset.kind == MediaKind.Photo) {
            // A still has no source length to respect.
            keyed.copy(startUs = start, durationUs = end - start)
        } else {
            val played = keyed.played(start - clip.startUs, end - clip.startUs)
            val media = played.source!!
            if (media.inPointUs < 0 || media.outPointUs > asset.durationUs) {
                throw EditRejected(EditRejected.Reason.OutOfRange)
            }
            played.copy(startUs = start)
        }
        return project.updateLayer(layer.id) { it.withClip(trimmed) }
    }
}

/**
 * [clip], then every clip chained to it through [linkedPartners] that [Clip.canSplitAt] [atUs]
 * (#331): breadth-first, in [linkedPartners] order, so a caption reached only through a detached
 * sound is found through the sound's own partners. [FreezeFrame] passes this to
 * [SplitClip.splitTogether] so its cut reaches as far as a chain of partners goes.
 */
internal fun Project.splittableWith(clip: Clip, atUs: Long): List<Clip> {
    val pieces = mutableListOf(clip)
    var next = 0
    while (next < pieces.size) {
        for (id in linkedPartners(pieces[next].id)) {
            val c = findClip(id)?.second ?: continue
            if (c.canSplitAt(atUs) && pieces.none { it.id == c.id }) pieces += c
        }
        next++
    }
    return pieces
}

/**
 * Holds the frame at [atUs] for [durationUs]: cuts the clip there as [SplitClip] does (its linked
 * captions and sounds, its transcript, the way in kept on the left part and the way out on the
 * right), including a caption reached only through a detached sound (#331), and inserts a still
 * of that frame (speed 0, no way in or out), pushing the right part and the rest of the layer
 * later, with their linked partners (#306). Refused where Split is.
 */
class FreezeFrame(
    private val clipId: String,
    private val atUs: Long,
    private val durationUs: Long = 2_000_000,
    private val newId: () -> String = ::randomId,
) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        // Where Split can't cut, the still would run into the clip itself.
        if (clip.type != ClipType.Video || !clip.canSplitAt(atUs)) {
            throw EditRejected(EditRejected.Reason.OutOfRange)
        }
        val cut = atUs - clip.startUs
        // The frame on screen at the cut, at any speed, forwards or reversed (#22).
        val before = clip.played(0, cut).source
        val frame = (if (clip.speed.reverse) before?.inPointUs else before?.outPointUs) ?: 0
        // The detached sound (#41) holds still too: it is cut there and the rest of its layer
        // waits.
        val sounds = project.inStep(clip).filter { it.type == ClipType.Audio }
        val layerIds = setOf(layer.id) + sounds.map { project.clipWithLayer(it.id).first.id }
        var edited = SplitClip(clipId, atUs, newId).splitTogether(
            project,
            project.splittableWith(clip, atUs),
        )
        // The right parts and what comes after them wait, with their linked partners. Read the
        // partners after the split: the right part's link group exists only then.
        val waiting = edited.layers.filter { it.id in layerIds }
            .flatMap { l -> l.clips.filter { it.startUs >= atUs }.map { it.id } }
            .toSet()
        val moving = waiting + waiting.flatMap { edited.linkedChain(it) }
        edited = edited.shiftClips(moving, durationUs)
        // The still holds the clip as it looks at the cut. It keeps a loop, as both parts do, and
        // the steadied look: it is stabilized over what the left part plays (#318), or over the
        // first part when the clip is a still already, since its own part is a single moment.
        val still = clip.copy(
            id = newId(),
            startUs = atUs,
            durationUs = durationUs,
            source = clip.source?.copy(inPointUs = frame, outPointUs = frame),
            speed = Speed(rate = 0.0),
            transform = Keyframed(clip.transformAt(cut)),
            opacity = Keyframed(clip.opacityAt(cut)),
            mask = clip.maskAt(cut),
            maskKeyframes = emptyList(),
            animation = clip.animation
                ?.copy(enter = null, exit = null, enterUs = null, exitUs = null)
                ?.takeIf { !it.isEmpty },
            frozenFrom = clip.frozenFrom ?: before,
        )
        return edited.updateLayer(layer.id) { it.withClip(still) }
    }
}

/**
 * Detaches a video clip's sound onto its own audio clip, linked to the video, on the first free
 * layer above it (or a new layer on top). The video clip goes silent.
 */
class ExtractAudio(private val clipId: String, private val newId: () -> String = ::randomId) :
    EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        if (clip.type != ClipType.Video || clip.source == null) {
            throw EditRejected(EditRejected.Reason.OutOfRange)
        }
        val audio = clip.copy(
            id = newId(),
            type = ClipType.Audio,
            effects = emptyList(),
            mask = null,
            color = null,
            stabilize = null,
            cutout = null,
        )
        val above = project.layers.drop(project.layerIndexOf(layer.id) + 1)
        val free = above.firstOrNull { candidate ->
            !candidate.locked && candidate.clips.none { it.overlaps(audio) }
        }
        val target = free?.let { LayerTarget.Existing(it.id) } ?: LayerTarget.NewOnTop(newId())
        val silent = clip.copy(audio = clip.audio.copy(volume = 0f))
        return AddClip(audio, target).apply(project.replaceClip(silent))
            .addLink(newId(), listOf(clip.id, audio.id))
    }
}

/**
 * Swaps a clip's media for [mediaId], keeping its place and length; a shorter video or sound
 * shortens the clip to fit.
 */
data class ReplaceMedia(val clipId: String, val mediaId: String) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val asset = project.asset(mediaId) ?: throw EditRejected(EditRejected.Reason.ClipNotFound)
        val type = when (asset.kind) {
            MediaKind.Video -> ClipType.Video
            MediaKind.Photo -> ClipType.Photo
            MediaKind.Audio -> ClipType.Audio
        }
        val length = if (asset.kind ==
            MediaKind.Photo
        ) {
            clip.durationUs
        } else {
            minOf(clip.durationUs, asset.durationUs)
        }
        val replaced = clip.copy(
            type = type,
            durationUs = length,
            source = MediaRef(
                mediaId,
                inPointUs = 0,
                outPointUs = if (asset.kind ==
                    MediaKind.Photo
                ) {
                    0
                } else {
                    length
                },
            ),
            speed = Speed(),
            // It plays the new media from its start: no longer a still (#318).
            frozenFrom = null,
            // Stabilization (#54) is for video only.
            stabilize = clip.stabilize?.takeIf { type == ClipType.Video },
        )
        return project.replaceClip(replaced)
    }
}

/**
 * Sets where a clip sits in the frame (#19). At [atUs] (timeline time) on an animated clip, it
 * sets the keyframe there, adding one if needed (#21).
 */
data class SetTransform(val clipId: String, val transform: Transform, val atUs: Long? = null) :
    EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val keyed = if (atUs == null) {
            clip.transform.copy(value = transform)
        } else {
            clip.transform.set(atUs - clip.startUs, transform)
        }
        return project.replaceClip(clip.copy(transform = keyed))
    }
}

/**
 * Sets how a clip blends with the layers below it and its opacity, 0 to 1 (#20). At [atUs]
 * (timeline time) on an animated clip, the opacity goes into the keyframe there (#21).
 */
data class SetBlend(
    val clipId: String,
    val blend: BlendMode,
    val opacity: Float,
    val atUs: Long? = null,
) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val value = opacity.coerceIn(0f, 1f)
        val keyed = if (atUs == null) {
            clip.opacity.copy(value = value)
        } else {
            clip.opacity.set(atUs - clip.startUs, value)
        }
        return project.replaceClip(clip.copy(blend = blend, opacity = keyed))
    }
}

/**
 * "Apply to all clips with speech" (#39): gives every video clip with sound on an unlocked layer
 * [cleanup], or turns it off with null; one undo step. Sounds from the music picker are left
 * alone.
 */
data class ApplyVoiceCleanupToAll(val cleanup: VoiceCleanup?) : EditCommand {
    override fun apply(project: Project): Project {
        val fitted = cleanup?.let { it.copy(strength = it.strength.coerceIn(0f, 1f)) }
        return project.copy(
            layers = project.layers.map { layer ->
                if (layer.locked) return@map layer
                layer.copy(
                    clips = layer.clips.map { clip ->
                        val asset = clip.source?.let { project.asset(it.mediaId) }
                        if (clip.type == ClipType.Video && asset?.hasAudio == true) {
                            clip.copy(audio = clip.audio.copy(voiceCleanup = fitted))
                        } else {
                            clip
                        }
                    },
                )
            },
        )
    }
}

/** Sets a clip's volume (0 to 2), fades and other sound settings (#36). */
data class SetAudio(val clipId: String, val audio: AudioSettings) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        val fitted = audio.copy(
            volume = audio.volume.coerceIn(0f, 2f),
            fadeInUs = audio.fadeInUs.coerceIn(0, clip.durationUs),
            fadeOutUs = audio.fadeOutUs.coerceIn(0, clip.durationUs),
            voiceCleanup = audio.voiceCleanup?.let {
                it.copy(strength = it.strength.coerceIn(0f, 1f))
            },
        )
        return project.replaceClip(clip.copy(audio = fitted))
    }
}

/**
 * Stores Auto captions' result (#44): [transcripts] replace the ones of the same clips, and
 * [options] become the project's caption options. One undo step.
 */
data class SetTranscripts(val transcripts: List<Transcript>, val options: CaptionOptions) :
    EditCommand {
    override fun apply(project: Project): Project {
        val clips = transcripts.map { it.clipId }.toSet()
        return project.copy(
            transcripts = project.transcripts.filter { it.clipId !in clips } + transcripts,
            captionOptions = options,
        )
    }
}

/**
 * Plays a clip at [speed] (#22): a constant speed or a ramp, forwards or reversed, with its pitch
 * kept. The clip's length follows from its media, and the clips after it on its layer (with
 * their linked partners) move to keep their places after it. Its linked captions keep every
 * word where it is heard (#309).
 */
data class SetSpeed(val clipId: String, val speed: Speed) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        // Only moving pictures and sound have a speed.
        val media =
            clip.source?.takeIf { clip.type == ClipType.Video || clip.type == ClipType.Audio }
                ?: throw EditRejected(EditRejected.Reason.OutOfRange)
        val span = media.outPointUs - media.inPointUs
        if (span <= 0) throw EditRejected(EditRejected.Reason.OutOfRange)
        // A new ramp runs over the whole clip, in steps for its length.
        val fresh = when {
            speed.ramp == null -> speed

            speed.ramp != clip.speed.ramp ->
                speed.copy(rampFrom = 0f, rampTo = 1f, rampSteps = SpeedCurve.stepsFor(span))

            speed.rampFrom == 0f && speed.rampTo == 1f ->
                speed.copy(rampSteps = SpeedCurve.stepsFor(span))

            else -> speed
        }
        val duration = SpeedCurve.timelineDuration(fresh, span).coerceAtLeast(MIN_CLIP_US)
        val delta = duration - clip.durationUs
        // A detached sound (#41), or the video it came from, keeps in step at the same speed.
        val together = listOf(clip) + project.inStep(clip)
        val ids = together.map { it.id }.toSet()
        val later = together.flatMap { piece ->
            val pieceLayer = project.clipWithLayer(piece.id).first.requireUnlocked()
            pieceLayer.clips.filter { it.startUs >= piece.endUs }.map { it.id }
        }.toSet()
        val changed = together.map { it.copy(speed = fresh, durationUs = duration) }
        // The captions said in the clip (#309) go where their words play now. After a J or L
        // cut they stay with the detached sound, which keeps its speed.
        val partners = (together.flatMap { project.linkedPartners(it.id) }.toSet() - ids)
            .map { project.clipWithLayer(it).second }
        val apart = partners.any {
            it.type == ClipType.Audio && it.source?.mediaId == media.mediaId
        }
        val captions = partners
            .filter { !apart && it.type == ClipType.Caption && it.overlaps(clip) }
            .map { it.retimed(clip, changed.first()) }
        val withPartners = later + later.flatMap { project.linkedChain(it) } - ids -
            captions.map { it.id }.toSet()
        // Make room first when the clip gets longer; close up after when it gets shorter.
        return if (delta > 0) {
            changed.fold(project.shiftClips(withPartners, delta)) { p, c -> p.replaceClip(c) }
                .placeClips(captions)
        } else {
            changed.fold(project) { p, c -> p.replaceClip(c) }.placeClips(captions)
                .shiftClips(withPartners, delta)
        }
    }
}

/** This caption with every word where [after] plays the media [before] played under it. */
private fun Clip.retimed(before: Clip, after: Clip): Clip {
    fun moved(atUs: Long): Long {
        val media = before.mediaTimeAt(atUs - before.startUs) ?: return atUs
        return after.timelineAt(media) ?: atUs
    }
    val a = moved(startUs)
    val b = moved(endUs)
    val start = minOf(a, b)
    // A reversed clip says them last first.
    val words = caption?.words?.map { word ->
        val from = moved(startUs + word.startUs)
        val to = moved(startUs + word.endUs)
        word.copy(startUs = minOf(from, to) - start, endUs = maxOf(from, to) - start)
    }?.sortedBy { it.startUs }
    return copy(
        startUs = start,
        durationUs = (maxOf(a, b) - start).coerceAtLeast(1),
        caption = words?.let { caption?.copy(words = it) },
    )
}

/**
 * Animates a clip (#33): in, out and loop for pictures, in and out for text. Null, or an empty
 * animation, takes it away; lengths without an animation in, out or in a loop are empty (#332).
 */
data class SetAnimation(val clipId: String, val animation: Animation?) : EditCommand {
    override fun apply(project: Project): Project {
        val (layer, clip) = project.clipWithLayer(clipId)
        layer.requireUnlocked()
        if (clip.type == ClipType.Audio || clip.type == ClipType.Caption) {
            throw EditRejected(EditRejected.Reason.OutOfRange)
        }
        return project.replaceClip(clip.copy(animation = animation?.takeIf { !it.isEmpty }))
    }
}
