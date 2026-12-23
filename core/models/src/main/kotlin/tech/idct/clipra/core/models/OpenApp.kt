package tech.idct.clipra.core.models

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * A number no other tap of Clipra's has: 0 is Android's own for the tap on the app's grouped
 * notifications, 2 the export notification's (`ExportService`). Android does not compare extras.
 */
private const val OPEN_APP_REQUEST = 1

/**
 * The tap on a long task's notification (#423): brings Clipra to the front as it was left, or
 * starts it when its task is gone. Null when the app has no launcher activity.
 *
 * The launch intent loses its package, which the launcher's own intent does not have. Some
 * Android versions compare it, and a tap with a file picker open then puts a second activity
 * on top of it.
 */
fun openApp(context: Context): PendingIntent? {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: return null
    intent.setPackage(null).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(
        context,
        OPEN_APP_REQUEST,
        intent,
        PendingIntent.FLAG_IMMUTABLE,
    )
}
