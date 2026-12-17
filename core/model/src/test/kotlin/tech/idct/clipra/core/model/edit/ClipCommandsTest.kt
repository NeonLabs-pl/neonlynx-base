package tech.idct.clipra.core.model.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tech.idct.clipra.core.model.Animation
import tech.idct.clipra.core.model.CaptionSpec
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.FrameRate
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.LinkGroup
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Speed
import tech.idct.clipra.core.model.Srt
import tech.idct.clipra.core.model.Stabilization
import tech.idct.clipra.core.model.TextCuts
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.core.model.TokenKind
import tech.idct.clipra.core.model.Transcript
import tech.idct.clipra.core.model.Word
import kotlin.math.roundToLong

class ClipCommandsTest {
    private val sec = 1_000_000L

    private fun ids(vararg values: String): () -> String {
        val queue = ArrayDeque(values.toList())
        return { queue.removeFirst() }
    }

    private fun video(id: String, start: Long, duration: Long, inPoint: Long = 0) = Clip(
        id = id,
        type = ClipType.Video,
        startUs = start,
        durationUs = duration,
        source = MediaRef("sunset", inPointUs = inPoint, outPointUs = inPoint + duration),
    )

    // L1: sunset (0-4 s, media 1-5 s) then tram (4-6 s). L2: a caption linked to sunset.
    // L3: music.
    private val project = Project(
        id = "p",
        name = "Lisbon weekend",
        media = listOf(
            MediaAsset("sunset", "content://1", MediaKind.Video, durationUs = 10 * sec),
            MediaAsset("tram", "content://2", MediaKind.Video, durationUs = 3 * sec),
            MediaAsset("stamp", "content://3", MediaKind.Photo),
        ),
        layers = listOf(
            Layer(
                "L1",
                clips = listOf(
                    video("sunset", 0, 4 * sec, inPoint = 1 * sec),
                    video("tram", 4 * sec, 2 * sec).copy(source = MediaRef("tram", 0, 2 * sec)),
                ),
            ),
            Layer(
                "L2",
                clips = listOf(
                    Clip(
                        "cap",
                        ClipType.Caption,
                        startUs = 1 * sec,
                        durationUs = 2 * sec,
                        text = TextSpec("We made it"),
                    ),
                ),
            ),
            Layer("L3"),
        ),
        links = listOf(LinkGroup("g1", listOf("sunset", "cap"))),
    )

    /** [text] said from [fromS] to [toS] seconds after its caption's start. */
    private fun word(text: String, fromS: Double, toS: Double) =
        Word(text, (fromS * sec).roundToLong(), (toS * sec).roundToLong())

    private fun caption(id: String, startS: Double, endS: Double, vararg words: Word) = Clip(
        id = id,
        type = ClipType.Caption,
        startUs = (startS * sec).roundToLong(),
        durationUs = ((endS - startS) * sec).roundToLong(),
        caption = CaptionSpec(words.toList()),
    )

    // L1: talk (10-20 s, media 0-10 s), then tram (20-22 s). L2: talk's Auto captions, one link
    // group: c0 (10-11.5 s), c1 (11.5-13 s; "it" at 12.7 s, shown until 13 s), c2 (13-15 s).
    private val captioned = Project(
        id = "c",
        name = "Interview",
        media = listOf(
            MediaAsset("talk", "content://4", MediaKind.Video, durationUs = 30 * sec),
            MediaAsset("tram", "content://2", MediaKind.Video, durationUs = 3 * sec),
        ),
        layers = listOf(
            Layer(
                "L1",
                clips = listOf(
                    video("talk", 10 * sec, 10 * sec).copy(source = MediaRef("talk", 0, 10 * sec)),
                    video("tram", 20 * sec, 2 * sec).copy(source = MediaRef("tram", 0, 2 * sec)),
                ),
            ),
            Layer(
                "L2",
                clips = listOf(
                    caption("c0", 10.0, 11.5, word("Hi", 0.0, 0.5)),
                    caption(
                        "c1",
                        11.5,
                        13.0,
                        word("We", 0.0, 0.4),
                        word("made", 0.4, 0.8),
                        word("it", 1.2, 1.4),
                    ),
                    caption("c2", 13.0, 15.0, word("Finally", 0.0, 0.9), word("here", 0.9, 1.6)),
                ),
            ),
        ),
        links = listOf(LinkGroup("g1", listOf("talk", "c0", "c1", "c2"))),
    )

    /** Applies through the history and checks that undo and redo give back both projects. */
    private fun applyAndCheckInverse(command: EditCommand, on: Project = project): Project {
        val history = EditHistory(on)
        val edited = history.apply(command)
        assertTrue(history.canUndo)
        assertEquals(on, history.undo())
        assertTrue(history.canRedo)
        assertEquals(edited, history.redo())
        return edited
    }

    private fun Project.clip(id: String) = findClip(id)!!.second

    private fun Project.layerOf(id: String) = findClip(id)!!.first.id

    @Test
    fun splitAtThePlayheadCutsTheSourceAndTheLinkedCaption() {
        val edited =
            applyAndCheckInverse(
                SplitClip("sunset", atUs = 2 * sec, newId = ids("sunset-2", "cap-2", "g2")),
            )

        assertEquals(2 * sec, edited.clip("sunset").durationUs)
        assertEquals(MediaRef("sunset", 1 * sec, 3 * sec), edited.clip("sunset").source)
        assertEquals(2 * sec, edited.clip("sunset-2").startUs)
        assertEquals(MediaRef("sunset", 3 * sec, 5 * sec), edited.clip("sunset-2").source)
        // The caption is cut with its source, and the right halves are linked to each other.
        assertEquals(1 * sec, edited.clip("cap").durationUs)
        assertEquals(2 * sec, edited.clip("cap-2").startUs)
        assertEquals(setOf("cap-2"), edited.linkedPartners("sunset-2"))
        assertEquals(setOf("cap"), edited.linkedPartners("sunset"))
    }

    @Test
    fun splitsTooCloseToAnEdgeAreRefused() {
        assertThrows(EditRejected::class.java) { SplitClip("sunset", atUs = 10_000).apply(project) }
    }

    /**
     * Each linked caption goes with the part it plays in (#293): one before the cut stays with
     * the left part, one after it goes with the right part, and one across it is cut too.
     */
    @Test
    fun splitHandsEachLinkedCaptionToThePartItPlaysIn() {
        val edited = applyAndCheckInverse(
            SplitClip("talk", atUs = 12_500_000, newId = ids("talk-2", "c1-2", "g2")),
            on = captioned,
        )

        assertEquals(setOf("c0", "c1"), edited.linkedPartners("talk"))
        assertEquals(setOf("c1-2", "c2"), edited.linkedPartners("talk-2"))
        // c1 is cut at 12.5 s: "it" (12.7 s) goes right, 0.2 s into its part.
        assertEquals(listOf("We", "made"), edited.clip("c1").caption!!.words.map { it.text })
        assertEquals(listOf(word("it", 0.2, 0.4)), edited.clip("c1-2").caption!!.words)
        assertEquals(13 * sec, edited.clip("c2").startUs)
        // So the caption after the cut moves with the right part, and the one before stays.
        val moved = MoveClip("talk-2", startUs = 30 * sec).apply(edited)
        assertEquals(30_500_000L, moved.clip("c2").startUs)
        assertEquals(10 * sec, moved.clip("c0").startUs)
    }

    /** A caption part a split leaves without words goes (#293): here c1's 0.05 s after "it". */
    @Test
    fun aCaptionPartLeftWithoutWordsGoes() {
        val edited = applyAndCheckInverse(
            SplitClip("talk", atUs = 12_950_000, newId = ids("talk-2", "c1-2", "g2")),
            on = captioned,
        )

        assertEquals(null, edited.findClip("c1-2"))
        assertEquals(listOf("We", "made", "it"), edited.clip("c1").caption!!.words.map { it.text })
        assertEquals(12_950_000L, edited.clip("c1").endUs)
        assertEquals(setOf("c2"), edited.linkedPartners("talk-2"))
    }

    /**
     * A linked clip that the cut misses by less than [MIN_CLIP_US] isn't cut: it goes with the
     * part it mostly plays in (#293).
     */
    @Test
    fun aPartnerTheCutBarelyMissesGoesWithThePartItMostlyPlaysIn() {
        val edited = SplitClip("talk", atUs = 13_020_000, newId = ids("talk-2", "g2"))
            .apply(captioned)

        assertEquals(setOf("c0", "c1"), edited.linkedPartners("talk"))
        assertEquals(setOf("c2"), edited.linkedPartners("talk-2"))
        assertEquals(13 * sec, edited.clip("c2").startUs)
        assertEquals(2 * sec, edited.clip("c2").durationUs)
    }

    @Test
    fun aClipCanBeSplitOnlyAFrameInsideIt() {
        val talk = captioned.clip("talk")
        assertTrue(talk.canSplitAt(12_500_000))
        assertTrue(talk.canSplitAt(10 * sec + MIN_CLIP_US))
        assertTrue(talk.canSplitAt(20 * sec - MIN_CLIP_US))
        assertFalse(talk.canSplitAt(10 * sec + MIN_CLIP_US - 1))
        assertFalse(talk.canSplitAt(20 * sec - MIN_CLIP_US + 1))
        assertFalse(talk.canSplitAt(5 * sec))
        assertFalse(talk.canSplitAt(21 * sec))
    }

    /** The default frame rate's frame lands exactly on the first place Split works (#342). */
    @Test
    fun aFrameAtThirtyFpsLandsWhereSplitWorks() {
        val talk = captioned.clip("talk")
        val frameUs = FrameRate.Fps30.frameUs
        assertTrue(talk.canSplitAt(talk.startUs + frameUs))
        assertTrue(talk.canSplitAt(talk.endUs - frameUs))
    }

    /**
     * Cut left with ripple (#293): the part before 12.5 s goes with c0 and c1's first part; what
     * is left, its captions and the rest of L1 move 2.5 s earlier.
     */
    @Test
    fun cutLeftRemovesThePartBeforeAndClosesTheGap() {
        val edited = applyAndCheckInverse(
            CutClip("talk", 12_500_000, Edge.Start, newId = ids("talk-2", "c1-2", "g2")),
            on = captioned,
        )

        assertEquals(null, edited.findClip("talk"))
        assertEquals(null, edited.findClip("c0"))
        assertEquals(null, edited.findClip("c1"))
        val kept = edited.clip("talk-2")
        assertEquals(10 * sec, kept.startUs)
        assertEquals(7_500_000L, kept.durationUs)
        assertEquals(MediaRef("talk", 2_500_000, 10 * sec), kept.source)
        // "it" plays at the same moment of the video as before, so does c2.
        assertEquals(10 * sec, edited.clip("c1-2").startUs)
        assertEquals(listOf("it"), edited.clip("c1-2").caption!!.words.map { it.text })
        assertEquals(10_500_000L, edited.clip("c2").startUs)
        assertEquals(setOf("c1-2", "c2"), edited.linkedPartners("talk-2"))
        assertEquals(17_500_000L, edited.clip("tram").startUs)
    }

    @Test
    fun cutLeftWithoutRippleLeavesTheRestWhereItIs() {
        val edited = applyAndCheckInverse(
            CutClip(
                "talk",
                12_500_000,
                Edge.Start,
                ripple = false,
                newId = ids("talk-2", "c1-2", "g2"),
            ),
            on = captioned,
        )

        assertEquals(null, edited.findClip("talk"))
        assertEquals(null, edited.findClip("c0"))
        assertEquals(null, edited.findClip("c1"))
        assertEquals(12_500_000L, edited.clip("talk-2").startUs)
        assertEquals(12_500_000L, edited.clip("c1-2").startUs)
        assertEquals(13 * sec, edited.clip("c2").startUs)
        assertEquals(setOf("c1-2", "c2"), edited.linkedPartners("talk-2"))
        assertEquals(20 * sec, edited.clip("tram").startUs)
    }

    /**
     * Cut right with ripple (#293): the part after 12.5 s goes with c1's second part and c2; the
     * clip keeps its id and its first captions, and tram closes the gap.
     */
    @Test
    fun cutRightRemovesThePartAfterAndClosesTheGap() {
        val edited = applyAndCheckInverse(
            CutClip("talk", 12_500_000, Edge.End, newId = ids("talk-2", "c1-2", "g2")),
            on = captioned,
        )

        assertEquals(null, edited.findClip("talk-2"))
        assertEquals(null, edited.findClip("c1-2"))
        assertEquals(null, edited.findClip("c2"))
        val kept = edited.clip("talk")
        assertEquals(10 * sec, kept.startUs)
        assertEquals(2_500_000L, kept.durationUs)
        assertEquals(setOf("c0", "c1"), edited.linkedPartners("talk"))
        assertEquals(listOf("We", "made"), edited.clip("c1").caption!!.words.map { it.text })
        assertEquals(12_500_000L, edited.clip("tram").startUs)
    }

    @Test
    fun cutRightWithoutRippleLeavesTheGap() {
        val edited = applyAndCheckInverse(
            CutClip(
                "talk",
                12_500_000,
                Edge.End,
                ripple = false,
                newId = ids("talk-2", "c1-2", "g2"),
            ),
            on = captioned,
        )

        assertEquals(null, edited.findClip("talk-2"))
        assertEquals(null, edited.findClip("c2"))
        assertEquals(12_500_000L, edited.clip("talk").endUs)
        assertEquals(setOf("c0", "c1"), edited.linkedPartners("talk"))
        assertEquals(20 * sec, edited.clip("tram").startUs)
    }

    /** The cuts follow Split's rule, and a locked layer refuses them as it does Split. */
    @Test
    fun cutsAreRefusedWhereSplitIs() {
        for (edge in Edge.entries) {
            assertThrows(EditRejected::class.java) {
                CutClip("talk", 10 * sec + MIN_CLIP_US - 1, edge).apply(captioned)
            }
            val locked = SetLayerLocked("L2", true).apply(captioned)
            val refused = assertThrows(EditRejected::class.java) {
                CutClip("talk", 12_500_000, edge).apply(locked)
            }
            assertEquals(EditRejected.Reason.LayerLocked, refused.reason)
        }
    }

    @Test
    fun movingAClipMovesItsLinkedCaption() {
        val edited = applyAndCheckInverse(MoveClip("sunset", startUs = 7 * sec))
        assertEquals(7 * sec, edited.clip("sunset").startUs)
        assertEquals(8 * sec, edited.clip("cap").startUs)
        assertEquals("L2", edited.layerOf("cap"))
    }

    @Test
    fun rippleDeleteClosesTheGapAndTakesTheLinkedCaption() {
        val edited = applyAndCheckInverse(DeleteClip("sunset"))
        assertEquals(null, edited.findClip("sunset"))
        assertEquals(null, edited.findClip("cap"))
        assertEquals(0L, edited.clip("tram").startUs)
        assertTrue(edited.links.isEmpty())
    }

    @Test
    fun deleteWithoutRippleLeavesTheGap() {
        val edited = applyAndCheckInverse(DeleteClip("tram", ripple = false))
        assertEquals(null, edited.findClip("tram"))
        assertEquals(4 * sec, edited.clip("sunset").durationUs)
    }

    @Test
    fun duplicateGoesAfterTheClipOrOnANewLayer() {
        val afterTram = applyAndCheckInverse(DuplicateClip("tram", newId = ids("tram-copy")))
        assertEquals(6 * sec, afterTram.clip("tram-copy").startUs)
        assertEquals("L1", afterTram.layerOf("tram-copy"))

        // Right after sunset is tram, so the copy goes on a new top layer at the same time.
        val onTop = applyAndCheckInverse(DuplicateClip("sunset", newId = ids("sunset-copy", "L4")))
        assertEquals("L4", onTop.layerOf("sunset-copy"))
        assertEquals(0L, onTop.clip("sunset-copy").startUs)
    }

    @Test
    fun trimTakesAndGivesBackMedia() {
        val start = applyAndCheckInverse(TrimClip("sunset", Edge.Start, toUs = 1 * sec))
        assertEquals(1 * sec, start.clip("sunset").startUs)
        assertEquals(MediaRef("sunset", 2 * sec, 5 * sec), start.clip("sunset").source)

        val end = applyAndCheckInverse(TrimClip("tram", Edge.End, toUs = 5 * sec))
        assertEquals(1 * sec, end.clip("tram").durationUs)

        // Past the media, or into the neighbour: refused.
        assertThrows(EditRejected::class.java) {
            TrimClip("tram", Edge.End, toUs = 8 * sec).apply(project)
        }
        assertThrows(EditRejected::class.java) {
            TrimClip("sunset", Edge.End, toUs = 5 * sec).apply(project)
        }
    }

    /** A start trim drops words no longer in the clip and keeps the rest on its speech (#412). */
    @Test
    fun trimmingACaptionsStartDropsTheWordsNoLongerInItAndKeepsTheRestOnTheirSpeech() {
        val edited =
            applyAndCheckInverse(TrimClip("c1", Edge.Start, toUs = 12 * sec), on = captioned)

        assertEquals(12 * sec, edited.clip("c1").startUs)
        assertEquals(listOf(word("it", 0.7, 0.9)), edited.clip("c1").caption!!.words)
    }

    /** An end trim drops the words after the new end and keeps the rest on their speech (#412). */
    @Test
    fun trimmingACaptionsEndDropsTheWordsNoLongerInIt() {
        val edited = applyAndCheckInverse(TrimClip("c1", Edge.End, toUs = 12 * sec), on = captioned)

        assertEquals(
            listOf(word("We", 0.0, 0.4), word("made", 0.4, 0.8)),
            edited.clip("c1").caption!!.words,
        )
    }

    /** Pulling a caption's start out earlier keeps its words on their speech too (#412). */
    @Test
    fun pullingACaptionsStartOutKeepsTheWordsOnTheirSpeech() {
        val edited =
            applyAndCheckInverse(
                TrimClip("c0", Edge.Start, toUs = (9.5 * sec).roundToLong()),
                on = captioned,
            )

        assertEquals(listOf(word("Hi", 0.5, 1.0)), edited.clip("c0").caption!!.words)
    }

    /** A trim that would take a caption's last word is refused, as a too-short trim is (#412). */
    @Test
    fun trimmingPastACaptionsLastWordIsRefused() {
        val rejected = assertThrows(EditRejected::class.java) {
            TrimClip("c2", Edge.Start, toUs = 14 * sec).apply(captioned)
        }
        assertEquals(EditRejected.Reason.OutOfRange, rejected.reason)
    }

    /** The .srt cue for a trimmed caption follows its new words (#412). */
    @Test
    fun trimmingACaptionsStartFixesItsSrtCue() {
        val edited = TrimClip("c1", Edge.Start, toUs = 12 * sec).apply(captioned)

        assertEquals(Srt.Cue(12 * sec, 13 * sec, "it"), Srt.cues(edited)[1])
    }

    /** A word that starts exactly on the new edge stays on one side only, never both (#412). */
    @Test
    fun aWordRightOnTheNewEdgeGoesWithOneSideOnly() {
        val atWordStart = (12.7 * sec).roundToLong()

        val fromStart = TrimClip("c1", Edge.Start, toUs = atWordStart).apply(captioned)
        assertEquals(listOf(word("it", 0.0, 0.2)), fromStart.clip("c1").caption!!.words)

        val fromEnd = TrimClip("c1", Edge.End, toUs = atWordStart).apply(captioned)
        assertEquals(
            listOf(word("We", 0.0, 0.4), word("made", 0.4, 0.8)),
            fromEnd.clip("c1").caption!!.words,
        )
    }

    /** A wordless caption trims as before, and a clip with no caption is untouched (#412). */
    @Test
    fun trimLeavesAWordlessCaptionAndAPlainClipAsTheyWere() {
        val withExtras = captioned.copy(
            layers = captioned.layers.map {
                if (it.id == "L2") it.copy(clips = it.clips + caption("w", 16.0, 17.0)) else it
            } + Layer(
                "L3",
                clips = listOf(Clip("title", ClipType.Text, 0, 3 * sec, text = TextSpec("Title"))),
            ),
        )

        val trimmedCaption = applyAndCheckInverse(
            TrimClip("w", Edge.Start, toUs = (16.5 * sec).roundToLong()),
            on = withExtras,
        )
        assertEquals((16.5 * sec).roundToLong(), trimmedCaption.clip("w").startUs)
        assertEquals((0.5 * sec).roundToLong(), trimmedCaption.clip("w").durationUs)
        assertEquals(emptyList<Word>(), trimmedCaption.clip("w").caption!!.words)

        val trimmedText = applyAndCheckInverse(
            TrimClip("title", Edge.Start, toUs = 1 * sec),
            on = withExtras,
        )
        assertEquals(1 * sec, trimmedText.clip("title").startUs)
        assertEquals(2 * sec, trimmedText.clip("title").durationUs)
        assertEquals(TextSpec("Title"), trimmedText.clip("title").text)
    }

    @Test
    fun freezeFrameHoldsAFrameAndPushesTheRest() {
        val edited = applyAndCheckInverse(
            FreezeFrame(
                "sunset",
                atUs = 2 * sec,
                durationUs = 1 * sec,
                newId = ids("sunset-2", "cap-2", "g2", "still"),
            ),
        )
        val still = edited.clip("still")
        assertEquals(2 * sec, still.startUs)
        assertEquals(0.0, still.speed.rate, 0.0)
        assertEquals(MediaRef("sunset", 3 * sec, 3 * sec), still.source)
        assertEquals(3 * sec, edited.clip("sunset-2").startUs)
        assertEquals(5 * sec, edited.clip("tram").startUs)
        // The caption across the point is cut, and its right part waits with the clip's (#306).
        assertEquals(3 * sec, edited.clip("cap-2").startUs)
        assertEquals(setOf("cap-2"), edited.linkedPartners("sunset-2"))
    }

    /** Freezes talk's frame at 12.5 s, between "made" and "it", for 1 s. */
    private fun freezeTalk() = FreezeFrame(
        "talk",
        atUs = 12_500_000,
        durationUs = 1 * sec,
        newId = ids("talk-2", "c1-2", "g2", "still"),
    )

    @Test
    fun freezeFrameCutsTheCaptionsAndKeepsTheLaterOnesOnTheirWords() {
        val edited = applyAndCheckInverse(freezeTalk(), on = captioned)
        assertEquals(setOf("c0", "c1"), edited.linkedPartners("talk"))
        assertEquals(setOf("c1-2", "c2"), edited.linkedPartners("talk-2"))
        // "it" is heard 1 s later, and so is its caption.
        assertEquals(listOf("We", "made"), edited.clip("c1").caption!!.words.map { it.text })
        assertEquals(12_500_000L, edited.clip("c1").endUs)
        assertEquals(listOf(word("it", 0.2, 0.4)), edited.clip("c1-2").caption!!.words)
        assertEquals(13_500_000L, edited.clip("c1-2").startUs)
        assertEquals(14 * sec, edited.clip("c2").startUs)
        assertEquals(21 * sec, edited.clip("tram").startUs)
    }

    @Test
    fun freezeFrameKeepsTheRightPartsWordsForEditByText() {
        // In media time: talk plays its media from 0 s at 10 s.
        val words = listOf(
            word("Hi", 0.0, 0.5),
            word("We", 1.5, 1.9),
            word("made", 1.9, 2.3),
            word("it", 2.7, 2.9),
            word("Finally", 3.0, 3.9),
            word("here", 3.9, 4.6),
        )
        val transcribed = captioned.copy(transcripts = listOf(Transcript("talk", "en", words)))
        val edited = applyAndCheckInverse(freezeTalk(), on = transcribed)
        assertEquals(listOf("talk", "talk-2"), edited.transcripts.map { it.clipId })
        assertEquals(
            edited.transcripts.first { it.clipId == "talk" }.words,
            edited.transcripts.first { it.clipId == "talk-2" }.words,
        )
        val right = TextCuts.sources(edited).first { it.clip.id == "talk-2" }.tokens
            .filter { it.kind == TokenKind.Word }
        assertEquals(listOf("it", "Finally", "here"), right.map { it.text })
        assertEquals(listOf(13_700_000L, 14 * sec, 14_900_000L), right.map { it.startUs })
    }

    @Test
    fun freezeFrameKeepsTheWayInOnTheLeftAndTheWayOutOnTheRight() {
        fun animated(animation: Animation) = captioned.copy(
            layers = captioned.layers.map { layer ->
                layer.copy(
                    clips = layer.clips.map {
                        if (it.id == "talk") it.copy(animation = animation) else it
                    },
                )
            },
        )
        val edited = applyAndCheckInverse(
            freezeTalk(),
            on = animated(Animation(enter = "fade", exit = "fade", loop = "ken_burns")),
        )
        assertEquals(Animation(enter = "fade", loop = "ken_burns"), edited.clip("talk").animation)
        assertEquals(Animation(exit = "fade", loop = "ken_burns"), edited.clip("talk-2").animation)
        // The still neither comes in nor goes out, but keeps moving as both parts do.
        assertEquals(Animation(loop = "ken_burns"), edited.clip("still").animation)

        val noLoop = freezeTalk().apply(animated(Animation(enter = "fade", exit = "zoom_out")))
        assertNull(noLoop.clip("still").animation)

        // The lengths of In and Out (#332) go with them; only a loop keeps the still's animation,
        // so this is where a still that kept them would show.
        val lengths = applyAndCheckInverse(
            freezeTalk(),
            on = animated(
                Animation(
                    enter = "fade",
                    exit = "zoom_out",
                    loop = "ken_burns",
                    enterUs = 400_000,
                    exitUs = 300_000,
                ),
            ),
        )
        assertEquals(
            Animation(enter = "fade", loop = "ken_burns", enterUs = 400_000),
            lengths.clip("talk").animation,
        )
        assertEquals(
            Animation(exit = "zoom_out", loop = "ken_burns", exitUs = 300_000),
            lengths.clip("talk-2").animation,
        )
        assertEquals(Animation(loop = "ken_burns"), lengths.clip("still").animation)
    }

    @Test
    fun freezeFrameIsRefusedWhereSplitIs() {
        // At the clip's edges the still would run into the clip itself.
        for (at in listOf(0L, 10_000L, 4 * sec - 10_000L)) {
            val refused = assertThrows(EditRejected::class.java) {
                FreezeFrame("sunset", atUs = at, durationUs = 1 * sec).apply(project)
            }
            assertEquals(EditRejected.Reason.OutOfRange, refused.reason)
        }
    }

    @Test
    fun freezeFrameIsRefusedWhenItsCaptionsAreLocked() {
        val locked = SetLayerLocked("L2", true).apply(captioned)
        val refused = assertThrows(EditRejected::class.java) { freezeTalk().apply(locked) }
        assertEquals(EditRejected.Reason.LayerLocked, refused.reason)
    }

    /** [project] with sunset changed by [change]. */
    private fun sunsetAs(change: (Clip) -> Clip) = project.copy(
        layers = project.layers.map { layer ->
            layer.copy(clips = layer.clips.map { if (it.id == "sunset") change(it) else it })
        },
    )

    /** Freezes sunset's frame at 2 s for 1 s; the still is "still". */
    private fun freezeSunset() = FreezeFrame(
        "sunset",
        atUs = 2 * sec,
        durationUs = 1 * sec,
        newId = ids("sunset-2", "cap-2", "g2", "still"),
    )

    @Test
    fun freezeFrameStabilizesTheStillOverTheLeftPart() {
        // Sunset plays media 1-5 s, so the left part plays 1-3 s, or 3-5 s reversed (#318).
        val parts = listOf(
            false to MediaRef("sunset", 1 * sec, 3 * sec),
            true to MediaRef("sunset", 3 * sec, 5 * sec),
        )
        for ((reverse, part) in parts) {
            val stabilized = sunsetAs {
                it.copy(stabilize = Stabilization(50), speed = Speed(reverse = reverse))
            }
            val edited = applyAndCheckInverse(freezeSunset(), on = stabilized)
            val still = edited.clip("still")
            assertEquals(part, edited.clip("sunset").source)
            assertEquals(part, still.frozenFrom)
            assertEquals(Stabilization(50), still.stabilize)
            // The right part is no still.
            assertNull(edited.clip("sunset-2").frozenFrom)
        }
    }

    @Test
    fun freezeFrameKeepsThePartForAClipWithoutStabilize() {
        // So that turning Stabilize on for the still later steadies it as the left part.
        for (reverse in listOf(false, true)) {
            val edited = applyAndCheckInverse(
                freezeSunset(),
                on = sunsetAs { it.copy(speed = Speed(reverse = reverse)) },
            )
            val still = edited.clip("still")
            assertEquals(edited.clip("sunset").source, still.frozenFrom)
            assertNull(still.stabilize)
        }
    }

    @Test
    fun freezingAStillAgainKeepsTheFirstPart() {
        val once = freezeSunset().apply(sunsetAs { it.copy(stabilize = Stabilization(50)) })
        // The still is at 2-3 s; its own part is the single moment at 3 s.
        val twice = applyAndCheckInverse(
            FreezeFrame(
                "still",
                atUs = 2_500_000,
                durationUs = 1 * sec,
                newId = ids("still-2", "still-3"),
            ),
            on = once,
        )
        for (id in listOf("still", "still-2", "still-3")) {
            assertEquals(id, MediaRef("sunset", 1 * sec, 3 * sec), twice.clip(id).frozenFrom)
        }
    }

    @Test
    fun replacingAStillsMediaMakesItNoStill() {
        val frozen = freezeSunset().apply(sunsetAs { it.copy(stabilize = Stabilization(50)) })
        // The same media: the clip now plays it from its start, so the old part is gone.
        val replaced = applyAndCheckInverse(ReplaceMedia("still", "sunset"), on = frozen)
        val clip = replaced.clip("still")
        assertEquals(MediaRef("sunset", 0, 1 * sec), clip.source)
        assertEquals(Speed(), clip.speed)
        assertNull(clip.frozenFrom)
    }

    @Test
    fun extractAudioDetachesALinkedSoundClip() {
        val edited = applyAndCheckInverse(ExtractAudio("tram", newId = ids("tram-audio", "g2")))
        val audio = edited.clip("tram-audio")
        assertEquals(ClipType.Audio, audio.type)
        assertEquals(4 * sec, audio.startUs)
        // L2 is free at 4-6 s, so the sound goes there.
        assertEquals("L2", edited.layerOf("tram-audio"))
        assertEquals(0f, edited.clip("tram").audio.volume)
        assertEquals(setOf("tram-audio"), edited.linkedPartners("tram"))
    }

    @Test
    fun replaceMediaKeepsThePlaceAndFitsTheLength() {
        val edited = applyAndCheckInverse(ReplaceMedia("sunset", "tram"))
        val clip = edited.clip("sunset")
        assertEquals(0L, clip.startUs)
        assertEquals(3 * sec, clip.durationUs)
        assertEquals(MediaRef("tram", 0, 3 * sec), clip.source)

        val photo = applyAndCheckInverse(ReplaceMedia("sunset", "stamp"))
        assertEquals(ClipType.Photo, photo.clip("sunset").type)
        assertEquals(4 * sec, photo.clip("sunset").durationUs)
    }

    @Test
    fun aRejectedEditChangesNothingAndIsNotRecorded() {
        val history = EditHistory(SetLayerLocked("L1", true).apply(project))
        assertThrows(EditRejected::class.java) { history.apply(DeleteClip("tram")) }
        assertFalse(history.canUndo)
    }

    @Test
    fun undoAndRedoWalkTheWholeSession() {
        val history = EditHistory(project)
        history.apply(MoveClip("tram", startUs = 6 * sec))
        history.apply(SplitClip("sunset", atUs = 2 * sec, newId = ids("s2", "c2", "g2")))
        history.apply(AddLayer("L4"))
        repeat(3) { history.undo() }
        assertEquals(project, history.project)
        assertFalse(history.canUndo)
        repeat(3) { history.redo() }
        assertEquals(4, history.project.layers.size)
        assertFalse(history.canRedo)
        // A new edit after undo drops the redo steps.
        history.undo()
        history.apply(SetLayerMuted("L1", true))
        assertFalse(history.canRedo)
    }
}
