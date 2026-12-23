package tech.idct.clipra.core.engine.render

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * When an MP4 or MOV file itself says its picture and its sound start, and how long it plays, by the
 * edit lists in its `moov` box (#437). A video cut without encoding keeps the frames before the cut
 * and starts after them, and a track that starts later than the other has an empty edit first.
 *
 * One or two entries are read, as Android 11 reads them; a longer list counts as none.
 */
internal class EditLists private constructor(
    /**
     * When the first frame of the video track shows, the first in the file's own order: below 0
     * when the video was cut after it. Null when the track has no edit list.
     */
    val pictureUs: Long?,
    /** The same for the first piece of the sound track. */
    val soundUs: Long?,
    /** How long the sound's empty edit is, after which Media3 starts it; 0 when it has none. */
    val soundFromUs: Long,
    /** The same for the picture: the file has none before. */
    val pictureFromUs: Long,
    /** How long the longest video or sound track plays; 0 when the file doesn't say. */
    val lengthUs: Long,
) {
    private class Edit(val length: Long, val start: Long)

    private class Track(
        val kind: String,
        val scale: Long,
        val length: Long,
        val edits: List<Edit>,
        val firstOffset: Long,
    ) {
        fun startUs(movieScale: Long): Long? {
            val first = edits.firstOrNull() ?: return null
            val start = if (first.start == EMPTY) edits.getOrNull(1)?.start ?: 0 else first.start
            return us(firstOffset + late(movieScale) - maxOf(0, start), scale)
        }

        fun emptyUs(movieScale: Long): Long = us(late(movieScale), scale)

        /** The empty edit ahead of the track, in the track's ticks; 0 when it has none. */
        private fun late(movieScale: Long): Long {
            // The empty edit counts in the movie's ticks, the rest in the track's.
            val first = edits.firstOrNull()?.takeIf { it.start == EMPTY } ?: return 0
            return (Math.multiplyExact(first.length, scale) + movieScale / 2) / movieScale
        }

        fun lengthUs(movieScale: Long): Long =
            edits.sumOf { it.length }.takeIf { it > 0 }?.let { us(it, movieScale) }
                ?: us(length, scale)
    }

    private class Box(val file: FileChannel, val type: String, val from: Long, val to: Long) {
        /** The [size] bytes at [at] of what the box holds; throws when it is shorter. */
        fun read(at: Long, size: Int): ByteBuffer {
            if (at + size > to - from) throw EOFException()
            return file.read(from + at, size)
        }

        fun inside(): Sequence<Box> = file.boxes(from, to)

        fun find(vararg path: String): Box? = path.fold<String, Box?>(this) { box, type ->
            box?.inside()?.firstOrNull { it.type == type }
        }
    }

    companion object {
        /** The start of an edit that shows nothing. */
        private const val EMPTY = -1L

        /**
         * What the file [source] says; null when it has no edit list, is fragmented, or is no MP4
         * that makes sense. Throws when it can't be opened or read, as [MediaSources.read] does:
         * masks made as if it had no edit list would keep their wrong times for good.
         */
        fun of(context: Context, source: String): EditLists? {
            val uri = MediaSources.uri(source)
            val file = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("$source can't be opened")
            return file.use { FileInputStream(it.fileDescriptor).channel.use(::read) }
        }

        fun read(file: FileChannel): EditLists? = try {
            file.boxes(0, file.size()).firstOrNull { it.type == "moov" }?.let(::readMovie)
        } catch (_: EOFException) {
            null
        } catch (_: ArithmeticException) {
            null
        }

        private fun readMovie(movie: Box): EditLists? {
            if (movie.find("mvex") != null) return null
            val (movieScale) = scaleAndLength(movie.find("mvhd") ?: return null)
            val tracks = movie.inside().filter { it.type == "trak" }.mapNotNull(::readTrack)
                .filter { it.kind == "vide" || it.kind == "soun" }.toList()
            if (movieScale == 0L || tracks.all { it.edits.isEmpty() }) return null
            val picture = tracks.firstOrNull { it.kind == "vide" }
            val sound = tracks.firstOrNull { it.kind == "soun" }
            return EditLists(
                pictureUs = picture?.startUs(movieScale),
                soundUs = sound?.startUs(movieScale),
                soundFromUs = sound?.emptyUs(movieScale) ?: 0,
                pictureFromUs = picture?.emptyUs(movieScale) ?: 0,
                lengthUs = tracks.maxOf { it.lengthUs(movieScale) },
            )
        }

        private fun readTrack(track: Box): Track? {
            val kind = track.find("mdia", "hdlr")?.read(8, 4) ?: return null
            val (scale, length) = scaleAndLength(track.find("mdia", "mdhd") ?: return null)
            if (scale == 0L) return null
            return Track(
                String(kind.array(), Charsets.US_ASCII),
                scale,
                length,
                track.find("edts", "elst")?.let(::readEdits).orEmpty(),
                track.find("mdia", "minf", "stbl", "ctts")?.let(::readFirstOffset) ?: 0,
            )
        }

        private fun readEdits(list: Box): List<Edit> {
            val long = list.isLong()
            val count = list.read(4, 4).getInt()
            if (count !in 1..2) return emptyList()
            // Its length, its start and its speed.
            val size = if (long) 20 else 12
            return List(count) {
                val entry = list.read(8L + it * size, size)
                if (long) {
                    Edit(entry.getLong(), entry.getLong())
                } else {
                    Edit(entry.unsignedInt(), entry.getInt().toLong())
                }
            }
        }

        /** How long after its turn to be decoded the first frame shows, as with B-frames. */
        private fun readFirstOffset(offsets: Box): Long =
            if (offsets.read(4, 4).getInt() == 0) 0 else offsets.read(12, 4).getInt().toLong()

        /** The ticks a second and the length in them, of an `mvhd` or `mdhd` box. */
        private fun scaleAndLength(header: Box): Pair<Long, Long> = if (header.isLong()) {
            val numbers = header.read(20, 12)
            numbers.unsignedInt() to numbers.getLong()
        } else {
            val numbers = header.read(12, 8)
            numbers.unsignedInt() to numbers.unsignedInt()
        }

        /** Whether the box is of the version that holds times in 64 bits. */
        private fun Box.isLong(): Boolean = read(0, 1).get().toInt() == 1

        private fun ByteBuffer.unsignedInt(): Long = getInt().toLong() and 0xFFFF_FFFFL

        /**
         * Rounded towards 0, as Android 11 rounds. An AAC sound's delay is a whole number of its
         * pieces: rounded down, the first piece that is heard would come 1 us before 0.
         */
        private fun us(ticks: Long, scale: Long): Long =
            Math.multiplyExact(ticks, 1_000_000L) / scale

        /** The boxes from [from] to [to], up to one that doesn't fit in there. */
        private fun FileChannel.boxes(from: Long, to: Long): Sequence<Box> = sequence {
            var at = from
            while (at + 8 <= to) {
                val head = read(at, 8)
                val short = head.unsignedInt()
                val type = String(head.array(), 4, 4, Charsets.US_ASCII)
                val header = if (short == 1L) 16 else 8
                if (at + header > to) return@sequence
                val size = when (short) {
                    0L -> to - at
                    1L -> read(at + 8, 8).getLong()
                    else -> short
                }
                if (size < header || size > to - at) return@sequence
                yield(Box(this@boxes, type, at + header, at + size))
                at += size
            }
        }

        private fun FileChannel.read(at: Long, size: Int): ByteBuffer {
            val bytes = ByteBuffer.allocate(size)
            while (bytes.hasRemaining()) {
                if (read(bytes, at + bytes.position()) < 0) throw EOFException()
            }
            bytes.flip()
            return bytes
        }
    }
}
