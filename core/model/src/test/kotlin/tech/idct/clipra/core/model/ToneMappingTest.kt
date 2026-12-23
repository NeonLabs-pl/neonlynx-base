package tech.idct.clipra.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * HDR to SDR (#429) against clipra-desktop's own numbers: the SDR colour of every patch and every
 * step of the ramp on its two HDR test cards, computed in double precision from the cards' code
 * values. `scripts/goldens/hdr_cards.py` made `hdr-to-sdr.tsv` with the desktop's script, and
 * says how to make it again.
 *
 * Half a level is far above what `Float` loses (0.005) and below every mistake tried: gamma 2.2
 * for 2.4, a curve on each channel, colours outside BT.709 clipped, SDR white at 200 cd/m².
 */
class ToneMappingTest {
    /** One spot of a card: its 10-bit code values and its SDR colours, in levels. */
    private class Spot(
        val transfer: HdrTransfer,
        val part: String,
        val code: List<Int>,
        val fromBt2020: List<Float>,
        val fromBt709: List<Float>,
    )

    private val spots = javaClass.getResource("/hdr-to-sdr.tsv")!!.readText().trim().lines().drop(1)
        .map { line ->
            val cells = line.split('\t')
            Spot(
                transfer = if (cells[0] == "hlg") HdrTransfer.Hlg else HdrTransfer.Pq,
                part = cells[1],
                code = cells.slice(2..4).map { it.toInt() },
                fromBt2020 = cells.slice(5..7).map { it.toFloat() },
                fromBt709 = cells.slice(8..10).map { it.toFloat() },
            )
        }

    @Test
    fun theTableHoldsBothCards() {
        for (transfer in HdrTransfer.entries) {
            val card = spots.filter { it.transfer == transfer }
            assertEquals(40, card.count { it.part == "patch" })
            assertEquals(160, card.count { it.part == "ramp" })
        }
    }

    @Test
    fun hlgComesOutAsOnTheDesktop() = check(HdrTransfer.Hlg, bt2020 = true)

    @Test
    fun pqComesOutAsOnTheDesktop() = check(HdrTransfer.Pq, bt2020 = true)

    @Test
    fun hlgInBt709KeepsItsPrimaries() = check(HdrTransfer.Hlg, bt2020 = false)

    @Test
    fun pqInBt709KeepsItsPrimaries() = check(HdrTransfer.Pq, bt2020 = false)

    private fun check(transfer: HdrTransfer, bt2020: Boolean) {
        val hdr = HdrSignal(transfer, bt2020)
        for (part in listOf("patch", "ramp")) {
            val (spot, off) = spots.filter { it.transfer == transfer && it.part == part }
                .map { it to off(it, hdr) }
                .maxBy { it.second }
            assertTrue("$hdr, $part ${spot.code}: $off levels off", off <= TOLERANCE)
        }
    }

    /** How far the worst channel of [spot] is from the desktop's, in levels. */
    private fun off(spot: Spot, hdr: HdrSignal): Float {
        val expected = if (hdr.bt2020) spot.fromBt2020 else spot.fromBt709
        val actual = ToneMapping.toSdr(signal(spot.code), hdr)
        return (0..2).maxOf { abs(actual[it] * 255 - expected[it]) }
    }

    /** The R'G'B' of 10-bit limited range Y'CbCr (BT.2020, non-constant luminance). */
    private fun signal(code: List<Int>): FloatArray {
        val (kr, kg, kb) = listOf(0.2627f, 0.6780f, 0.0593f)
        val y = (code[0] - 64) / 876f
        val u = (code[1] - 512) / 896f
        val v = (code[2] - 512) / 896f
        return floatArrayOf(
            y + 2 * (1 - kr) * v,
            y - 2 * kb * (1 - kb) / kg * u - 2 * kr * (1 - kr) / kg * v,
            y + 2 * (1 - kb) * u,
        ).also { for (i in it.indices) it[i] = it[i].coerceIn(0f, 1f) }
    }

    private companion object {
        const val TOLERANCE = 0.5f
    }
}
