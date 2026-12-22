package tech.idct.clipra.core.models

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Not 0, which the export's notification uses: Android does not compare extras, so the two
 * would be one PendingIntent, and the download's tap would take the export's place.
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
