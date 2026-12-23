package tech.idct.clipra.core.engine.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * What an MP4 or MOV file itself says of when its tracks start and how long it plays (#437). The
 * clips are the instrumented tests' (`scripts/goldens/hdr_times.py`), the numbers are worked out by
 * hand from their boxes; the other files are made here, box by box.
 */
class EditListsTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** The lists only take off the delay of the B-frames (1024 / 15360 s) and of the encoder. */
    @Test
    fun anUntouchedVideoStartsAtZero() {
        assertSays(clip("untouched"), pictureUs = 0, soundUs = -21_333, lengthUs = 3_000_000)
    }

    @Test
    fun aCutVideoStartsBeforeItsCut() {
        assertSays(clip("cut"), pictureUs = -500_000, soundUs = -521_333, lengthUs = 2_500_000)
    }

    /** All the frames are still there, a whole group of pictures ahead of the cut. */
    @Test
    fun aCutBehindALaterKeyFrameCountsFromTheFirstFrame() {
        assertSays(
            clip("cut-behind-key"),
            pictureUs = -1_200_000,
            soundUs = -1_221_333,
            lengthUs = 1_800_000,
        )
    }

    @Test
    fun aLateSoundStartsAfterItsPicture() {
        assertSays(clip("late-sound"), pictureUs = 0, soundUs = 378_666, lengthUs = 3_000_000)
    }

    /** Where Media3 starts a sound: after its empty edit, whatever is cut off it (#441). */
    @Test
    fun aSoundIsSilentForItsEmptyEdit() {
        assertEquals(378_666L, read(clip("late-sound"))!!.soundFromUs)
        assertEquals(400_000L, read(clip("late-cut-sound"))!!.soundFromUs)
        assertEquals(0L, read(clip("cut"))!!.soundFromUs)
    }

    /** Media3 and Android 11 show nothing before, whatever is cut off the picture (#450). */
    @Test
    fun aPictureShowsNothingForItsEmptyEdit() {
        val late = clip("late-cut-picture")
        assertSays(late, pictureUs = 200_000, soundUs = -21_333, lengthUs = 3_200_000)
        assertEquals(700_000L, read(late)!!.pictureFromUs)
        assertEquals(0L, read(clip("cut"))!!.pictureFromUs)
        assertEquals(0L, read(clip("late-cut-sound"))!!.pictureFromUs)
    }

    /** The empty edit counts in the movie's scale (600), everything else in the track's. */
    @Test
    fun aLatePictureStartsAfterItsEmptyEdit() {
        val file = mp4(
            track("vide", edits = listOf(240L to -1L, 1_800L to 3_000L), firstOffset = 3_000),
            track("soun", scale = 48_000, length = 144_000),
        )
        assertSays(file, pictureUs = 400_000, soundUs = null, lengthUs = 3_400_000)
    }

    /** As Android 11 reads such lists. */
    @Test
    fun anEmptyEditAloneOnlyStartsTheTrackLater() {
        val file = mp4(track("vide", edits = listOf(240L to -1L), firstOffset = 3_000))
        assertSays(file, pictureUs = 433_333, soundUs = null, lengthUs = 400_000)
    }

    @Test
    fun theFirstOfTwoStretchesSaysWhereTheTrackStarts() {
        val file = mp4(track("vide", edits = listOf(600L to 45_000L, 300L to 180_000L)))
        assertSays(file, pictureUs = -500_000, soundUs = null, lengthUs = 1_500_000)
    }

    /** Android 11 leaves them out too. The other track's list still counts. */
    @Test
    fun aListOfMoreThanTwoEntriesCountsAsNone() {
        val long = track("vide", edits = List(3) { 600L to 45_000L }, length = 270_000)
        assertNull(read(mp4(long)))
        val sound = track("soun", scale = 48_000, edits = listOf(600L to 24_000L))
        assertSays(mp4(long, sound), pictureUs = null, soundUs = -500_000, lengthUs = 3_000_000)
    }

    @Test
    fun longBoxesHoldTheSameNumbers() {
        val edits = listOf(240L to -1L, 1_800L to 3_000L)
        val file = mp4(track("vide", edits = edits, firstOffset = 3_000, long = true), long = true)
        assertSays(file, pictureUs = 400_000, soundUs = null, lengthUs = 3_400_000)
    }

    /** A signed offset, as in files whose B-frames count back from their key frame. */
    @Test
    fun aFirstFrameCanCountBack() {
        val file = mp4(track("vide", edits = listOf(1_800L to 0L), firstOffset = -3_000))
        assertSays(file, pictureUs = -33_333, soundUs = null, lengthUs = 3_000_000)
    }

    /** An edit without a length plays to the track's end. */
    @Test
    fun anEditWithoutALengthIsAsLongAsItsTrack() {
        val file = mp4(track("vide", edits = listOf(0L to 0L), length = 270_000))
        assertSays(file, pictureUs = 0, soundUs = null, lengthUs = 3_000_000)
        val unknown = mp4(track("vide", edits = listOf(0L to 0L), length = 0))
        assertSays(unknown, pictureUs = 0, soundUs = null, lengthUs = 0)
    }

    /** The first track of a kind is the one that is played; others count for the length only. */
    @Test
    fun theFirstTrackOfEachKindCounts() {
        val file = mp4(
            track("text", edits = listOf(60_000L to 90_000L)),
            track("vide", edits = listOf(600L to 45_000L)),
            track("vide", edits = listOf(1_200L to 90_000L)),
        )
        assertSays(file, pictureUs = -500_000, soundUs = null, lengthUs = 2_000_000)
    }

    @Test
    fun aFileWithoutAnEditListSaysNothing() {
        assertNull(read(mp4(track("vide", length = 270_000), track("soun", length = 270_000))))
    }

    /** Its samples and their times are in other boxes. */
    @Test
    fun aFragmentedFileSaysNothing() {
        val track = track("vide", edits = listOf(600L to 45_000L))
        assertNull(read(mp4(track, box("mvex", box("trex", ByteArray(24))))))
    }

    @Test
    fun aFileThatMakesNoSenseSaysNothing() {
        val whole = mp4(track("vide", edits = listOf(600L to 45_000L)))
        assertNull(read(ByteArray(0)))
        assertNull(read("RIFF a sound of another kind WAVE".toByteArray()))
        // Cut off at any place, or with any one byte broken, it never throws.
        for (size in whole.indices) read(whole.copyOf(size))
        for (at in whole.indices) {
            for (value in listOf(0x00, 0x7F, 0x80, 0xFF)) {
                read(whole.copyOf().also { it[at] = value.toByte() })
            }
        }
    }

    /** Otherwise what is made from it would keep the wrong times for good. */
    @Test
    fun aFileThatCannotBeReadThrows() {
        val file = folder.newFile().apply { writeBytes(clip("cut")) }
        val channel = FileChannel.open(file.toPath()).apply { close() }
        assertThrows(IOException::class.java) { EditLists.read(channel) }
    }

    private fun assertSays(file: ByteArray, pictureUs: Long?, soundUs: Long?, lengthUs: Long) {
        val says = read(file)!!
        assertEquals("picture", pictureUs, says.pictureUs)
        assertEquals("sound", soundUs, says.soundUs)
        assertEquals("length", lengthUs, says.lengthUs)
    }

    private fun clip(name: String): ByteArray =
        javaClass.getResourceAsStream("/$name.mp4")!!.use { it.readBytes() }

    private val scratch: File by lazy { folder.newFile() }

    private fun read(bytes: ByteArray): EditLists? {
        scratch.writeBytes(bytes)
        return FileChannel.open(scratch.toPath()).use(EditLists::read)
    }

    /** A movie of [inMovie] boxes at 600 ticks a second, its samples ahead of them. */
    private fun mp4(vararg inMovie: ByteArray, long: Boolean = false): ByteArray =
        box("ftyp", "isom".toByteArray()) + box("mdat", ByteArray(32), long) +
            box("moov", header("mvhd", 600, 0, long) + inMovie.reduce(ByteArray::plus), long)

    /** A track at [scale] ticks a second, its edits as length (in the movie's ticks) and start. */
    private fun track(
        kind: String,
        scale: Int = 90_000,
        length: Long = 0,
        edits: List<Pair<Long, Long>>? = null,
        firstOffset: Int? = null,
        long: Boolean = false,
    ): ByteArray {
        val offsets = firstOffset?.let { box("ctts", ints(0, 1, 90, it)) } ?: ByteArray(0)
        val samples = box("minf", handler("url ") + box("stbl", offsets))
        val media = box("mdia", header("mdhd", scale, length, long) + handler(kind) + samples)
        return box("trak", (edits?.let { box("edts", editList(it, long)) } ?: ByteArray(0)) + media)
    }

    private fun editList(edits: List<Pair<Long, Long>>, long: Boolean): ByteArray {
        val entries = edits.map { (length, start) ->
            val times = if (long) {
                longs(length, start)
            } else {
                ints(length.toInt(), start.toInt())
            }
            times + ints(1 shl 16)
        }
        return box(
            "elst",
            ints(if (long) 1 shl 24 else 0, edits.size) + entries.reduce(ByteArray::plus),
        )
    }

    private fun handler(kind: String) = box("hdlr", ints(0, 0) + kind.toByteArray() + ByteArray(13))

    /** `mvhd` and `mdhd` begin alike: when it was made and changed, the scale and the length. */
    private fun header(type: String, scale: Int, length: Long, long: Boolean): ByteArray = box(
        type,
        if (long) {
            ints(1 shl 24) + longs(7, 7) + ints(scale) + longs(length)
        } else {
            ints(0, 7, 7, scale, length.toInt())
        } + ByteArray(8),
    )

    private fun box(type: String, inside: ByteArray, long: Boolean = false): ByteArray = if (long) {
        ints(1) + type.toByteArray() + longs(inside.size + 16L) + inside
    } else {
        ints(inside.size + 8) + type.toByteArray() + inside
    }

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

    private fun longs(vararg values: Long): ByteArray =
        ByteBuffer.allocate(values.size * 8).apply { values.forEach(::putLong) }.array()
}
