package tech.idct.clipra.core.engine.preview

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import tech.idct.clipra.core.engine.media.CameraMotion
import tech.idct.clipra.core.engine.media.CutoutMasks
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.ProjectMediaResolver
import tech.idct.clipra.core.engine.render.CanvasClips
import tech.idct.clipra.core.engine.render.CompositionFactory
import tech.idct.clipra.core.engine.render.LayerCompositor
import tech.idct.clipra.core.engine.render.LiveEdits
import tech.idct.clipra.core.engine.render.MediaResolver
import tech.idct.clipra.core.engine.render.ProjectRender
import tech.idct.clipra.core.model.Animations
import tech.idct.clipra.core.model.CaptionSpec
import tech.idct.clipra.core.model.ColorGrade
import tech.idct.clipra.core.model.CubeLut
import tech.idct.clipra.core.model.Cutout
import tech.idct.clipra.core.model.Effect
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.Mask
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.core.model.Transform
import tech.idct.clipra.core.model.VoiceCleanup
import kotlin.math.roundToInt

/**
 * The editor's preview (#14): the project's composition, built by the same layer compositor as
 * the export, at preview size from proxies, played by Media3's CompositionPlayer. Use it on the
 * main thread. [listener] hears of every canvas the compositor draws, for measurements (#243).
 *
 * A player that fails stays failed, even with a new composition, so the preview then builds a
 * new one at the same position, playing if it was (#348). After [PreviewRetries]' limit it gives
 * up: the last frame stays, playback stops and [onEnded] is called. [play] (the screen's Play)
 * and the next [setProject] (an edit) try again, without counting against that limit.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
class PreviewPlayer internal constructor(
    private val context: Context,
    cache: MediaCache,
    private val listener: LayerCompositor.Listener?,
    /** Builds each player; tests count the builds and listen to each player. */
    private val newPlayer: () -> CompositionPlayer,
    /** The device's uptime in milliseconds, for [retries]. */
    private val uptimeMs: () -> Long,
) {
    constructor(
        context: Context,
        cache: MediaCache,
        listener: LayerCompositor.Listener? = null,
    ) : this(context, cache, listener, { compositionPlayer(context) }, SystemClock::uptimeMillis)

    private val main = Handler(Looper.getMainLooper())

    // Declared before the first player is built, since that adds it.
    private val events = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) onEnded?.invoke()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "The preview's player failed: ${error.errorCodeName}", error)
            // Never release a player inside its own callback.
            main.post { recover() }
        }
    }

    /** The player; a new one takes the place of one that failed. */
    private var player = buildPlayer()
    private val retries = PreviewRetries()
    private val media = CachingResolver(ProjectMediaResolver(context, cache, false, IMAGE_SIDE))

    /** CompositionPlayer can't seek or play before it has a composition. */
    private var hasComposition = false

    /** The current composition's gesture values; each rebuild starts without any. */
    private var live = LiveEdits()

    /** The Color board's before and after (#28), kept across rebuilds. */
    private val splits = HashMap<String, Float>()

    /** The project of the last [setProject], to rebuild with once its canvas clip is made. */
    private var project: Project? = null

    /** Called when playback reaches the end, or when the preview gives up after errors. */
    var onEnded: (() -> Unit)? = null

    val positionUs: Long get() = player.currentPosition * 1_000

    val isPlaying: Boolean get() = player.playWhenReady

    /**
     * Rebuilds the composition after an edit and returns to [positionUs]. A player that failed
     * is replaced first, without asking [retries]: an edit is the user's own retry.
     */
    fun setProject(project: Project, positionUs: Long) {
        val playing = player.playWhenReady
        val replaced = player.playerError != null
        if (replaced) replacePlayer()
        this.project = project
        val size = previewSize(project.format)
        val timeline = ProjectRender.timeline(project, media, size.width, size.height)
        live = LiveEdits()
        splits.forEach { (clipId, split) -> live.setSplit(clipId, split) }
        val canvas = canvasClip(timeline.frameRate)
        player.setComposition(
            CompositionFactory.create(
                context,
                timeline,
                live = live,
                canvas = canvas,
                listener = listener,
            ),
        )
        hasComposition = true
        player.seekTo(positionUs / 1_000)
        player.prepare()
        // The failed player was playing: so is the new one, as a kept player would be.
        if (replaced && playing) player.playWhenReady = true
    }

    /**
     * After a player error (posted, so never inside the player's own callback): a new player at
     * the failed one's position, playing if it was, while [retries] allows; otherwise the last
     * frame stays and the screen hears of the end, and shows Play again; a tap on it ([play]) or
     * an edit tries again.
     */
    private fun recover() {
        val project = project
        if (released || project == null || player.playerError == null) return
        if (!retries.allow(uptimeMs())) {
            val rebuilds = PreviewRetries.MAX_REBUILDS
            Log.w(TAG, "The preview gave up: its player failed again after $rebuilds new ones")
            player.playWhenReady = false
            onEnded?.invoke()
            return
        }
        setProject(project, positionUs)
    }

    /** Lets go of the failed player; the new one gets the surface and the volume it had. */
    private fun replacePlayer() {
        // Its release can still report an error (a release that timed out): not the preview's.
        player.removeListener(events)
        player.release()
        player = buildPlayer()
        hasComposition = false
        player.volume = volume
        val surface = surface
        val surfaceSize = surfaceSize
        if (surface != null && surfaceSize != null) player.setVideoSurface(surface, surfaceSize)
    }

    private fun buildPlayer(): CompositionPlayer = newPlayer().also { it.addListener(events) }

    /**
     * The canvas clip at [frameRate] (#227). The first time a rate is used it is made in the
     * background, under a second; until then the preview plays on the image canvas, at 30
     * frames a second, and it is rebuilt where it is once the clip is there.
     */
    private fun canvasClip(frameRate: Int): CanvasClips.Clip? =
        CanvasClips.clip(context, frameRate) {
            main.post {
                val project = project
                if (released || project == null) return@post
                if (project.format.frameRate.fps != frameRate) return@post
                val playing = player.playWhenReady
                setProject(project, positionUs)
                if (playing) play()
            }
        }

    /**
     * Shows the preview on [surface] and draws the paused frame on it at once from the kept
     * frame, without building the composition again: a surface that comes back after [detach],
     * or a new one (another view, as when the layout changes, #68).
     */
    fun attach(surface: Surface, width: Int, height: Int) {
        if (released) return
        this.surface = surface
        surfaceSize = Size(width, height)
        player.setVideoSurface(surface, Size(width, height))
        redraw()
    }

    /**
     * The view of [gone] lets go of it. When the layout changes (#68), the new view attaches
     * before the old one goes, so an old surface is only let go of.
     */
    fun detach(gone: Surface) {
        // The screen may release the player before its view lets go of the surface.
        if (released || gone !== surface) return
        // CompositionPlayer clears only the surface it was given.
        player.clearVideoSurface(gone)
        surface = null
    }

    fun play() {
        val project = project
        // A failed player plays nothing: Play is the user's own retry, as an edit is.
        if (player.playerError != null && project != null && !released) {
            setProject(project, positionUs)
        }
        if (hasComposition) player.playWhenReady = true
    }

    fun pause() {
        player.playWhenReady = false
    }

    /** Plays the sound at [volume], 0 to 1: silent while a voiceover is recorded (#41). */
    fun setVolume(volume: Float) {
        this.volume = volume
        player.volume = volume
    }

    fun seekTo(positionUs: Long) {
        if (hasComposition) player.seekTo(positionUs / 1_000)
    }

    /**
     * Shows [clipId] with [transform] while a gesture is going, without an edit: the paused
     * frame is drawn again. The next [setProject] (the committed edit) replaces it.
     */
    fun setLiveTransform(clipId: String, transform: Transform) {
        live.setTransform(clipId, transform)
        redraw()
    }

    /** Like [setLiveTransform], for the filter strength and hold-to-compare; null restores. */
    fun setLiveEffects(clipId: String, effects: List<Effect>?) {
        live.setEffects(clipId, effects)
        redraw()
    }

    /** Like [setLiveTransform], for a mask being dragged. */
    fun setLiveMask(clipId: String, mask: Mask) {
        live.setMask(clipId, mask)
        redraw()
    }

    /**
     * Like [setLiveTransform], for the Color board (#28): [grade] while a slider moves or a
     * LUT is tried; null goes back to the clip's own.
     */
    fun setLiveColor(clipId: String, grade: ColorGrade?) {
        live.setColor(clipId, grade?.let { LiveEdits.LiveColor(it, it.lut?.let(media::lut)) })
        redraw()
    }

    /** Shows [clipId] with [cutout]'s settings while a slider moves (#50); null goes back. */
    fun setLiveCutout(clipId: String, cutout: Cutout?) {
        live.setCutout(clipId, cutout)
        redraw()
    }

    /** Shows [clipId] ungraded left of [split] (a share of its width); null shows it all graded. */
    fun setColorSplit(clipId: String, split: Float?) {
        if (split == null) splits.remove(clipId) else splits[clipId] = split
        live.setSplit(clipId, split)
        redraw()
    }

    /** Like [setLiveTransform], for the opacity slider. */
    fun setLiveOpacity(clipId: String, opacity: Float) {
        live.setOpacity(clipId, opacity)
        redraw()
    }

    /**
     * Draws the paused frame again with the current gesture values: the compositor runs on the
     * last frame again, with no seek. A seek per change used to cancel the one before, so a
     * drag showed nothing until it stopped.
     */
    private fun redraw() {
        if (!hasComposition || player.playWhenReady) return
        player.experimentalRedrawLastFrame()
    }

    fun release() {
        released = true
        player.release()
    }

    private var released = false

    /** The surface the preview is on, and its size, for a new player. */
    private var surface: Surface? = null
    private var surfaceSize: Size? = null

    /** The volume of the last [setVolume], for a new player. */
    private var volume = 1f

    /**
     * Photos decode once per editor session instead of on every rebuild, and text draws again
     * only when it changes.
     */
    private class CachingResolver(private val inner: MediaResolver) : MediaResolver {
        private val images = HashMap<String, Bitmap?>()
        private val texts = object : LinkedHashMap<TextKey, Bitmap?>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextKey, Bitmap?>) =
                size > MAX_TEXTS
        }

        private data class TextKey(val spec: TextSpec, val card: Boolean, val w: Int, val h: Int)

        override fun text(spec: TextSpec, card: Boolean, width: Int, height: Int): Bitmap? =
            texts.getOrPut(TextKey(spec, card, width, height)) {
                inner.text(spec, card, width, height)
            }

        override fun source(asset: MediaAsset): String? = inner.source(asset)

        override fun voice(asset: MediaAsset, cleanup: VoiceCleanup?, noise: Float?): String? =
            inner.voice(asset, cleanup, noise)

        override fun reversedSound(asset: MediaAsset, voice: String?, fromUs: Long, toUs: Long) =
            inner.reversedSound(asset, voice, fromUs, toUs)

        override fun reversedVideo(asset: MediaAsset, fromUs: Long, toUs: Long) =
            inner.reversedVideo(asset, fromUs, toUs)

        override fun decodedSound(asset: MediaAsset): String? = inner.decodedSound(asset)

        override fun caption(caption: CaptionSpec, current: Int, width: Int, height: Int) =
            inner.caption(caption, current, width, height)

        override fun image(asset: MediaAsset): Bitmap? = images.getOrPut(asset.id) {
            inner.image(asset)
        }

        // Each moment of a text animation (#33) is drawn once, when it shows.
        override fun animatedText(
            spec: TextSpec,
            card: Boolean,
            width: Int,
            height: Int,
            motion: Animations.TextMotion,
        ): Bitmap? = inner.animatedText(spec, card, width, height, motion)

        private val luts = HashMap<String, CubeLut?>()

        override fun speech(asset: MediaAsset): List<LongRange>? = inner.speech(asset)

        override fun cutout(asset: MediaAsset): CutoutMasks? = inner.cutout(asset)

        override fun cameraMotion(asset: MediaAsset): CameraMotion? = inner.cameraMotion(asset)

        override fun lut(id: String): CubeLut? = luts.getOrPut(id) { inner.lut(id) }
    }

    companion object {
        /** Preview renders at 540p on its short side: proxies are 720p, and the view is small. */
        const val PREVIEW_SHORT_SIDE = 540
        private const val IMAGE_SIDE = PREVIEW_SHORT_SIDE * 2
        private const val MAX_TEXTS = 32
        private const val TAG = "PreviewPlayer"

        // The replayable cache keeps the last frame, so a gesture redraws it through the
        // compositor without a seek.
        internal fun compositionPlayer(context: Context): CompositionPlayer =
            CompositionPlayer.Builder(context)
                .experimentalSetEnableReplayableCache(true)
                .build()

        fun previewSize(format: Format): tech.idct.clipra.core.model.Size {
            val output = format.outputSize
            val scale = PREVIEW_SHORT_SIDE.toFloat() / minOf(output.width, output.height)
            fun even(v: Float) = (v / 2).roundToInt() * 2
            return tech.idct.clipra.core.model.Size(
                even(output.width * scale),
                even(output.height * scale),
            )
        }
    }
}
