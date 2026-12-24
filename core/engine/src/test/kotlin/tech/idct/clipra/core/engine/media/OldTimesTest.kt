package tech.idct.clipra.core.engine.media

import android.content.Context
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.SharedCopies
import tech.idct.clipra.core.model.VoiceCleanup
import tech.idct.clipra.core.model.VoiceEngine
import java.io.File
import java.nio.ByteBuffer

/**
 * What an older Clipra made on Android 10 of media whose edit list its extractor ignores (#437),
 * and on any version of media whose edit lists cut off their sound (#441) or the start of their
 * picture, of a late one too, which then showed ahead of it (#450), and of videos with a late
 * picture, whose proxies began too early (#452): all of it was made or is kept by times the file
 * doesn't mean, so it goes once, when a project opens or the media is imported again, and is made
 * again as after a cleared cache. And how long such media are at import.
 *
 * The files are the instrumented tests' clips, of which the JVM's extractor knows only the tracks
 * named here and says that each starts at 0, as Android 10's does. The sound has the encoder's
 * delay that the real one reports.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29])
class OldTimesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var cache: MediaCache
    private lateinit var importer: MediaImporter

    @Before
    fun setUp() {
        cache = MediaCache(folder.newFolder("cache"))
        val copies = SharedCopies(File(folder.root, "files/shared"))
        val proxies = Proxies(context, cache)
        importer = MediaImporter(context, cache, proxies, copies, LastingAccess { true })
    }

    @Test
    fun everythingMadeOfACutVideoGoesOnce() {
        for (clip in listOf("cut", "cut-behind-key")) {
            val asset = asset(media(clip))
            val old = files(asset)
            val version = cache.voiceVersion.value

            restore(asset)

            assertEquals(clip, emptyList<File>(), old.filter { it.exists() })
            // The preview and the timeline hear of it.
            assertTrue(cache.voiceVersion.value > version)
            assertEquals(1, cache.pictureVersion(asset.id))

            // Made again, by this version: they stay from now on.
            val made = files(asset)
            restore(asset)
            assertEquals(clip, made, made.filter { it.exists() })
        }
    }

    /** Its picture was right, and what was made of its sound wasn't. */
    @Test
    @Config(sdk = [29, 30])
    fun everythingMadeOfAVideoWithALateSoundGoes() {
        assertAllGoes(media("late-sound"))
    }

    /** What was cut off its late picture showed in the empty edit ahead of it (#450). */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfAVideoWithALateAndCutPictureGoes() {
        assertAllGoes(media("late-cut-picture"))
    }

    /**
     * Android 10's extractor starts a late picture at 0, and on every version the proxy of one
     * began with its first frame, or, without sound, was early as a whole (#452).
     */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfAVideoWithALatePictureGoes() {
        assertAllGoes(media("late-picture"))
        assertAllGoes(media("late-picture-silent", sound = false))
    }

    /** Android 10's extractor starts that one at 0 too. */
    @Test
    fun everythingMadeOfAVideoWithAPictureOneFrameLateGoes() {
        assertAllGoes(oneFrameLate())
    }

    /** From Android 11 on the extractor had its times right, and one frame is no reason. */
    @Test
    @Config(sdk = [30, 31, 34])
    fun whatWasMadeOfAVideoWithAPictureOneFrameLateStays() {
        val asset = asset(oneFrameLate())
        val kept = files(asset)

        restore(asset)

        assertEquals(kept, kept.filter { it.exists() })
    }

    @Test
    fun everythingMadeOfACutSoundGoes() {
        val asset = asset(media("cut", video = false))
        assertEquals(MediaKind.Audio, asset.kind)
        val old = files(asset)

        restore(asset)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    /** The decoder took that much from wherever it started to read. */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfASoundWithACutStartGoes() {
        assertAllGoes(media("untouched", video = false, delay = 25_024))
    }

    /** The decoder held that much back, so all of it got times that were late. */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfASoundWithACutEndGoes() {
        assertAllGoes(media("untouched", video = false, padding = 43_200))
    }

    /** Its reversed copies froze at their end from Android 11 on. */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfACutVideoWithoutSoundGoes() {
        assertAllGoes(media("cut", sound = false))
    }

    /** What was cut off its sound was read in the silence ahead of it (#448). */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun everythingMadeOfAVideoWithALateAndCutSoundGoes() {
        assertAllGoes(media("late-cut-sound"))
    }

    /** Its edit lists only take off the delay of the B-frames and of the sound's encoder. */
    @Test
    @Config(sdk = [29, 30, 31, 34])
    fun whatWasMadeOfAnUntouchedVideoStays() {
        val asset = asset(media("untouched"))
        val kept = files(asset)

        restore(asset)

        assertEquals(kept, kept.filter { it.exists() })
        assertEquals(0, cache.pictureVersion(asset.id))
    }

    /**
     * Android 12 and later followed the edit list, and make no decoded copy: a late sound with
     * nothing cut off its start was read right.
     */
    @Test
    @Config(sdk = [34])
    fun nothingGoesWhereTheTimesWereRight() {
        val asset = asset(media("late-sound"))
        val kept = files(asset)

        restore(asset)

        assertEquals(kept, kept.filter { it.exists() })
    }

    @Test
    fun otherMediasFilesAndUnfinishedOnesStay() {
        val asset = asset(media("cut"))
        files(asset)
        val kept = files(asset(media("untouched"))) + listOf(
            File(cache.voiceRecorded(asset.id).path + ".raw").write(),
            File(cache.proxy(asset.id).path + ".part").write(),
            File(cache.waveform(asset.id).path + ".tmp").write(),
        )

        restore(asset)

        assertEquals(kept, kept.filter { it.exists() })
    }

    @Test
    fun aVideoThatCannotBeReadKeepsItsFilesUntilItCan() {
        val asset = asset(media("cut"))
        val old = files(asset)
        val original = File(Uri.parse(asset.uri).path!!)
        val away = File(folder.root, "away").also { original.renameTo(it) }

        // The extractor still knows it, so only the edit list can't be read.
        restore(asset)
        assertEquals(old, old.filter { it.exists() })

        away.renameTo(original)
        restore(asset)
        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    /** A media's id is its content's fingerprint, so an older project may have it already. */
    @Test
    fun importingACutVideoAgainTakesItsOldFilesAway() = runBlocking {
        val uri = media("cut")
        val old = files(asset(uri))

        importer.import(uri)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    /** Up to Android 15 the system's own length counts what was cut off. */
    @Test
    @Config(sdk = [29, 34])
    fun aVideoIsAsLongAsItPlays() {
        assertEquals(3_000_000, asset(media("untouched")).durationUs)
        assertEquals(3_000_000, asset(media("late-sound")).durationUs)
        assertEquals(2_500_000, asset(media("cut")).durationUs)
        assertEquals(1_800_000, asset(media("cut-behind-key")).durationUs)
        assertEquals(2_500_000, asset(media("cut", video = false)).durationUs)
    }

    /** No edit list to go by. */
    @Test
    fun anotherFileIsAsLongAsTheSystemSays() {
        val file = File(folder.root, "other.mp4").apply { writeText("no movie") }
        assertEquals(3_021_000, asset(known(file, video = true)).durationUs)
    }

    private fun restore(vararg media: MediaAsset) = runBlocking { importer.restore(media.toList()) }

    private fun assertAllGoes(uri: Uri) {
        val asset = asset(uri)
        val old = files(asset)

        restore(asset)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    /** The clip [name], or a sound with its bytes. */
    private fun media(
        name: String,
        video: Boolean = true,
        sound: Boolean = true,
        delay: Int? = DELAYS[name],
        padding: Int? = null,
    ): Uri {
        val file = File(folder.root, if (video) "$name.mp4" else "$name.m4a")
        javaClass.getResourceAsStream("/$name.mp4")!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        return known(file, video, sound, delay, padding)
    }

    /**
     * late-picture with its picture one frame late: the empty edit, the first entry of the first
     * edit list, is 1,600 of the movie's 48,000 ticks a second instead of 19,200.
     */
    private fun oneFrameLate(): Uri {
        val uri = media("late-picture")
        val file = File(uri.path!!)
        val bytes = file.readBytes()
        // Past the box's name, its version and its count.
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("elst") + 12
        val length = ByteBuffer.wrap(bytes, at, 4)
        assertEquals(19_200, length.getInt(at))
        length.putInt(at, 1_600)
        file.writeBytes(bytes)
        return uri
    }

    /** [file], as Android 10 knows it: its tracks, and the length of the longest. */
    private fun known(
        file: File,
        video: Boolean,
        sound: Boolean = true,
        delay: Int? = null,
        padding: Int? = null,
    ): Uri {
        val uri = Uri.fromFile(file)
        val opened = DataSource.toDataSource(file.path)
        if (video) {
            val picture = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 180)
            ShadowMediaExtractor.addTrack(opened, picture, ByteArray(8))
        }
        if (sound) {
            val track = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1)
            delay?.let { track.setInteger(MediaFormat.KEY_ENCODER_DELAY, it) }
            padding?.let { track.setInteger(MediaFormat.KEY_ENCODER_PADDING, it) }
            ShadowMediaExtractor.addTrack(opened, track, ByteArray(8))
        }
        val source = DataSource.toDataSource(context, uri)
        for ((key, value) in mapOf(
            MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO to if (video) "yes" else null,
            MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO to if (sound) "yes" else null,
            MediaMetadataRetriever.METADATA_KEY_DURATION to "3021",
            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH to "320",
            MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT to "180",
        )) {
            value?.let { ShadowMediaMetadataRetriever.addMetadata(source, key, it) }
        }
        return uri
    }

    private fun asset(uri: Uri): MediaAsset = MediaInspector.inspect(context, uri)

    /** Every kind of file the cache holds of [asset], there now. */
    private fun files(asset: MediaAsset): List<File> {
        val cleanup = VoiceCleanup(VoiceEngine.RNNoise)
        val mix = cache.voiceMix(asset.id, cleanup)
        return listOf(
            cache.proxy(asset.id),
            cache.thumbnail(asset.id),
            cache.filmstripFrame(asset.id, 0),
            cache.filmstripFrame(asset.id, 3),
            cache.waveform(asset.id),
            cache.voiceRecorded(asset.id),
            cache.voiceCleaned(asset.id, VoiceEngine.RNNoise),
            mix,
            cache.voiceWaveform(mix),
            cache.voiceGated(asset.id, null, 50),
            cache.reversedSound(ReversedSounds.key(asset, null), 0, 1_000_000),
            cache.reversedSound(ReversedSounds.key(asset, mix.path), 0, 1_000_000),
            cache.reversedVideo(asset.id, 0, 1_000_000),
            cache.decodedSound(asset.id),
            cache.speech(asset.id),
            cache.beats(asset.id),
            cache.stabilize(asset.id),
            cache.cutout(asset.id),
        ).onEach { it.write() }
    }

    private fun File.write(): File = apply {
        parentFile!!.mkdirs()
        writeText("made before")
    }

    private companion object {
        /** The encoder's delay Android's extractor reports of a clip's sound, in samples. */
        val DELAYS = mapOf("untouched" to 1_024, "cut" to 25_024, "cut-behind-key" to 58_624)
    }
}
