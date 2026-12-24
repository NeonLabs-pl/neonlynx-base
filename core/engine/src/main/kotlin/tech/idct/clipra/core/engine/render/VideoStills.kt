package tech.idct.clipra.core.engine.render

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import tech.idct.clipra.core.model.Size
import kotlin.math.roundToInt

/**
 * Stills of a video file drawn by the compositor, for HDR videos (ADR 0009, point 5): the system's
 * retriever gives their signal as it is on Android 10 and converts it in its own way from Android
 * 11 on, and this is the picture the preview and the export show.
 */
internal object VideoStills {
    /** Half of a frame at this rate is how early a frame may show. */
    private const val FRAME_RATE = 120

    /**
     * [source]'s frame at [timeUs], or the key frame nearest to it unless [exact], fitted into
     * [maxWidth] × [maxHeight] as `MediaMetadataRetriever` fits it. Before the first picture, as
     * in a video whose sound starts first, that picture. Blocks for as long as it takes to start
     * a decoder and decode up to the frame; throws when the video can't be read.
     */
    fun draw(
        context: Context,
        source: String,
        timeUs: Long,
        exact: Boolean,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap {
        val size: Size
        val atUs: Long
        val extractor = MediaSources.open(context, source)
        try {
            val track = checkNotNull(extractor.videoTrack()) { "No picture in $source" }
            size = fitted(extractor.getTrackFormat(track).shownSize(), maxWidth, maxHeight)
            val offset = extractor.selectTimed(context, source, track)
            atUs = if (exact) {
                // The compositor draws nothing before the first picture, a key frame.
                val mode = MediaExtractor.SEEK_TO_PREVIOUS_SYNC
                maxOf(timeUs, extractor.keyFrameUs(timeUs, mode, offset))
            } else {
                extractor.keyFrameUs(timeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC, offset)
            }
        } finally {
            extractor.release()
        }
        // A video cut without encoding has key frames ahead of its cut, which don't show: below
        // 0, or below where a late picture starts (#450).
        val shownUs = maxOf(EditLists.of(context, source)?.pictureFromUs ?: 0, atUs)
        val timeline = videoTimeline(source, size, endUs = shownUs + 1, FRAME_RATE)
        // Black otherwise: a broken stream can end without an error and without a frame.
        var missing = false
        val listener = object : LayerCompositor.Listener {
            override fun onFrameDrawn(presentationTimeUs: Long, drawTimeNs: Long) = Unit

            override fun onPictureMissing(clipId: String) {
                missing = true
            }
        }
        val still = StillRenderer.renderOnce(context, timeline, shownUs, listener)
        check(!missing) { "No frame at $shownUs us of $source" }
        return still
    }

    /** The time of the key frame a seek to [timeUs] in [mode] reaches, or of the next one. */
    private fun MediaExtractor.keyFrameUs(timeUs: Long, mode: Int, offset: TrackOffset): Long {
        val seekUs = offset.toExtractor(timeUs)
        seekTo(seekUs, mode)
        if (sampleTrackIndex < 0) seekTo(seekUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
        return if (sampleTrackIndex < 0) timeUs else offset.toFile(sampleTime)
    }

    /** [video] scaled into [maxWidth] × [maxHeight], up or down, its shape kept. */
    private fun fitted(video: Size, maxWidth: Int, maxHeight: Int): Size {
        val scale = minOf(maxWidth.toFloat() / video.width, maxHeight.toFloat() / video.height)
        return Size(
            maxOf(1, (video.width * scale).roundToInt()),
            maxOf(1, (video.height * scale).roundToInt()),
        )
    }
}
