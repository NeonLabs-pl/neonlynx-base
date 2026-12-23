package tech.idct.clipra.core.engine.media

import org.junit.Assert.assertEquals
import org.junit.Test

/** When the pictures of a video show (#436), cut without encoding or not. */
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
}
