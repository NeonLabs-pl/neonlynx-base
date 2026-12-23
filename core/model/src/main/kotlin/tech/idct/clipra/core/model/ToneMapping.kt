package tech.idct.clipra.core.model

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/** The transfer functions of HDR video (ITU-R BT.2100): how its signal stands for light. */
enum class HdrTransfer { Hlg, Pq }

/**
 * What the signal of an HDR video means: its [transfer], and whether its colours are BT.2020's
 * ([bt2020]), as HDR video's are, or BT.709's already.
 */
data class HdrSignal(val transfer: HdrTransfer, val bt2020: Boolean = true)

/**
 * HDR video as SDR (#429, ADR 0009): what happens to one pixel of an HLG or PQ video when it is
 * drawn. The maths and its constants are clipra-desktop's:
 *
 * 1. The signal becomes display light: PQ's EOTF, or HLG's inverse OETF and its OOTF on a
 *    1000 cd/m² display.
 * 2. BT.2020's primaries become BT.709's. A colour outside BT.709 moves onto its edge, toward
 *    the grey of its own luminance.
 * 3. The brightest channel goes through BT.2390's EETF, from [PEAK] to [WHITE]. The others keep
 *    their share of it, which keeps the hue.
 * 4. BT.1886's gamma encodes the result.
 *
 * Light is in PQ's units: 1 is 10000 cd/m². `Shaders.toneMapped` in `core:engine` is a
 * line-by-line port with these constants, and `HdrVideoTest` holds the two together.
 */
object ToneMapping {
    /** The SDR colour (BT.709, 0 to 1) of an HDR video's [signal] (R'G'B', 0 to 1). */
    fun toSdr(signal: FloatArray, hdr: HdrSignal): FloatArray {
        val light = when (hdr.transfer) {
            HdrTransfer.Hlg -> hlgLight(signal)
            HdrTransfer.Pq -> FloatArray(3) { pqLight(signal[it]) }
        }
        var rgb = if (hdr.bt2020) toBt709(light) else light
        val low = rgb.min()
        if (low < 0f) {
            val luma = ColorMath.luma(rgb)
            val keep = if (luma > 0f) luma / (luma - low) else 0f
            rgb = FloatArray(3) { if (luma > 0f) luma + (rgb[it] - luma) * keep else 0f }
        }
        val peak = rgb.max()
        if (peak > 0f) {
            val scale = pqLight(eetf(pqSignal(peak))) / peak
            rgb = FloatArray(3) { rgb[it] * scale }
        }
        return FloatArray(3) { (rgb[it] / WHITE).coerceIn(0f, 1f).pow(1 / GAMMA) }
    }

    /** PQ's EOTF (SMPTE ST 2084): the light of a signal. */
    private fun pqLight(e: Float): Float {
        val p = e.coerceIn(0f, 1f).pow(1 / PQ_M2)
        return ((p - PQ_C1).coerceAtLeast(0f) / (PQ_C2 - PQ_C3 * p)).pow(1 / PQ_M1)
    }

    /** The PQ signal of a light. */
    private fun pqSignal(light: Float): Float {
        val y = light.coerceAtLeast(0f).pow(PQ_M1)
        return ((PQ_C1 + PQ_C2 * y) / (1 + PQ_C3 * y)).pow(PQ_M2)
    }

    /** HLG's inverse OETF: the scene's light, 0 to 1. */
    private fun hlgScene(e: Float): Float =
        if (e <= 0.5f) e * e / 3 else (exp((e - HLG_C) / HLG_A) + HLG_B) / 12

    /** An HLG picture's light on its nominal display (the OOTF). */
    private fun hlgLight(signal: FloatArray): FloatArray {
        val scene = FloatArray(3) { hlgScene(signal[it]) }
        val luma = LUMA_2020[0] * scene[0] + LUMA_2020[1] * scene[1] + LUMA_2020[2] * scene[2]
        val gain = PEAK * luma.coerceAtLeast(1e-6f).pow(HLG_GAMMA - 1)
        return FloatArray(3) { gain * scene[it] }
    }

    /** BT.2020's primaries to BT.709's (ITU-R BT.2087); below 0 is outside BT.709. */
    private fun toBt709(c: FloatArray): FloatArray = FloatArray(3) {
        TO_709[it * 3] * c[0] + TO_709[it * 3 + 1] * c[1] + TO_709[it * 3 + 2] * c[2]
    }

    /** BT.2390's EETF on PQ signals: up to the knee as it is, then bent toward SDR white. */
    private fun eetf(e: Float): Float {
        val e1 = (e / SOURCE).coerceIn(0f, 1f)
        if (e1 < KNEE) return e1 * SOURCE
        val t = (e1 - KNEE) / (1 - KNEE)
        val t2 = t * t
        val t3 = t2 * t
        val bent = (2 * t3 - 3 * t2 + 1) * KNEE + (t3 - 2 * t2 + t) * (1 - KNEE) +
            (-2 * t3 + 3 * t2) * MAX_LUM
        return bent * SOURCE
    }

    /** The light every source is taken to reach: 1000 cd/m². */
    const val PEAK = 0.1f

    /** SDR white, BT.2408's reference white: 203 cd/m². */
    const val WHITE = 0.0203f

    /** BT.1886's gamma. */
    const val GAMMA = 2.4f

    const val PQ_M1 = 2610f / 16384
    const val PQ_M2 = 2523f / 4096 * 128
    const val PQ_C1 = 3424f / 4096
    const val PQ_C2 = 2413f / 4096 * 32
    const val PQ_C3 = 2392f / 4096 * 32

    const val HLG_A = 0.17883277f
    const val HLG_B = 1 - 4 * HLG_A
    val HLG_C = 0.5f - HLG_A * ln(4 * HLG_A)

    /** HLG's system gamma on a 1000 cd/m² display. */
    const val HLG_GAMMA = 1.2f

    /** The luminance of BT.2020's red, green and blue. */
    val LUMA_2020 = floatArrayOf(0.2627f, 0.6780f, 0.0593f)

    /** BT.2020's primaries to BT.709's in linear light, row by row. */
    val TO_709 = floatArrayOf(
        1.660491f, -0.5876411f, -0.0728499f,
        -0.1245505f, 1.1328999f, -0.0083494f,
        -0.0181508f, -0.1005789f, 1.1187297f,
    )

    /** The EETF's source peak as a PQ signal, SDR white as a share of it, and the knee. */
    val SOURCE = pqSignal(PEAK)
    val MAX_LUM = pqSignal(WHITE) / SOURCE
    val KNEE = 1.5f * MAX_LUM - 0.5f
}
