package tech.idct.clipra.core.engine.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tech.idct.clipra.core.model.VoiceCleanup
import tech.idct.clipra.core.model.VoiceEngine
import java.io.File

/**
 * Proxies, thumbnails, filmstrip frames, waveforms and cleaned voices, keyed by media id. They live in the cache directory:
 * the system may clear them, and Clipra makes them again when they are needed. Project documents
 * never store these paths.
 */
class MediaCache(private val root: File) {
    /** The bytes the cache takes now (Settings, #74). */
    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Deletes every proxy, thumbnail, waveform and cleaned voice. Projects and exported videos
     * live elsewhere and stay; Clipra makes these files again when it needs them.
     */
    fun clear() {
        root.listFiles()?.forEach { it.deleteRecursively() }
        voiceChanges.update { it + 1 }
    }

    /** What an older Clipra made of a media that has to be made again. */
    internal enum class Outdated {
        Nothing,

        /** The pictures of an HDR video, made with another tone mapping (ADR 0009, point 6). */
        Pictures,

        /** Everything: it was made or is kept by times the file doesn't mean (#437). */
        Everything,
    }

    /**
     * Says that what the cache has of [mediaId] is made as Clipra makes it today: an empty file,
     * which goes when the cache is cleared.
     */
    private fun renewedNote(mediaId: String): File = File(root, "$NOTES/$mediaId-v$RENEWED")

    /** Whether [renew] has nothing to do for [mediaId]. */
    internal fun isRenewed(mediaId: String): Boolean = renewedNote(mediaId).exists()

    /**
     * Notes that what the cache has of [mediaId] is made as Clipra makes it today, once, and first
     * deletes what is [old] of it, which is then made again as after a cleared cache. The check,
     * the deletes and the note are one step: an import and an opening project may ask at once, and
     * the second must not delete what was made after the first.
     */
    internal fun renew(mediaId: String, old: Outdated) {
        synchronized(pictureLock) {
            if (isRenewed(mediaId)) return
            val files = when (old) {
                Outdated.Nothing -> emptyList()
                Outdated.Pictures -> picturesOf(mediaId)
                Outdated.Everything -> filesOf(mediaId)
            }
            if (files.count { it.delete() } > 0) {
                // Only now: whoever read an old file until here has the number before.
                pictureDeletes.update { it + (mediaId to pictureVersion(mediaId) + 1) }
                voiceReady()
            }
            val note = renewedNote(mediaId)
            note.parentFile?.mkdirs()
            note.createNewFile()
        }
    }

    /**
     * The proxy, the thumbnail, the filmstrip and the reversed copies of [mediaId]. Not the
     * filmstrip's folder, since a frame may be on its way into it, and nothing that isn't a
     * picture, such as the reversed sound beside the reversed copies.
     */
    private fun picturesOf(mediaId: String): List<File> {
        val reversed = File(root, REVERSED).listFiles { file ->
            file.name.startsWith("$mediaId-") && file.name.endsWith(".mp4")
        }.orEmpty()
        return listOf(proxy(mediaId), thumbnail(mediaId)) + filmstrip(mediaId) + reversed
    }

    /** Every finished file of [mediaId], of whatever kind; one still being written stays. */
    private fun filesOf(mediaId: String): List<File> {
        val folders = root.listFiles { file -> file.isDirectory && file.name != NOTES }.orEmpty()
        return filmstrip(mediaId) + folders.flatMap { folder ->
            folder.listFiles { file ->
                val name = file.name
                (name.startsWith("$mediaId.") || name.startsWith("$mediaId-")) &&
                    file.extension !in UNFINISHED
            }.orEmpty().toList()
        }
    }

    private fun filmstrip(mediaId: String): List<File> =
        filmstripFrame(mediaId, 0).parentFile?.listFiles().orEmpty().toList()

    private val pictureLock = Any()
    private val pictureDeletes = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Each media's [pictureVersion], for those above 0. */
    val pictureVersions: StateFlow<Map<String, Int>> = pictureDeletes.asStateFlow()

    /**
     * How often the pictures of [mediaId], or all its files, were deleted because an older Clipra
     * had made them. Who keeps a picture or a waveform in memory asks for it before reading the
     * file and keeps it by this number too; who makes a picture reads it before opening the
     * source, for [keepPicture].
     */
    fun pictureVersion(mediaId: String): Int = pictureVersions.value[mediaId] ?: 0

    /**
     * Runs [move], which puts a picture of [mediaId] in its place, unless old pictures were
     * deleted since [version]: then it may have been read from one of them, and nothing would
     * make it again. False when it was not run.
     */
    internal fun keepPicture(mediaId: String, version: Int, move: () -> Unit): Boolean =
        synchronized(pictureLock) {
            (pictureVersion(mediaId) == version).also { if (it) move() }
        }

    /** The 720p H.264 proxy the editor plays instead of the original. */
    fun proxy(mediaId: String): File = File(root, "proxies/$mediaId.mp4")

    /** A still for Home and the media bin. */
    fun thumbnail(mediaId: String): File = File(root, "thumbnails/$mediaId.jpg")

    /** The waveform's peaks (#36), one byte per 20 ms. */
    fun waveform(mediaId: String): File = File(root, "waveforms/$mediaId.peaks")

    /** One filmstrip frame per [FILMSTRIP_STEP_US] of the media, for the timeline. */
    fun filmstripFrame(mediaId: String, index: Int): File =
        File(root, "filmstrips/$mediaId/$index.jpg")

    /** AI voice cleanup (#39): the media's sound as recorded, mono at 48 kHz. */
    fun voiceRecorded(mediaId: String): File = File(root, "voice/$mediaId.wav")

    /** The same sound as [engine] cleaned it, sample for sample. */
    fun voiceCleaned(mediaId: String, engine: VoiceEngine): File =
        File(root, "voice/$mediaId-${engine.name}.wav")

    /** The cleaned sound mixed with the recorded one at a strength: what plays and exports. */
    fun voiceMix(mediaId: String, cleanup: VoiceCleanup): File =
        File(root, "voice/$mediaId-${cleanup.engine.name}-${cleanup.percent}.wav")

    /**
     * What plays with noise reduction (#38): the recorded sound, or its [cleanup] mix, through
     * the spectral gate at [percent] strength.
     */
    fun voiceGated(mediaId: String, cleanup: VoiceCleanup?, percent: Int): File {
        val cleaned = cleanup?.let { "-${it.engine.name}-${it.percent}" }.orEmpty()
        return File(root, "voice/$mediaId$cleaned-gate$percent.wav")
    }

    /**
     * A reversed clip's sound (#22): [key]'s sound (`ReversedSounds.key`) from [fromUs] to [toUs]
     * of the media, back to front.
     */
    fun reversedSound(key: String, fromUs: Long, toUs: Long): File =
        File(root, "$REVERSED/$key-$fromUs-$toUs.wav")

    /**
     * A reversed clip's picture for the preview (#229): [mediaId] from [fromUs] to [toUs] at
     * proxy size, laid out back to front (`ReversedVideos`).
     */
    fun reversedVideo(mediaId: String, fromUs: Long, toUs: Long): File =
        File(root, "$REVERSED/$mediaId-$fromUs-$toUs.mp4")

    /**
     * [mediaId]'s sound decoded to 16-bit PCM WAV below Android 12 (#268), from its start, as the
     * export decodes it: what the preview and the export play in place of the compressed sound
     * (`DecodedSounds`).
     */
    fun decodedSound(mediaId: String): File = File(root, "sounds/$mediaId.wav")

    /** Where [mediaId] speaks (#40), as microsecond ranges, one per line. */
    fun speech(mediaId: String): File = File(root, "analysis/$mediaId.speech")

    /** The beats of [mediaId] (#40): its tempo, then a beat per line, in microseconds. */
    fun beats(mediaId: String): File = File(root, "analysis/$mediaId.beats")

    /** The camera's motion in [mediaId] (#54): the picture's shape, then a step per frame. */
    fun stabilize(mediaId: String): File = File(root, "stabilize/$mediaId.motion")

    /** The person masks of [mediaId] (#50), frame by frame (see `CutoutMasks`). */
    fun cutout(mediaId: String): File = File(root, "cutout/$mediaId.masks")

    /** The waveform of a voice [mix]. */
    fun voiceWaveform(mix: File): File = File(mix.path.removeSuffix(".wav") + ".peaks")

    private val voiceChanges = MutableStateFlow(0)

    /**
     * Changes each time a cleaned voice, an analysis, person masks (#50), a camera motion (#54),
     * a proxy (#217), a reversed clip's picture (#229) or a decoded sound (#268) are ready, so
     * the preview can pick them up, and when files it may play were deleted.
     */
    val voiceVersion: StateFlow<Int> = voiceChanges.asStateFlow()

    internal fun voiceReady() = voiceChanges.update { it + 1 }

    companion object {
        const val FILMSTRIP_STEP_US = 1_000_000L
        private const val REVERSED = "reversed"
        private const val NOTES = "renewed"

        /**
         * The version of what the notes stand for: the tone mapping (`ToneMapping`) of HDR videos'
         * pictures, and the times all files are kept by (`TrackOffset`). A new one has each media
         * whose original is there looked at again, once.
         */
        private const val RENEWED = 1

        /** The extensions of files that are still being written. */
        private val UNFINISHED = setOf("part", "tmp", "raw", "canvas", "none")
    }
}
