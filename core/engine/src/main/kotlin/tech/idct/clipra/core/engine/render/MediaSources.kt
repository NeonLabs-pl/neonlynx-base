package tech.idct.clipra.core.engine.render

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import tech.idct.clipra.core.model.Size
import java.io.File

/**
 * Media is either a file in app storage (proxies, recordings) or a content URI from the photo
 * picker (originals). Engine code takes both as a string.
 */
internal object MediaSources {
    fun uri(source: String): Uri =
        if (source.startsWith("content:") || source.startsWith("file:")) {
            Uri.parse(source)
        } else {
            Uri.fromFile(File(source))
        }

    fun open(context: Context, source: String): MediaExtractor = MediaExtractor().apply {
        if (source.startsWith("content:")) {
            setDataSource(context, Uri.parse(source), null)
        } else {
            setDataSource(source.removePrefix("file://"))
        }
    }

    /** What the container of [source] says of its picture; null when it has none or can't be read. */
    fun videoFormat(context: Context, source: String): MediaFormat? = try {
        read(context, source) { videoFormat() }
    } catch (_: Exception) {
        null
    }

    /** What [block] reads from the container of [source]; throws when it can't be opened. */
    fun <T> read(context: Context, source: String, block: MediaExtractor.() -> T): T {
        val extractor = open(context, source)
        return try {
            extractor.block()
        } finally {
            extractor.release()
        }
    }
}

/** The track the compositor draws: the first video track, or null. */
internal fun MediaExtractor.videoTrack(): Int? = (0 until trackCount).firstOrNull {
    getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
}

/** The track whose sound is read: the first sound track, or null. */
internal fun MediaExtractor.soundTrack(): Int? = (0 until trackCount).firstOrNull {
    getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
}

/** What the container says of the picture the compositor draws; null when it has none. */
internal fun MediaExtractor.videoFormat(): MediaFormat? = videoTrack()?.let(::getTrackFormat)

/** The MIME type of the sound; null when there is none. */
internal fun MediaExtractor.soundMime(): String? =
    soundTrack()?.let { getTrackFormat(it).getString(MediaFormat.KEY_MIME) }

/** A video track's size as it is shown, upright. */
internal fun MediaFormat.shownSize(): Size {
    val width = getInteger(MediaFormat.KEY_WIDTH)
    val height = getInteger(MediaFormat.KEY_HEIGHT)
    val turned = getInteger(MediaFormat.KEY_ROTATION, 0) % 180 != 0
    return if (turned) Size(height, width) else Size(width, height)
}
