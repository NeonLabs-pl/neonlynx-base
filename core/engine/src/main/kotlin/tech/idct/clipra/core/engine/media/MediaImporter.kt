package tech.idct.clipra.core.engine.media

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.hadWrongTimes
import tech.idct.clipra.core.engine.render.hdrSignal
import tech.idct.clipra.core.engine.render.soundMime
import tech.idct.clipra.core.engine.render.videoFormat
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.SharedCopies
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Imports picked and shared media: keeps read access to it (the photo picker and the system file
 * picker need no storage permission), inspects it, makes a thumbnail and queues the proxy, and
 * starts the waveform of anything with sound, so the timeline has it by the time it is shown. The
 * clip is editable at once; preview reads the original until the proxy is ready.
 *
 * Media whose provider offers no lasting access (every share measured, #338) is copied into
 * [copies] first and linked there, so it is still there once the grant ends.
 */
@Singleton
class MediaImporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val cache: MediaCache,
    private val proxies: Proxies,
    private val copies: SharedCopies,
    private val access: LastingAccess,
) {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun import(uri: Uri): MediaAsset = withContext(Dispatchers.IO) {
        val lasting = uri.scheme != ContentResolver.SCHEME_CONTENT || access.take(uri)
        prepare(if (lasting) MediaInspector.inspect(context, uri) else copied(uri))
    }

    /**
     * Imports an item another app shared (#338). A share is another app's input, so only its
     * `content:` links to other apps' providers are read: a `file:` link, or a link to one of
     * Clipra's own providers, could point into Clipra's own storage. Such a link is refused
     * unopened, as an item that can't be read ([IllegalArgumentException]).
     */
    suspend fun importShared(uri: Uri): MediaAsset {
        require(isOtherAppsContent(uri)) { "A share may only bring other apps' content links" }
        return import(uri)
    }

    /** Imports a voiceover recorded into app storage (#41), named [displayName]. */
    suspend fun importRecording(file: File, displayName: String): MediaAsset =
        withContext(Dispatchers.IO) {
            val asset = MediaInspector.inspect(context, Uri.fromFile(file))
            prepare(asset.copy(kind = MediaKind.Audio, displayName = displayName, recorded = true))
        }

    /**
     * Makes again what the import made and the cache lost (#217), as after the system or
     * Settings cleared it: the thumbnail and the proxy of each of [media], whose originals can
     * be read. Filmstrips and waveforms come back on their own once they are shown. What an older
     * Clipra made wrong goes first ([renew]), and is made again with the rest. Reads the
     * originals, so this runs off the main thread.
     */
    suspend fun restore(media: List<MediaAsset>) {
        renew(media)
        // The thumbnails first, a frame each, so the proxies then have the decoders to themselves.
        for (asset in media) {
            try {
                Thumbnails.thumbnail(context, asset, cache)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // As when storage is full: Home and the media bin show no picture for it until
                // it can be made, the next time the project opens.
            }
        }
        media.forEach(proxies::request)
    }

    /**
     * Deletes what an older Clipra made wrong of each of [media]: everything, where it went by
     * times that aren't the file's (#437), got what the edit lists cut off a sound wrong (#441,
     * #448), showed what they cut off a late picture (#450) or made a proxy of a late picture that
     * began too early (#452), or the darker or flat pictures of an HDR video (ADR 0009, point 6).
     * Whoever asks for files that are missing calls this before, or it finds the old ones and makes
     * more from them. Each media is looked at once, and one that can't be read keeps its files
     * until it can. Reads the originals, so this runs off the main thread.
     */
    fun renew(media: List<MediaAsset>) {
        for (asset in media) {
            if (asset.kind == MediaKind.Photo || cache.isRenewed(asset.id)) continue
            try {
                cache.renew(asset.id, outdated(asset) ?: continue)
            } catch (_: Exception) {
                // The original can't be opened now, or the note couldn't be written, as when
                // storage is full: looked at again next time.
            }
        }
    }

    /** What an older Clipra made wrong of [asset]; null when its original has nothing to read. */
    private fun outdated(asset: MediaAsset): MediaCache.Outdated? =
        MediaSources.read(context, asset.uri) {
            val video = videoFormat()
            when {
                video == null && (asset.kind == MediaKind.Video || soundMime() == null) -> null
                hadWrongTimes(context, asset.uri) -> MediaCache.Outdated.Everything
                video?.hdrSignal() != null -> MediaCache.Outdated.Pictures
                else -> MediaCache.Outdated.Nothing
            }
        }

    private fun isOtherAppsContent(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        // An authority may name a user first ("10@media"); the provider is what follows.
        val authority = uri.authority?.substringAfterLast('@') ?: return false
        val own = context.packageName
        return authority.isNotEmpty() && authority != own && !authority.startsWith("$own.")
    }

    /**
     * The media of [uri], which Clipra can read now but not keep, copied into [copies] (#338):
     * described as the item describes itself (its name, its date taken and its fingerprint,
     * which the copy shares), and linked to the copy. Content copied before is not copied again.
     */
    private fun copied(uri: Uri): MediaAsset {
        val asset = MediaInspector.inspect(context, uri)
        val extension = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(context.contentResolver.getType(uri))
            ?: asset.displayName.substringAfterLast('.', "").ifEmpty { null }
        val copy = copies.file(asset.id, extension)
        if (!copy.isFile || copy.length() != asset.sizeBytes) write(uri, copy, asset.id)
        return asset.copy(uri = Uri.fromFile(copy).toString())
    }

    /**
     * Writes [uri]'s content to [target]: into a partial file beside it first, then renamed into
     * place once it is whole and has the [fingerprint] it was imported with. Written in app
     * storage, not the cache: a file made in the cache keeps the cache's group, and the system
     * would count the copy as cache. A copy that fails, as on a full phone, leaves no file and
     * throws; a partial file a killed app left is removed by a later copy once it is stale.
     */
    private fun write(uri: Uri, target: File, fingerprint: String) {
        val folder = target.parentFile!!
        folder.mkdirs()
        val stale = System.currentTimeMillis() - STALE_PARTIAL_MS
        folder.listFiles { file ->
            file.name.endsWith(SharedCopies.PARTIAL) && file.lastModified() < stale
        }?.forEach { it.delete() }
        val partial = File.createTempFile(".copy", SharedCopies.PARTIAL, folder)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("The shared item can't be opened")
            input.use {
                FileOutputStream(partial).use { out ->
                    input.copyTo(out)
                    out.fd.sync()
                }
            }
            val copied = FileInputStream(partial).channel.use {
                MediaInspector.fingerprint(it, it.size())
            }
            if (copied != fingerprint) throw IOException("The shared item changed while copied")
            Files.move(
                partial.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            partial.delete()
        }
    }

    private suspend fun prepare(asset: MediaAsset): MediaAsset {
        // Another project may have had the same media, with files of an older Clipra.
        renew(listOf(asset))
        Thumbnails.thumbnail(context, asset, cache)
        proxies.request(asset)
        if (asset.hasAudio || asset.kind == MediaKind.Audio) {
            background.launch {
                val originals = ProjectMediaResolver(context, cache, forExport = true, 0)
                runCatching { Waveforms.waveform(context, asset, cache, originals) }
            }
        }
        return asset
    }

    private companion object {
        /** No copy takes a day: a partial file that old was left by a killed app. */
        const val STALE_PARTIAL_MS = 24 * 60 * 60 * 1000L
    }
}

/**
 * Makes a proxy in the background. Proxies are made one at a time: a phone has only a few video
 * codecs, and several 4K clips picked together would take them all, failing the proxies and
 * leaving none for the preview.
 */
@HiltWorker
class ProxyWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val cache: MediaCache,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val mediaId = inputData.getString(KEY_MEDIA_ID) ?: return Result.success()
        val uri = inputData.getString(KEY_URI)?.let(Uri::parse) ?: return Result.success()
        val proxy = cache.proxy(mediaId)
        if (proxy.exists()) return Result.success()
        return try {
            ProxyGenerator.generate(applicationContext, uri, proxy)
            // The preview plays the proxy from its next rebuild.
            cache.voiceReady()
            Result.success()
        } catch (_: Exception) {
            // A failed proxy would fail every proxy queued after it; the editor plays the
            // original instead.
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val KEY_MEDIA_ID = "mediaId"
        private const val KEY_URI = "uri"
        private const val MAX_ATTEMPTS = 2
        private const val TAG_PREFIX = "proxy-"
        const val QUEUE = "proxies"

        /** The tag of the work that makes the proxy of [mediaId] (#217). */
        fun tag(mediaId: String): String = TAG_PREFIX + mediaId

        /** The media id in a proxy work's [tag]; null for its other tags. */
        fun mediaId(tag: String): String? = tag.takeIf { it.startsWith(TAG_PREFIX) }
            ?.removePrefix(TAG_PREFIX)

        /** Queues the proxy of [asset] after the ones queued before; use [Proxies.request]. */
        internal fun enqueue(context: Context, asset: MediaAsset): Operation {
            val request = OneTimeWorkRequestBuilder<ProxyWorker>()
                .setInputData(workDataOf(KEY_MEDIA_ID to asset.id, KEY_URI to asset.uri))
                .addTag(tag(asset.id))
                .build()
            return WorkManager.getInstance(context)
                .enqueueUniqueWork(QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
