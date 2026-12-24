package tech.idct.clipra.core.engine.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.DefaultMuxer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.suspendCancellableCoroutine
import tech.idct.clipra.core.engine.render.CanvasClips
import tech.idct.clipra.core.engine.render.EditLists
import tech.idct.clipra.core.engine.render.LateStart
import tech.idct.clipra.core.engine.render.LayerCompositor
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.hdrSignal
import tech.idct.clipra.core.engine.render.shownSize
import tech.idct.clipra.core.engine.render.soundMime
import tech.idct.clipra.core.engine.render.soundTrack
import tech.idct.clipra.core.engine.render.startUs
import tech.idct.clipra.core.engine.render.videoFormat
import tech.idct.clipra.core.engine.render.videoTimeline
import tech.idct.clipra.core.engine.render.videoTrack
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.Size
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Makes the 720p H.264 proxy the editor plays: short side 720, a key frame every second for
 * quick seeking, sound kept. Export always reads the original.
 *
 * An HDR video's proxy is SDR, drawn by the layer compositor, so that the preview shows what the
 * export will (ADR 0009, point 4). Media3 would convert it its own way, darker. So is the proxy of
 * a video whose picture is late and has its start cut off: Media3 keeps what was cut off (#450).
 */
@OptIn(UnstableApi::class)
object ProxyGenerator {
    const val SHORT_SIDE = 720

    /** Videos larger than 720p get a proxy; smaller ones are edited as they are. */
    fun needsProxy(asset: MediaAsset): Boolean =
        asset.kind == MediaKind.Video && minOf(asset.width, asset.height) > SHORT_SIDE

    /** The size of a copy of a video shown at [video]: its own, at most the proxy's. */
    internal fun size(video: Size): Size {
        val scale = minOf(1f, SHORT_SIDE.toFloat() / minOf(video.width, video.height))
        fun even(side: Int) = maxOf(2, (side * scale / 2).roundToInt() * 2)
        return Size(even(video.width), even(video.height))
    }

    suspend fun generate(context: Context, source: Uri, output: File) {
        output.parentFile?.mkdirs()
        val partial = File(output.path + ".part").apply { delete() }
        // Throws when the file can't be opened, so that ProxyWorker tries again: a proxy made as
        // if the video were SDR, or had no sound, would stay for good.
        val (video, sound) = MediaSources.read(context, source.toString()) {
            videoFormat() to soundMime()
        }
        checkNotNull(video) { "No picture in $source" }
        val lists = EditLists.of(context, source.toString())
        val fromUs = lists?.pictureFromUs ?: 0
        // Media3 would keep the frames that were cut off, in the empty edit (#450).
        val cutAndLate = fromUs > 0 && (lists?.pictureUs ?: 0) < fromUs
        val (pictureUs, soundUs) = MediaSources.read(context, source.toString()) {
            startUs(context, source.toString(), checkNotNull(videoTrack())) to
                (soundTrack()?.let { startUs(context, source.toString(), it) } ?: 0)
        }
        if (video.hdrSignal() == null && !cutAndLate) {
            val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(
                    Effects(emptyList(), listOf(Presentation.createForShortSide(SHORT_SIDE))),
                )
                .build()
            val muxers = muxers(maxOf(0, pictureUs), soundUs, sound != null)
            transform(context, muxers) { it.start(item, partial.path) }
        } else {
            val timesUs = FrameTimes.of(context, source.toString()).shown(fromUs)
            check(timesUs.isNotEmpty()) { "No frames in $source" }
            val canvas = File(output.path + ".canvas")
            try {
                CanvasClips.write(canvas, timesUs.asSequence())
                val composition =
                    composited(source, size(video.shownSize()), timesUs, canvas, sound)
                val muxers = muxers(timesUs.first(), soundUs, sound != null)
                transform(context, muxers) { it.start(composition, partial.path) }
            } finally {
                canvas.delete()
            }
        }
        check(partial.renameTo(output)) { "Couldn't move the proxy into place" }
    }

    /**
     * Muxers that keep the first picture at [firstUs]. Where the sound is late too, nothing would
     * start at 0 and Media3 would move the whole file, so there only that picture goes to 0.
     */
    private fun muxers(firstUs: Long, soundUs: Long, sound: Boolean): Muxer.Factory =
        LateStart.Factory(DefaultMuxer.Factory(), if (soundUs > 0) 0 else firstUs, sound)

    /**
     * [source] drawn by the compositor, tone mapped when it is HDR, at [size] onto [canvas], a
     * blank clip with a picture at each of the video's own frame times, [timesUs]: person masks
     * and camera motion are made from the proxy and applied to the original by those times.
     * [sound] is what its sound is, if any.
     */
    private fun composited(
        source: Uri,
        size: Size,
        timesUs: List<Long>,
        canvas: File,
        sound: String?,
    ): Composition {
        val endUs = timesUs.last() + TAIL_US
        val timeline = videoTimeline(source.toString(), size, endUs, canvasRate(timesUs))
        val picture = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(canvas)))
            .setRemoveAudio(true)
            .setEffects(Effects(emptyList(), listOf(LayerCompositor(timeline))))
            .build()
        val sequences = mutableListOf(
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(picture).build(),
        )
        if (sound != null) {
            val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setRemoveVideo(true)
                .build()
            sequences +=
                EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).addItem(item).build()
        }
        // AAC is copied, as Transformer does for the proxies of SDR videos; other sound is encoded.
        return Composition.Builder(sequences)
            .setTransmuxAudio(sound == MimeTypes.AUDIO_AAC)
            .build()
    }

    /**
     * The frame rate that lets no frame of [timesUs] show early: half a frame at it is how early
     * the compositor may show one, so it follows from the shortest gap between two.
     */
    internal fun canvasRate(timesUs: List<Long>): Int {
        val gapUs = timesUs.zipWithNext { a, b -> b - a }.minOrNull() ?: return MIN_CANVAS_RATE
        return ceil(1e6 / gapUs).toInt().coerceIn(MIN_CANVAS_RATE, MAX_CANVAS_RATE)
    }

    /** Runs the Transformer that [start] starts, to its end. */
    private suspend fun transform(
        context: Context,
        muxers: Muxer.Factory,
        start: (Transformer) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        var transformer: Transformer? = null
        suspendCancellableCoroutine { continuation ->
            // Transformer runs on the thread that builds it; the main looper is always there.
            main.post {
                transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setMuxerFactory(muxers)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder().setiFrameIntervalSeconds(1f).build(),
                            )
                            .build(),
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            continuation.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            continuation.resumeWithException(exportException)
                        }
                    })
                    .build()
                    .also(start)
            }
            continuation.invokeOnCancellation { main.post { transformer?.cancel() } }
        }
    }

    /**
     * How long the timeline goes on after the last frame. The canvas's picture for a frame can
     * come a few microseconds after it, since the muxer rounds times to 1/90000 s, and past the
     * timeline's end the compositor draws black.
     */
    private const val TAIL_US = 1_000_000L

    private const val MIN_CANVAS_RATE = 30

    /** Half a frame at it, 0.5 ms, is still far more than a muxer rounds frame times by. */
    private const val MAX_CANVAS_RATE = 1_000
}
