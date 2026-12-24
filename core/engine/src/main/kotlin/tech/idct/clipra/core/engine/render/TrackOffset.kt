package tech.idct.clipra.core.engine.render

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import kotlin.math.abs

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

/**
 * When [track], of which nothing was read, starts by the file [source]. A video cut without
 * encoding can begin with a key frame that shows after the next few frames in the file.
 */
internal fun MediaExtractor.startUs(context: Context, source: String, track: Int): Long {
    val offset = selectTimed(context, source, track)
    val firstUs = sampleTime
    var us = firstUs
    while (advance() && sampleTime < firstUs) us = minOf(us, sampleTime)
    unselectTrack(track)
    return offset.toFile(us)
}

/**
 * Whether Clipra 1.1 and before kept what it made of [source] by wrong times here. On every version:
 * from Android 11 on, the reversed copy of a video cut without encoding froze at its end, the
 * decoder took what the edit lists cut off the sound from wherever it read (#441), what was cut off
 * a late sound was read in the silence ahead of it (#448), what was cut off a late picture showed
 * ahead of it (#450), and the proxy of a video whose picture is late began with its first frame or
 * was early as a whole (#452). Below Android 12 also: by Android 10's times where they aren't the
 * file's, and its decoded sound without all of the time before a late start. An encoder's delay
 * (21 ms for AAC at 48 kHz) is no reason to make everything again, nor is a picture one frame late.
 */
internal fun MediaExtractor.hadWrongTimes(context: Context, source: String): Boolean {
    // First: it throws when the file can't be read, which keeps the media's files until it can.
    val lists = EditLists.of(context, source)
    if (lists != null && lists.pictureFromUs - (lists.pictureUs ?: 0) > ROUNDING_US) return true
    // The proxy of an SDR video began with its first frame, or was early as a whole (#452).
    if ((lists?.pictureUs ?: 0) > SOUND_OFF_US) return true
    // What was cut off a late sound was read in the silence ahead of it (#448).
    if (lists != null && lists.soundFromUs - (lists.soundUs ?: 0) > SOUND_OFF_US) return true
    val sound = soundTrack()
    if (sound != null && getTrackFormat(sound).cutUs() > SOUND_OFF_US) return true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return false
    videoTrack()?.let { track ->
        val offset = selectTimed(context, source, track)
        unselectTrack(track)
        if (abs(offset.toFile(0)) > ROUNDING_US) return true
    }
    val track = sound ?: return false
    val offset = selectTimed(context, source, track)
    val lateUs = maxOf(offset.toFile(sampleTime), lists?.soundFromUs ?: 0)
    return maxOf(abs(offset.toFile(0)), lateUs) > SOUND_OFF_US
}

/** The longer of what a sound's format says to cut off its start and off its end. */
private fun MediaFormat.cutUs(): Long = maxOf(
    getInteger(MediaFormat.KEY_ENCODER_DELAY, 0),
    getInteger(MediaFormat.KEY_ENCODER_PADDING, 0),
) * 1_000_000L / getInteger(MediaFormat.KEY_SAMPLE_RATE)

/** Two roundings of one time to microseconds can differ by one; no frame is this short. */
private const val ROUNDING_US = 100L

private const val SOUND_OFF_US = 50_000L
