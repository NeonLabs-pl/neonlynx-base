package tech.idct.clipra.core.engine.render

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build

/**
 * How far the times Android's extractor gives for a track are from the ones the file says (#437):
 * nothing from Android 11 on, whose extractor follows the file's edit list. Android 10's lists the
 * frames of a video cut without encoding from 0 on, those before the cut too, and starts a late
 * track at 0. The retriever and the decoders fed from the extractor count as it does.
 *
 * Everything Clipra keeps or shows by a media's time is in the file's times. Convert them where the
 * extractor or the retriever is asked for one or gives one, and nowhere else.
 */
@JvmInline
internal value class TrackOffset(private val us: Long) {
    /** The file's time for the [extractorUs] the extractor gave. */
    fun toFile(extractorUs: Long): Long = extractorUs + us

    /** What to ask the extractor for to get [fileUs]; its times start at 0. */
    fun toExtractor(fileUs: Long): Long = if (us == 0L) fileUs else maxOf(0, fileUs - us)

    companion object {
        val NONE = TrackOffset(0)
    }
}

/**
 * Selects [track], the first video or sound track of [source], before anything was read or sought,
 * and returns how to get the file's times from this extractor's. Throws when [source] can't be
 * opened again.
 *
 * It is the difference between the first time the file says and the first one the extractor gives,
 * not Android 10's rule worked out again: that one already takes off the delay of B-frames, and a
 * phone maker's may not.
 */
internal fun MediaExtractor.selectTimed(
    context: Context,
    source: String,
    track: Int,
): TrackOffset {
    selectTrack(track)
    if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q || sampleTrackIndex < 0) {
        return TrackOffset.NONE
    }
    val lists = EditLists.of(context, source) ?: return TrackOffset.NONE
    val mime = getTrackFormat(track).getString(MediaFormat.KEY_MIME).orEmpty()
    val startUs = if (mime.startsWith("video/")) lists.pictureUs else lists.soundUs
    return if (startUs == null) TrackOffset.NONE else TrackOffset(startUs - sampleTime)
}
