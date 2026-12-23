package tech.idct.clipra.core.engine.media

import android.content.Context
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.selectTimed
import tech.idct.clipra.core.engine.render.videoTrack

/**
 * When each frame of a video shows, from its container, without decoding: the times a frame
 * index of `MediaMetadataRetriever` stands for. Phone footage is rarely evenly spaced at the
 * rate it claims (30.06 fps, or variable), so spreading the duration evenly over the frames put
 * the steadying and the masks a little off the frames they belong to.
 *
 * A video cut without encoding starts at a key frame before the cut, and the frames up to the cut
 * have times below 0, or below where a late picture starts. They are listed too, since the
 * retriever's index counts them.
 */
internal class FrameTimes(private val times: LongArray) {
    /** Frame [index]'s time, or [fallback] when the container lists fewer frames. */
    fun at(index: Int, fallback: Long): Long = times.getOrElse(index) { fallback }

    /** The index of the frame nearest [timeUs], or [fallback] when none are listed. */
    fun nearest(timeUs: Long, fallback: Int): Int {
        if (times.isEmpty()) return fallback
        val i = times.binarySearch(timeUs)
        if (i >= 0) return i
        val after = -i - 1
        return when {
            after == 0 -> 0
            after == times.size -> times.lastIndex
            timeUs - times[after - 1] <= times[after] - timeUs -> after - 1
            else -> after
        }
    }

    /**
     * When the pictures the video shows start, from [fromUs] on, where its picture starts: every
     * frame's time, and [fromUs] itself for the frame before it that still shows there, where the
     * video was cut between two frames.
     */
    fun shown(fromUs: Long = 0): List<Long> {
        val shown = times.filter { it >= fromUs }.distinct()
        val cut = times.isNotEmpty() && times.first() < fromUs
        return if (cut && shown.firstOrNull() != fromUs) listOf(fromUs) + shown else shown
    }

    companion object {
        /**
         * The frame times of [source] (a file path or a content URI); none when it has no picture.
         * Throws when it can't be opened: masks and camera motion are kept by these times, and
         * would keep evenly spread ones for good.
         */
        fun of(context: Context, source: String): FrameTimes = MediaSources.read(context, source) {
            val times = ArrayList<Long>()
            videoTrack()?.let { track ->
                val offset = selectTimed(context, source, track)
                // Not until a time below 0: only the end of the file has no track.
                while (sampleTrackIndex >= 0) {
                    times += offset.toFile(sampleTime)
                    advance()
                }
            }
            // Samples come in decoding order; frames show in time order.
            FrameTimes(times.sorted().toLongArray())
        }
    }
}
