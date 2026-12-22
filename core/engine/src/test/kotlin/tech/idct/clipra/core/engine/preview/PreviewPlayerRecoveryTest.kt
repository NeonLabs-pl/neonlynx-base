package tech.idct.clipra.core.engine.preview

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.render.CanvasClips
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A preview whose player fails comes back on a new player (#348): a CompositionPlayer that
 * failed never plays again, not even with a new composition. Robolectric has no GL, so every
 * composition with a video fails at once, which gives a real failing player without a fake:
 * each new player fails too, and the preview gives up after three of them.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PreviewPlayerRecoveryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = File(context.cacheDir, "preview-recovery")
    private lateinit var project: Project
    private lateinit var preview: PreviewPlayer

    /** Every player the preview built, in order. */
    private val built = mutableListOf<CompositionPlayer>()

    /** What each player was asked to do when it failed. */
    private val failures = mutableListOf<Failure>()
    private var ended = 0
    private var releasedInTest = false

    /**
     * The rule's clock, apart from the looper's: under load a first build in a new test JVM can
     * take many seconds, and the looper's clock would leave the rule's window meanwhile.
     */
    private var nowMs = 0L

    private data class Failure(
        val player: Int,
        val positionMs: Long,
        val playing: Boolean,
        val volume: Float,
        val surface: Any?,
        val surfaceSize: Any?,
    )

    @Before
    fun setUp() {
        ShadowLog.clear()
        root.mkdirs()
        val notAVideo = File(root, "clip.mp4").apply { writeText("not a video\n".repeat(64)) }
        val asset = MediaAsset(
            id = "m1",
            uri = notAVideo.toURI().toString(),
            kind = MediaKind.Video,
            durationUs = 8_000_000,
            width = 1280,
            height = 720,
        )
        project = Project(
            id = "p",
            name = "Recovery",
            media = listOf(asset),
            layers = listOf(
                Layer(
                    "L1",
                    clips = listOf(
                        Clip("a", ClipType.Video, 0, 8_000_000, MediaRef(asset.id, 0, 8_000_000)),
                    ),
                ),
            ),
        )
        // Made or failed before the first composition, so no canvas clip arrives later and
        // rebuilds the preview in the middle of a test (#227).
        runCatching { CanvasClips.make(context, project.format.frameRate.fps) }
        preview = PreviewPlayer(
            context,
            MediaCache(File(root, "cache")),
            null,
            newPlayer = {
                val index = built.size
                PreviewPlayer.compositionPlayer(context).also { player ->
                    built += player
                    player.addListener(failureRecorder(index, player))
                }
            },
            uptimeMs = { nowMs },
        )
        preview.onEnded = { ended++ }
    }

    @After
    fun tearDown() {
        if (!releasedInTest) preview.release()
        root.deleteRecursively()
    }

    private fun failureRecorder(index: Int, player: CompositionPlayer) = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            failures += Failure(
                player = index,
                positionMs = player.currentPosition,
                playing = player.playWhenReady,
                volume = player.volume,
                surface = player.mediaField("videoOutput"),
                surfaceSize = player.mediaField("videoOutputSize"),
            )
        }
    }

    /** Runs [action] in the first player's error callback, after the preview has heard it. */
    private fun afterThePreviewHearsTheFirstError(action: () -> Unit) {
        built.first().addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = action()
        })
    }

    @Test
    fun aFailureWhilePlayingBuildsThreeNewPlayersAtThePositionThenStops() {
        val surface = Surface(SurfaceTexture(0))
        preview.attach(surface, 360, 640)
        preview.setVolume(0.5f)

        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        assertEquals("Players built", 4, built.size)
        assertEquals("Ends", 1, ended)
        assertEquals((0..3).toList(), failures.map { it.player })
        failures.forEach { failure ->
            assertEquals("Position of $failure", 2_000L, failure.positionMs)
            assertTrue("Not playing: $failure", failure.playing)
            assertEquals("Volume of $failure", 0.5f, failure.volume)
            assertSame("Surface of $failure", surface, failure.surface)
            assertEquals("Surface size of $failure", Size(360, 640), failure.surfaceSize)
        }
        assertFalse("Still playing after the give-up", preview.isPlaying)
        assertEquals(2_000_000L, preview.positionUs)
        surface.release()
    }

    @Test
    fun eachFailureIsLoggedWithItsCodeAndCauseAndSoIsTheGiveUp() {
        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        val logs = ShadowLog.getLogsForTag("PreviewPlayer")
        val failed = logs.filter { it.msg.startsWith("The preview's player failed: ERROR_CODE_") }
        assertEquals("Failures logged: ${logs.map { it.msg }}", 4, failed.size)
        failed.forEach { log ->
            assertEquals(Log.WARN, log.type)
            assertTrue("No cause: ${log.msg}", log.throwable is PlaybackException)
        }
        assertEquals(1, logs.count { it.msg.startsWith("The preview gave up") })
    }

    @Test
    fun aFailureWhilePausedBuildsNewPlayersThatStayPaused() {
        preview.setProject(project, 1_500_000)
        runUntil("the preview gave up") { ended == 1 }
        settle()

        assertEquals("Players built", 4, built.size)
        assertEquals(List(4) { 1_500L }, failures.map { it.positionMs })
        assertEquals(List(4) { false }, failures.map { it.playing })
    }

    @Test
    fun anEditAfterTheGiveUpBuildsOneNewPlayerAndThreeMoreOnceTheWindowHasPassed() {
        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()
        assertEquals(4, built.size)

        // An edit is the user's own retry: a new player, but no new rebuilds within the window.
        preview.setProject(project, 2_500_000)
        runUntil("the edit's player failed") { ended == 2 }
        settle()
        assertEquals("Players built after an edit", 5, built.size)
        assertEquals(2_500L, failures.last().positionMs)

        nowMs += PreviewRetries.WINDOW_MS + 1
        preview.setProject(project, 3_000_000)
        runUntil("the preview gave up again") { ended == 3 }
        settle()
        assertEquals("Players built after an edit past the window", 9, built.size)
        assertEquals(List(4) { 3_000L }, failures.takeLast(4).map { it.positionMs })
    }

    @Test
    fun playAfterTheGiveUpBuildsOneNewPlayerAndFourOnceTheWindowHasPassed() {
        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        // Play is the user's own retry, as an edit is: one new player, right away.
        preview.play()
        runUntil("the new player failed too") { ended == 2 }
        settle()
        assertEquals("Players built after Play", 5, built.size)
        assertEquals(2_000L, failures[4].positionMs)
        assertTrue("Not playing: ${failures[4]}", failures[4].playing)
        assertFalse("Still playing after the second give-up", preview.isPlaying)

        preview.pause()
        nowMs += PreviewRetries.WINDOW_MS + 1
        preview.play()
        runUntil("the preview gave up a third time") { ended == 3 }
        settle()
        assertEquals("Players built after Play past the window", 9, built.size)
        val last4 = failures.takeLast(4)
        assertEquals(List(4) { 2_000L }, last4.map { it.positionMs })
        assertTrue("Not all playing: $last4", last4.all { it.playing })
    }

    @Test
    fun aScrubAfterTheGiveUpBuildsNothingAndPlayStartsWhereItWent() {
        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        preview.pause()
        preview.seekTo(3_000_000)
        settle()
        assertEquals("Players built after a scrub", 4, built.size)
        assertEquals(3_000_000L, preview.positionUs)

        preview.play()
        runUntil("the new player failed too") { ended == 2 }
        settle()
        assertEquals("Players built after Play", 5, built.size)
        assertEquals(3_000L, failures.last().positionMs)
    }

    @Test
    fun playAfterTheReleaseBuildsNothing() {
        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        preview.release()
        releasedInTest = true
        preview.play()
        settle()

        assertEquals("Players built", 4, built.size)
    }

    @Test
    fun aReleaseInsideTheFirstErrorBuildsNothingMore() {
        afterThePreviewHearsTheFirstError {
            preview.release()
            releasedInTest = true
        }

        preview.setProject(project, 1_000_000)
        preview.play()
        runUntil("the first player failed") { releasedInTest }
        settle()

        assertEquals("Players built", 1, built.size)
        assertEquals("Ends", 0, ended)
    }

    /**
     * An edit between an error and its posted recovery builds the new player itself; the
     * recovery then finds a player without an error and leaves the rule alone.
     */
    @Test
    fun anEditBeforeThePostedRecoveryLeavesThatRecoveryNothingToDo() {
        afterThePreviewHearsTheFirstError {
            // Ahead of the recovery the preview has just posted.
            Handler(Looper.getMainLooper()).postAtFrontOfQueue {
                preview.setProject(project, 2_500_000)
            }
        }

        preview.setProject(project, 2_000_000)
        preview.play()
        runUntil("the preview gave up") { ended == 1 }
        settle()

        // The first player, the edit's, and three new ones for the edit's failures.
        assertEquals("Players built", 5, built.size)
        assertEquals(listOf(2_000L) + List(4) { 2_500L }, failures.map { it.positionMs })
    }

    /**
     * A failed player whose release times out reports one more error, ERROR_CODE_TIMEOUT, to the
     * listeners it still has, right before it lets them go (Media3's `CompositionPlayer
     * .handleRelease`). That error is not the preview's: the replaced player has lost the
     * preview's listener by then, so nothing is logged or rebuilt for it.
     */
    @Test
    fun aReleaseThatTimesOutIsNotTakenForAnotherFailure() {
        val releaseTimedOut = CountDownLatch(1)
        val firstPlayersErrors = mutableListOf<Int>()
        val first = built.first()
        first.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                firstPlayersErrors += error.errorCode
                if (firstPlayersErrors.size > 1) {
                    releaseTimedOut.countDown()
                    return
                }
                // Holds the player's playback thread until its release has timed out. The
                // release's timeout runs on SystemClock, which Robolectric moves only when told
                // to, and the main thread is inside the release, so this thread moves it on.
                val thread = first.mediaField("playbackThread") as HandlerThread
                Handler(thread.looper).post {
                    val end = System.currentTimeMillis() + TIMEOUT_MS
                    while (!releaseTimedOut.await(20, TimeUnit.MILLISECONDS)) {
                        if (System.currentTimeMillis() > end) break
                        SystemClock.sleep(100)
                    }
                }
            }
        })

        try {
            preview.setProject(project, 2_000_000)
            preview.play()
            runUntil("the preview gave up") { ended == 1 }
            settle()
        } finally {
            releaseTimedOut.countDown()
        }

        // The test's own listener heard the release time out: the case this test is about.
        assertEquals(
            "Errors of the first player",
            PlaybackException.ERROR_CODE_TIMEOUT,
            firstPlayersErrors.getOrNull(1),
        )
        val logs = ShadowLog.getLogsForTag("PreviewPlayer").map { it.msg }
        assertTrue("Logged: $logs", logs.none { it.contains("ERROR_CODE_TIMEOUT") })
        val failed = logs.count { it.startsWith("The preview's player failed") }
        assertEquals("Failures logged: $logs", 4, failed)
        assertEquals("Players built", 4, built.size)
        assertEquals("Ends", 1, ended)
    }

    /**
     * Runs the main looper until [done], up to [TIMEOUT_MS] of real time: the players work on
     * threads of their own, and the first ones in a new test JVM load slowly on a busy machine.
     */
    private fun runUntil(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + TIMEOUT_MS
        while (!done()) {
            check(System.currentTimeMillis() < end) {
                "Timed out waiting until $what: ${built.size} players built, ended $ended times"
            }
            // A preview that never gives up would build players until the timeout.
            check(built.size <= MAX_PLAYERS) { "${built.size} players built waiting until $what" }
            step()
        }
    }

    /** A while longer, so a player built too many would show. */
    private fun settle() {
        val end = System.currentTimeMillis() + SETTLE_MS
        while (System.currentTimeMillis() < end) step()
    }

    private fun step() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        Thread.sleep(5)
    }

    /** Media3 keeps the surface it was given in private fields, with no getter. */
    private fun CompositionPlayer.mediaField(name: String): Any? =
        CompositionPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private companion object {
        const val TIMEOUT_MS = 90_000L
        const val SETTLE_MS = 500L
        const val MAX_PLAYERS = 20
    }
}
