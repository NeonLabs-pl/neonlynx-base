package tech.idct.clipra.core.engine.media

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * This context, with every content link opening [file], except that the open number [failing],
 * counted from 1, fails: an original that can't be read for a moment. None fails for 0.
 */
internal fun Context.withOneFailedOpen(file: File, failing: Int): Context {
    val resolver = ContentResolver.wrap(OneFailedOpen(file, failing))
    return object : ContextWrapper(this) {
        override fun getContentResolver() = resolver

        override fun getApplicationContext() = this
    }
}

private class OneFailedOpen(private val file: File, private val failing: Int) : ContentProvider() {
    private var opens = 0

    // Media3 opens its sound on a thread of its own.
    @Synchronized
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        opens += 1
        if (opens == failing) throw FileNotFoundException("Open $failing of $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun onCreate() = true

    override fun getType(uri: Uri) = "video/mp4"

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ) = 0
}
