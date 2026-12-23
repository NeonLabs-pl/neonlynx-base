package tech.idct.clipra.core.engine.media

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The pictures an older Clipra made of HDR videos (#436, ADR 0009, point 6): the proxy, the
 * thumbnail, the filmstrip and the reversed copies go once, when a project opens or the video is
 * imported again, and are made again as after a cleared cache. Nothing else goes, and no picture
 * read from an old file comes back.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OldPicturesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val pool = Executors.newFixedThreadPool(8)
    private lateinit var cache: MediaCache
    private lateinit var importer: MediaImporter

    @Before
    fun setUp() {
        cache = MediaCache(folder.newFolder("cache"))
        val copies = SharedCopies(File(folder.root, "files/shared"))
        val proxies = Proxies(context, cache)
        importer = MediaImporter(context, cache, proxies, copies, LastingAccess { true })
    }

    @After
    fun tearDown() {
        scope.cancel()
        pool.shutdownNow()
    }

    @Test
    fun hdrVideosPicturesGoOnceAndSdrOnesStay() {
        val hlg = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        val pq = asset(video("pq", MediaFormat.COLOR_TRANSFER_ST2084))
        val sdr = asset(video("sdr", MediaFormat.COLOR_TRANSFER_SDR_VIDEO))
        val plain = asset(video("plain", transfer = null))
        val old = pictures(hlg) + pictures(pq)
        val kept = pictures(sdr) + pictures(plain)

        restore(hlg, pq, sdr, plain)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
        assertEquals(kept, kept.filter { it.exists() })

        // Made again, by this version: they stay from now on.
        val made = pictures(hlg) + pictures(pq)
        restore(hlg, pq, sdr, plain)
        assertEquals(made, made.filter { it.exists() })
        assertEquals(kept, kept.filter { it.exists() })
    }

    /** A media's id is its content's fingerprint, so an older project may have it already. */
    @Test
    fun importingAnHdrVideoAgainTakesItsOldPicturesAway() = runBlocking {
        val uri = video("hlg", MediaFormat.COLOR_TRANSFER_HLG)
        val old = pictures(asset(uri))

        importer.import(uri)

        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    @Test
    fun aFreshlyImportedHdrVideoIsMadeOnce() = runBlocking {
        val asset = importer.import(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        val made = pictures(asset)

        // The editor does this whenever the project's media change.
        restore(asset)

        assertEquals(made, made.filter { it.exists() })
    }

    @Test
    fun onlyPicturesGo() {
        val hdr = asset(video("pq", MediaFormat.COLOR_TRANSFER_ST2084))
        pictures(hdr)
        val kept = listOf(
            cache.reversedSound(ReversedSounds.key(hdr, null), 0, 1_000_000),
            cache.waveform(hdr.id),
            cache.cutout(hdr.id),
            cache.stabilize(hdr.id),
            cache.voiceRecorded(hdr.id),
            cache.decodedSound(hdr.id),
        ).onEach { it.write() }

        restore(hdr)

        assertEquals(kept, kept.filter { it.exists() })
    }

    /** A preview built a moment earlier plays a proxy that is gone now. */
    @Test
    fun thePreviewHearsOfDeletedPicturesOnly() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        val sdr = asset(video("sdr", transfer = null))
        pictures(hdr)
        pictures(sdr)
        val version = cache.voiceVersion.value

        restore(sdr)
        assertEquals(version, cache.voiceVersion.value)
        assertEquals(0, cache.pictureVersion(sdr.id))

        restore(hdr)
        assertTrue(cache.voiceVersion.value > version)
        assertEquals(mapOf(hdr.id to 1), cache.pictureVersions.value)
    }

    @Test
    fun aVideoThatCannotBeReadKeepsItsPicturesUntilItCan() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        val old = pictures(hdr)

        restore(hdr.copy(uri = Uri.fromFile(File(folder.root, "gone.mp4")).toString()))
        assertEquals(old, old.filter { it.exists() })

        restore(hdr)
        assertEquals(emptyList<File>(), old.filter { it.exists() })
    }

    /** Settings shows the cache's size, and Clear empties it. */
    @Test
    fun theNotesTakeNoRoomAndGoWithTheCache() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        restore(hdr)
        assertTrue(cache.picturesRenewed(hdr.id))
        assertEquals(0L, cache.sizeBytes())

        cache.clear()
        assertFalse(cache.picturesRenewed(hdr.id))
    }

    /**
     * Two runs overlap: the first one is held after its deletes, the second starts, and must not
     * take away what is made meanwhile.
     */
    @Test
    fun anOverlappingRestoreDeletesNothingMadeAfterTheFirst() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        pictures(hdr)
        val deleted = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        // Runs inside the first run's step, on its thread.
        scope.launch {
            cache.pictureVersions.drop(1).collect {
                deleted.countDown()
                goOn.await(20, TimeUnit.SECONDS)
            }
        }
        val first = thread { restore(hdr) }
        assertTrue(deleted.await(20, TimeUnit.SECONDS))
        val proxy = cache.proxy(hdr.id).write()

        val second = thread { restore(hdr) }
        // It waits for the first one's step, or is through already.
        while (second.state != Thread.State.BLOCKED && second.isAlive) Thread.sleep(1)
        goOn.countDown()
        first.join(20_000)
        second.join(20_000)

        assertTrue(proxy.exists())
    }

    /**
     * Whoever starts reading once the number has changed must not find an old file: what it
     * reads is kept for good.
     */
    @Test
    fun theVersionChangesOnceTheOldPicturesAreGone() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        val old = pictures(hdr)
        var left: List<File>? = null
        scope.launch {
            cache.pictureVersions.drop(1).collect { left = old.filter { it.exists() } }
        }

        restore(hdr)

        assertEquals(emptyList<File>(), left)
    }

    @Test
    fun aPictureReadBeforeTheDeleteIsNotKept() {
        val hdr = asset(video("hlg", MediaFormat.COLOR_TRANSFER_HLG))
        pictures(hdr)
        val version = cache.pictureVersion(hdr.id)
        restore(hdr)

        assertFalse(cache.keepPicture(hdr.id, version) { error("Kept") })
        var kept = false
        assertTrue(cache.keepPicture(hdr.id, cache.pictureVersion(hdr.id)) { kept = true })
        assertTrue(kept)
    }

    /** Its tile would stay empty otherwise. A photo here, whose reading a test can be part of. */
    @Test
    fun aRefusedPictureIsReadAgain() = runBlocking {
        val photo = File(folder.root, "photo.png")
        val picture = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        photo.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = Uri.fromFile(photo).toString()
        val asset = MediaAsset("photo", uri, MediaKind.Photo, "photo.png", 0, 64, 48)
        cache.proxy(asset.id).write()
        // The old pictures go once the photo is being read.
        val reading = object : ContextWrapper(context) {
            override fun getContentResolver(): ContentResolver {
                cache.renewPictures(asset.id, hdr = true)
                return super.getContentResolver()
            }
        }

        val made = Thumbnails.thumbnail(reading, asset, cache)

        assertEquals(1, cache.pictureVersion(asset.id))
        assertEquals(cache.thumbnail(asset.id), made)
        assertTrue(cache.thumbnail(asset.id).exists())
    }

    /** The timeline asks for its frames while the project opens. */
    @Test
    fun noFilmstripFrameOfTheOldProxyIsLeft() {
        var left = 0
        repeat(100) { round ->
            val hdr = asset(video("strip-$round", MediaFormat.COLOR_TRANSFER_HLG))
            val proxy = cache.proxy(hdr.id).write()
            val source = DataSource.toDataSource(context, Uri.fromFile(proxy))
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
            ShadowMediaExtractor.addTrack(DataSource.toDataSource(proxy.path), format, ByteArray(8))
            for (i in 0 until FRAMES) {
                val picture = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                val timeUs = i * MediaCache.FILMSTRIP_STEP_US
                ShadowMediaMetadataRetriever.addScaledFrame(source, timeUs, 170, 96, picture)
            }
            val start = CountDownLatch(1)
            val reads = (0 until FRAMES).map { i ->
                pool.submit {
                    start.await()
                    runBlocking { Thumbnails.filmstripFrame(context, hdr, cache, i) }
                }
            }
            start.countDown()
            Thread.sleep(round % 10L)
            restore(hdr)
            reads.forEach { it.get(20, TimeUnit.SECONDS) }
            // The original gives no frame on the JVM, so what is there came from the old proxy.
            left += (0 until FRAMES).count { cache.filmstripFrame(hdr.id, it).exists() }
        }
        assertEquals(0, left)
    }

    private fun restore(vararg media: MediaAsset) = runBlocking { importer.restore(media.toList()) }

    /** A 1080p video whose container names [transfer]. */
    private fun video(name: String, transfer: Int?): Uri {
        val file = File(folder.root, "$name.mp4").apply { writeText("a video named $name") }
        val uri = Uri.fromFile(file)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1920, 1080)
        transfer?.let { format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, it) }
        // The engine opens a file by its path, the inspector and the thumbnails by its link.
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(file.path), format, ByteArray(8))
        val source = DataSource.toDataSource(context, uri)
        for ((key, value) in mapOf(
            MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO to "yes",
            MediaMetadataRetriever.METADATA_KEY_DURATION to "4000",
            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH to "1920",
            MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT to "1080",
        )) {
            ShadowMediaMetadataRetriever.addMetadata(source, key, value)
        }
        return uri
    }

    private fun asset(uri: Uri): MediaAsset =
        MediaInspector.inspect(context, uri).also { assertEquals(MediaKind.Video, it.kind) }

    /** Every kind of picture of [asset], there now. */
    private fun pictures(asset: MediaAsset): List<File> = listOf(
        cache.proxy(asset.id),
        cache.thumbnail(asset.id),
        cache.filmstripFrame(asset.id, 0),
        cache.filmstripFrame(asset.id, 3),
        cache.reversedVideo(asset.id, 0, 1_000_000),
    ).onEach { it.write() }

    private fun File.write(): File = apply {
        parentFile!!.mkdirs()
        writeText("picture")
    }

    private companion object {
        /** As many as are asked for at once. */
        const val FRAMES = 40
    }
}
