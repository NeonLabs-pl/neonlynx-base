package tech.idct.clipra.feature.captions

import androidx.work.ListenableWorker
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.idct.clipra.core.data.project.ProjectSession
import tech.idct.clipra.core.model.CaptionOptions
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Transcript
import tech.idct.clipra.core.model.Word
import tech.idct.clipra.core.model.edit.CreateCaptions
import tech.idct.clipra.core.model.edit.SetLayerLocked

/**
 * `TranscriptionWorker.store` (#414): a refused edit (the caption layer locked) fails the work
 * and leaves the project unchanged, instead of reporting success for a transcript never stored.
 */
class TranscriptionWorkerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun w(text: String, start: Double, end: Double) =
        Word(text, (start * 1e6).toLong(), (end * 1e6).toLong())

    private val source = Clip(
        id = "src",
        type = ClipType.Video,
        startUs = 0,
        durationUs = 5_000_000,
        source = MediaRef("m", 0, 5_000_000),
    )

    /** A project whose captions (from an earlier `CreateCaptions`) are made from [source]. */
    private val captioned = CreateCaptions(listOf("src")).apply(
        Project(
            id = "p",
            name = "p",
            layers = listOf(Layer("L1", clips = listOf(source))),
            transcripts = listOf(
                Transcript(
                    "src",
                    "en",
                    listOf(w("We", 0.0, 0.3), w("made", 0.3, 0.6), w("it.", 0.6, 1.0)),
                ),
            ),
        ),
    )

    private fun session(project: Project) = ProjectSession(project, scope, save = {})

    @Test
    fun aLockedCaptionLayerFailsTheWorkAndChangesNothing() {
        val layerId = captioned.layers.last().id
        val locked = SetLayerLocked(layerId, true).apply(captioned)
        val session = session(locked)
        val next = listOf(Transcript("src", "en", listOf(w("We", 0.0, 0.3), w("said", 0.3, 0.7))))

        val result = TranscriptionWorker.store(session, next, listOf("src"), CaptionOptions())

        assertEquals(ListenableWorker.Result.failure(), result)
        assertEquals(locked, session.project)
    }

    @Test
    fun anUnlockedCaptionLayerStoresTheTranscriptAndReplacesTheCaptions() {
        val session = session(captioned)
        val oldCaptionIds = captioned.layers.last().clips.map { it.id }.toSet()
        val next = listOf(
            Transcript(
                "src",
                "en",
                listOf(w("We", 0.0, 0.3), w("said", 0.3, 0.6), w("hi.", 0.6, 0.9)),
            ),
        )
        val options = CaptionOptions(removeFillers = true)

        val result = TranscriptionWorker.store(session, next, listOf("src"), options)

        assertEquals(
            ListenableWorker.Result.success(workDataOf(TranscriptionWorker.KEY_WORDS to 3)),
            result,
        )
        assertEquals(next, session.project.transcripts)
        assertEquals(options, session.project.captionOptions)
        val newCaptionIds = session.project.layers.last().clips.map { it.id }.toSet()
        assertTrue(oldCaptionIds.intersect(newCaptionIds).isEmpty())
    }
}
