package tech.idct.clipra.core.engine.render

import android.media.MediaFormat
import tech.idct.clipra.core.model.HdrSignal
import tech.idct.clipra.core.model.HdrTransfer

/**
 * What the signal of a video track means (ADR 0009), or null when it is SDR, as a track that
 * names no transfer is. An HDR track's colours are BT.2020's unless it names BT.709: naming no
 * primaries, or any others, counts as BT.2020, as on the desktop.
 */
internal fun MediaFormat.hdrSignal(): HdrSignal? {
    val transfer = when (getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)) {
        MediaFormat.COLOR_TRANSFER_HLG -> HdrTransfer.Hlg
        MediaFormat.COLOR_TRANSFER_ST2084 -> HdrTransfer.Pq
        else -> return null
    }
    val standard = getInteger(MediaFormat.KEY_COLOR_STANDARD, 0)
    return HdrSignal(transfer, bt2020 = standard != MediaFormat.COLOR_STANDARD_BT709)
}
