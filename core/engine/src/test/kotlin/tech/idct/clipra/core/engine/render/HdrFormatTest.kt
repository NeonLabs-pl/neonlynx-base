package tech.idct.clipra.core.engine.render

import android.media.MediaFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tech.idct.clipra.core.model.HdrSignal
import tech.idct.clipra.core.model.HdrTransfer

/** Which videos count as HDR, and the program that draws them (#429, ADR 0009). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HdrFormatTest {
    @Test
    fun aTrackThatNamesNoHdrTransferIsSdr() {
        assertNull(signal(transfer = null, standard = null))
        // Primaries alone don't make a video HDR.
        assertNull(signal(transfer = null, standard = MediaFormat.COLOR_STANDARD_BT2020))
        for (transfer in listOf(
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO,
            MediaFormat.COLOR_TRANSFER_LINEAR,
        )) {
            assertNull(signal(transfer, MediaFormat.COLOR_STANDARD_BT709))
            assertNull(signal(transfer, MediaFormat.COLOR_STANDARD_BT2020))
        }
    }

    @Test
    fun hlgAndPqAreHdr() {
        assertEquals(
            HdrSignal(HdrTransfer.Hlg, bt2020 = true),
            signal(MediaFormat.COLOR_TRANSFER_HLG, MediaFormat.COLOR_STANDARD_BT2020),
        )
        assertEquals(
            HdrSignal(HdrTransfer.Pq, bt2020 = true),
            signal(MediaFormat.COLOR_TRANSFER_ST2084, MediaFormat.COLOR_STANDARD_BT2020),
        )
    }

    @Test
    fun onlyATrackThatNamesBt709KeepsItsPrimaries() {
        for ((transfer, hdr) in listOf(
            MediaFormat.COLOR_TRANSFER_HLG to HdrTransfer.Hlg,
            MediaFormat.COLOR_TRANSFER_ST2084 to HdrTransfer.Pq,
        )) {
            assertEquals(
                HdrSignal(hdr, bt2020 = false),
                signal(transfer, MediaFormat.COLOR_STANDARD_BT709),
            )
            assertEquals(HdrSignal(hdr, bt2020 = true), signal(transfer, standard = null))
            for (standard in listOf(
                MediaFormat.COLOR_STANDARD_BT601_PAL,
                MediaFormat.COLOR_STANDARD_BT601_NTSC,
            )) {
                assertEquals(HdrSignal(hdr, bt2020 = true), signal(transfer, standard))
            }
        }
    }

    /**
     * `mediump` was up to 34 levels off on a Galaxy S9, and emulators draw it as `highp`, so
     * only the text can hold the precision without a phone: the floats' and the sampler's, which
     * is `lowp` unless declared.
     */
    @Test
    fun theHdrProgramIsHighpFloatsAndSampler() {
        for (hdr in signals()) {
            val text = Shaders.toneMapped(hdr)
            assertTrue("$hdr", "precision highp float;" in text)
            assertTrue("$hdr", "uniform highp samplerExternalOES uTex;" in text)
            assertFalse("$hdr", "mediump" in text)
            assertFalse("$hdr", "lowp" in text)
        }
    }

    @Test
    fun eachSignalHasAProgramOfItsOwn() {
        val texts = signals().map(Shaders::toneMapped)
        assertEquals(4, texts.distinct().size)
        for (text in texts) assertNotEquals(Shaders.CLIP_EXTERNAL, text)
    }

    private fun signals() = HdrTransfer.entries.flatMap { transfer ->
        listOf(true, false).map { HdrSignal(transfer, bt2020 = it) }
    }

    private fun signal(transfer: Int?, standard: Int?): HdrSignal? =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, 1920, 1080).apply {
            transfer?.let { setInteger(MediaFormat.KEY_COLOR_TRANSFER, it) }
            standard?.let { setInteger(MediaFormat.KEY_COLOR_STANDARD, it) }
        }.hdrSignal()
}
