package tech.idct.clipra.core.engine.media

import org.junit.Assert.assertEquals
import org.junit.Test
import tech.idct.clipra.core.model.Size

/** What the proxy of an HDR video is drawn on (#436): when its pictures are, and how large. */
class FrameTimesTest {
    @Test
    fun aVideosPicturesShowAtTheTimesOfItsFrames() {
        assertEquals(listOf(0L, 40, 70), FrameTimes(longArrayOf(0, 40, 70)).shown())
        // The picture starts after the sound.
        assertEquals(listOf(400L, 440), FrameTimes(longArrayOf(400, 440)).shown())
        // A muxer that repeats a time: one picture there.
        assertEquals(listOf(0L, 40), FrameTimes(longArrayOf(0, 40, 40)).shown())
        assertEquals(emptyList<Long>(), FrameTimes(longArrayOf()).shown())
    }

    /** Cut without encoding: the frames before the cut are listed, and don't show. */
    @Test
    fun aCutVideosPicturesStartAtTheCut() {
        val onAFrame = FrameTimes(longArrayOf(-66, -33, 0, 33))
        assertEquals(listOf(0L, 33), onAFrame.shown())
        // The retriever's index counts them.
        assertEquals(33L, onAFrame.at(3, -1))
        assertEquals(1, onAFrame.nearest(-30, -1))

        // Between two frames: the one before the cut shows until the next.
        assertEquals(listOf(0L, 23, 56), FrameTimes(longArrayOf(-43, -10, 23, 56)).shown())
        assertEquals(listOf(0L), FrameTimes(longArrayOf(-43, -10)).shown())
    }

    /** A late picture that was cut: nothing shows before the picture starts (#450). */
    @Test
    fun aLateAndCutVideosPicturesStartWhereItsPictureDoes() {
        val times = FrameTimes(longArrayOf(4, 37, 70, 104))
        // On a frame.
        assertEquals(listOf(70L, 104), times.shown(fromUs = 70))
        // Between two frames: the one before the start shows until the next.
        assertEquals(listOf(50L, 70, 104), times.shown(fromUs = 50))
        // Only late: the first frame is where the picture starts.
        assertEquals(listOf(400L, 440), FrameTimes(longArrayOf(400, 440)).shown(fromUs = 400))
    }

    /** Half a frame at the canvas's rate is how early a frame may show: never a whole one. */
    @Test
    fun theCanvasRateFollowsTheShortestGap() {
        fun rate(vararg timesUs: Long) = ProxyGenerator.canvasRate(timesUs.toList())
        assertEquals(30, rate(0))
        assertEquals(30, rate(0, 1_000_000, 2_000_000))
        assertEquals(60, rate(0, 33_333, 50_000))
        assertEquals(241, rate(0, 4_166, 8_333))
        assertEquals(1_000, rate(0, 1, 33_333))
    }

    @Test
    fun aProxysShortSideIs720AtMost() {
        assertEquals(Size(1280, 720), ProxyGenerator.size(Size(3840, 2160)))
        assertEquals(Size(720, 1280), ProxyGenerator.size(Size(1080, 1920)))
        assertEquals(Size(320, 180), ProxyGenerator.size(Size(320, 180)))
        // Encoders take even sizes.
        assertEquals(Size(1366, 720), ProxyGenerator.size(Size(4096, 2160)))
    }
}
