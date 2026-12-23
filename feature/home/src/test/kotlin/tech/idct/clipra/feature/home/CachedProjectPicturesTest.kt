package tech.idct.clipra.feature.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaFormat
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import tech.idct.clipra.core.data.db.ProjectIndexDao
import tech.idct.clipra.core.data.db.ProjectIndexEntry
import tech.idct.clipra.core.data.project.ProjectFiles
import tech.idct.clipra.core.data.project.ProjectRepository
import tech.idct.clipra.core.engine.media.LastingAccess
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.MediaImporter
import tech.idct.clipra.core.engine.media.Proxies
import tech.idct.clipra.core.engine.media.Thumbnails
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Recordings
import tech.idct.clipra.core.model.SharedCopies
import java.io.File
import kotlin.coroutines.CoroutineContext

/**
 * Home's project pictures after a cache clear (#217): a thumbnail the cache lost is made again
 * from the project's media while its original can be read, and comes from the cache after that.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class CachedProjectPicturesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var cache: MediaCache
    private lateinit var originals: File
    private lateinit var files: ProjectFiles
    private lateinit var repository: ProjectRepository
    private lateinit var project: Project

    @Before
    fun setUp() {
        cache = MediaCache(folder.newFolder("cache"))
        originals = folder.newFolder("originals")
        files = ProjectFiles(folder.newFolder("projects"))
        repository = repository(Dispatchers.IO)
        // Two photos on the card, with the cache emptied.
        val media = listOf(photo("stamp"), photo("tram"))
        project = Project(id = "lisbon", name = "Lisbon weekend", media = media)
        files.write(project)
    }

    private fun repository(io: CoroutineDispatcher): ProjectRepository {
        val copies = SharedCopies(File(folder.root, "shared"))
        val recordings = Recordings(File(folder.root, Recordings.FOLDER))
        return ProjectRepository(files, NoIndex, { 0L }, io, copies, recordings)
    }

    /** A photo whose original is a real picture, so its thumbnail can be made. */
    private fun photo(id: String): MediaAsset {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(200, 120, 60))
        original(id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return MediaAsset(
            id = id,
            uri = Uri.fromFile(original(id)).toString(),
            kind = MediaKind.Photo,
            displayName = "$id.png",
            width = 64,
            height = 48,
        )
    }

    private fun original(id: String) = File(originals, "$id.media")

    private fun pictures() = CachedProjectPictures(context, cache, repository)

    @Test
    fun aThumbnailTheCacheLostIsMadeAgain() = runBlocking {
        assertFalse(cache.thumbnail("stamp").exists())

        val picture = pictures().picture("lisbon", "stamp")

        assertNotNull(picture)
        assertEquals(64, picture!!.width)
        assertTrue(cache.thumbnail("stamp").exists())
    }

    @Test
    fun aThumbnailInTheCacheNeedsNoProject() = runBlocking {
        pictures().picture("lisbon", "stamp")
        // The next Home reads it from the cache, the project file unread.
        files.delete("lisbon")

        assertNotNull(pictures().picture("lisbon", "stamp"))
    }

    @Test
    fun aPhotoWhoseOriginalIsGoneShowsNothingUntilItIsFoundAgain() = runBlocking {
        val tram = project.asset("tram")!!
        original("tram").delete()
        val pictures = pictures()

        assertNull(pictures.picture("lisbon", "tram"))
        assertFalse(cache.thumbnail("tram").exists())

        // The editor makes it once the file is found again (#216); Home shows it.
        photo("tram")
        Thumbnails.thumbnail(context, tram, cache)
        assertNotNull(pictures.picture("lisbon", "tram"))
    }

    /**
     * Home stays in memory while the editor is open, and the editor deletes the pictures an
     * older Clipra made of an HDR video (#436): Home then shows the one made after.
     */
    @Test
    fun anHdrVideosNewThumbnailReplacesTheOneInMemory() = runBlocking {
        val beach = video("beach", MediaFormat.COLOR_TRANSFER_HLG)
        val pictures = pictures()
        thumbnail("beach", width = 16)
        assertEquals(16, pictures.picture("lisbon", "beach")?.width)

        val importer = MediaImporter(
            context,
            cache,
            Proxies(context, cache),
            SharedCopies(File(folder.root, "shared")),
            LastingAccess { true },
        )
        importer.restore(listOf(beach))
        thumbnail("beach", width = 32)

        assertEquals(32, pictures.picture("lisbon", "beach")?.width)
    }

    /**
     * Home is left while a picture waits for another HDR video's to be drawn (#436). That says
     * nothing about the video, so its picture is made the next time.
     */
    @Test
    fun aPictureGivenUpWhileItWaitsIsMadeTheNextTime() = runBlocking {
        val beach = video("beach", MediaFormat.COLOR_TRANSFER_HLG)
        files.write(project.copy(media = listOf(beach)))
        val drawing = Thumbnails::class.java.getDeclaredField("hdrStills")
            .apply { isAccessible = true }.get(null) as Mutex
        lateinit var home: Job
        // Leaves Home once the project is read; the next thing to wait for is the other picture.
        val leaving = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                block.run()
                home.cancel()
            }
        }
        val pictures = CachedProjectPictures(context, cache, repository(leaving))

        drawing.withLock {
            home = launch(start = CoroutineStart.LAZY) { pictures.picture("lisbon", "beach") }
            home.join()
        }

        // The JVM has no GL to draw an HDR picture with, so the video is an SDR one now.
        ShadowMediaExtractor.reset()
        video("beach", MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        val frame = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888)
        val source = DataSource.toDataSource(context, Uri.parse(beach.uri))
        ShadowMediaMetadataRetriever.addScaledFrame(source, 0, 320, 320, frame)
        assertEquals(16, pictures.picture("lisbon", "beach")?.width)
    }

    /** A video whose container names [transfer]. */
    private fun video(id: String, transfer: Int): MediaAsset {
        val original = original(id).apply { writeText("a video") }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1280, 720)
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, transfer)
        val source = DataSource.toDataSource(original.path)
        ShadowMediaExtractor.addTrack(source, format, ByteArray(8))
        val uri = Uri.fromFile(original).toString()
        return MediaAsset(id, uri, MediaKind.Video, "$id.mp4", 0, 1280, 720)
    }

    /** A thumbnail in the cache, [width] pixels wide. */
    private fun thumbnail(id: String, width: Int) {
        val bitmap = Bitmap.createBitmap(width, 9, Bitmap.Config.ARGB_8888)
        val file = cache.thumbnail(id).apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }

    /** Home's index, which the pictures don't read. */
    private object NoIndex : ProjectIndexDao {
        override fun observeAll(): Flow<List<ProjectIndexEntry>> = flowOf(emptyList())

        override suspend fun get(id: String): ProjectIndexEntry? = null

        override suspend fun upsert(entry: ProjectIndexEntry) = Unit

        override suspend fun delete(id: String) = Unit
    }
}
