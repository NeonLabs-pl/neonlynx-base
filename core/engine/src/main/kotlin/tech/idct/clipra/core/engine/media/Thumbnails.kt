package tech.idct.clipra.core.engine.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tech.idct.clipra.core.engine.render.EditLists
import tech.idct.clipra.core.engine.render.MediaSources
import tech.idct.clipra.core.engine.render.TrackOffset
import tech.idct.clipra.core.engine.render.VideoStills
import tech.idct.clipra.core.engine.render.hdrSignal
import tech.idct.clipra.core.engine.render.selectTimed
import tech.idct.clipra.core.engine.render.videoTrack
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import java.io.File
import java.io.IOException

/**
 * Stills for Home, the media bin and the timeline's filmstrips, cached as JPEG files. Frames of
 * an HDR file are drawn by the compositor, as the preview and the export show them (ADR 0009,
 * point 5); every other video, the proxies of HDR ones included, is read with
 * `MediaMetadataRetriever`.
 */
object Thumbnails {
    private const val THUMBNAIL_SIZE = 320
    private const val FILMSTRIP_HEIGHT = 96

    /**
     * One still of an HDR file at a time: each opens a decoder of its own, a clip's filmstrip
     * asks for up to 64 at once, and a phone has only a few. A coroutine lock, so the ones that
     * wait hold no thread.
     */
    private val hdrStills = Mutex()

    /** The cached thumbnail of [asset], made on first use; null for sound or unreadable media. */
    suspend fun thumbnail(context: Context, asset: MediaAsset, cache: MediaCache): File? =
        cached(cache, asset.id, cache.thumbnail(asset.id)) {
            when (asset.kind) {
                MediaKind.Photo -> decodePhoto(context, Uri.parse(asset.uri), THUMBNAIL_SIZE)

                MediaKind.Video -> frame(
                    context,
                    Uri.parse(asset.uri),
                    0,
                    THUMBNAIL_SIZE,
                    THUMBNAIL_SIZE,
                )

                MediaKind.Audio -> null
            }
        }

    /**
     * Filmstrip frame [index] (one per second of the media), read from the proxy when there is
     * one; null when the media can't be read.
     */
    suspend fun filmstripFrame(
        context: Context,
        asset: MediaAsset,
        cache: MediaCache,
        index: Int,
    ): File? = cached(cache, asset.id, cache.filmstripFrame(asset.id, index)) {
        val proxy = cache.proxy(asset.id)
        val uri = if (proxy.exists()) Uri.fromFile(proxy) else Uri.parse(asset.uri)
        val width = if (asset.height > 0) asset.width * FILMSTRIP_HEIGHT / asset.height else 0
        val timeUs = index * MediaCache.FILMSTRIP_STEP_US
        frame(context, uri, timeUs, width.coerceAtLeast(1), FILMSTRIP_HEIGHT)
    }

    /**
     * [file], a picture of [mediaId], made from what [read] gives unless it is there; null when
     * that is nothing. A picture that may have been read from an old file, deleted meanwhile
     * ([MediaCache.keepPicture]), is read again.
     */
    private suspend fun cached(
        cache: MediaCache,
        mediaId: String,
        file: File,
        read: suspend () -> Bitmap?,
    ): File? {
        do {
            val version = cache.pictureVersion(mediaId)
            if (file.exists()) return file
            val bitmap = read()
            if (bitmap != null &&
                save(bitmap, file) { move -> cache.keepPicture(mediaId, version, move) }
            ) {
                return file
            }
        } while (cache.pictureVersion(mediaId) != version)
        return null
    }

    /**
     * The picture of [asset] at [sourceTimeUs] (in the asset's own time), no larger than
     * [maxSide], read from the proxy when there is one: the still that live filter thumbnails
     * start from. A video's key frame nearest to that time, or with [exact] its frame there, as
     * the Cutout board needs it to pick a colour from. Null when the media can't be read.
     */
    suspend fun still(
        context: Context,
        asset: MediaAsset,
        cache: MediaCache,
        sourceTimeUs: Long,
        maxSide: Int,
        exact: Boolean = false,
    ): Bitmap? {
        if (asset.kind ==
            MediaKind.Photo
        ) {
            return decodePhoto(context, Uri.parse(asset.uri), maxSide)
        }
        if (asset.kind != MediaKind.Video) return null
        val proxy = cache.proxy(asset.id)
        val uri = if (proxy.exists()) Uri.fromFile(proxy) else Uri.parse(asset.uri)
        val size = asset.displaySize
        val scale = if (size.width > 0 && size.height > 0) {
            maxSide.toFloat() / maxOf(size.width, size.height)
        } else {
            1f
        }
        val width = maxOf(1, (size.width * scale).toInt())
        val height = maxOf(1, (size.height * scale).toInt())
        return frame(context, uri, sourceTimeUs, width, height, exact)
    }

    /**
     * A photo decoded no larger than [maxSide] on its long side, keeping memory small, and turned
     * upright by its EXIF orientation, as galleries show it. Null when it can't be read, as a
     * photo deleted from the gallery or no longer shared with Clipra.
     */
    fun decodePhoto(context: Context, uri: Uri, maxSide: Int): Bitmap? = try {
        readPhoto(context, uri, maxSide)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun readPhoto(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val orientation = exifOrientation(context, uri)
        if (orientation <= ExifInterface.ORIENTATION_NORMAL) return decoded
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)

            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }

    /** The EXIF orientation of a photo, or [ExifInterface.ORIENTATION_UNDEFINED]. */
    fun exifOrientation(context: Context, uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_UNDEFINED,
            )
        } ?: ExifInterface.ORIENTATION_UNDEFINED
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_UNDEFINED
    }

    /** Whether an EXIF orientation turns the picture by a quarter, swapping width and height. */
    fun swapsSides(orientation: Int): Boolean = orientation in setOf(
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_ROTATE_90,
        ExifInterface.ORIENTATION_TRANSVERSE,
        ExifInterface.ORIENTATION_ROTATE_270,
    )

    /** The frame of the video [uri] at [timeUs], fitted into [width] × [height]. */
    private suspend fun frame(
        context: Context,
        uri: Uri,
        timeUs: Long,
        width: Int,
        height: Int,
        exact: Boolean = false,
    ): Bitmap? {
        val source = uri.toString()
        // None while the file can't be read: an HDR video taken for SDR would keep a flat picture.
        val (hdr, offset, fromUs) = try {
            // In here: it throws when the file can't be opened.
            val fromUs = EditLists.of(context, source)?.pictureFromUs ?: 0
            MediaSources.read(context, source) {
                videoTrack()?.let {
                    val hdr = getTrackFormat(it).hdrSignal()
                    Triple(hdr, selectTimed(context, source, it), fromUs)
                }
            }
        } catch (_: Exception) {
            null
        } ?: return null
        if (hdr == null) {
            // Asked for an earlier time, it gives what was cut off a late picture (#450).
            val shownUs = maxOf(timeUs, fromUs)
            return retrieved(context, uri, shownUs, offset, width, height, exact)
        }
        return hdrStills.withLock {
            try {
                VideoStills.draw(context, source, timeUs, exact, width, height)
            } catch (e: Exception) {
                // Whatever a decoder or GL throws, as when the file goes meanwhile.
                Log.w("Thumbnails", "No still of an HDR video at $timeUs us", e)
                null
            }
        }
    }

    private fun retrieved(
        context: Context,
        uri: Uri,
        timeUs: Long,
        offset: TrackOffset,
        width: Int,
        height: Int,
        exact: Boolean,
    ): Bitmap? = try {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(context, uri)
            val option = if (exact) {
                MediaMetadataRetriever.OPTION_CLOSEST
            } else {
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            }
            retriever.getScaledFrameAtTime(offset.toExtractor(timeUs), option, width, height)
        }
    } catch (_: RuntimeException) {
        null
    }

    /** Writes [bitmap] and has [keep] move it to [file]; false when that didn't. */
    private fun save(bitmap: Bitmap, file: File, keep: (move: () -> Unit) -> Boolean): Boolean {
        file.parentFile?.mkdirs()
        // A file of its own for each writer: Home and the editor can make the same still at once.
        val partial = File.createTempFile(file.name, ".part", file.parentFile)
        try {
            partial.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            return keep { partial.renameTo(file) }
        } finally {
            partial.delete()
        }
    }
}
