package tech.idct.clipra.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Auto-reframe (#53): the crop path, the formats offered, and titles kept inside. */
class ReframeTest {
    private val sec = 1_000_000L
    private val hd = Size(1920, 1080)
    private val tall = Size(1080, 1920)

    private val video = MediaAsset(
        "tram",
        "content://tram",
        MediaKind.Video,
        durationUs = 10 * sec,
        width = 1920,
        height = 1080,
        hasAudio = true,
    )

    private val photo = MediaAsset(
        "photo",
        "content://photo",
        MediaKind.Photo,
        width = 1920,
        height = 1080,
    )

    private fun samples(vararg points: Point?) =
        points.mapIndexed { i, p -> i * Reframe.SAMPLE_US to p }

    /** A steady pan from x 0.3 to x 0.7 over 4 s: the leash never has to hold it back. */
    private val moving = (0..40).map { it * Reframe.SAMPLE_US to Point(0.3f + it * 0.01f, 0.5f) }

    /** 41 samples: [from] for the first half, [to] for the second, at y 0.5. */
    private fun jump(from: Float, to: Float) = samples(
        *(0..40).map { if (it < 20) Point(from, 0.5f) else Point(to, 0.5f) }.toTypedArray(),
    )

    /**
     * A single clip on a [background] with [transform], reframed to 9:16 (Subject, motion 0,
     * [samples]), then where the subject shows across the copy's width, fraction by fraction,
     * for every sample that has a point.
     */
    private fun subjectXAcrossTheCopy(
        background: Background,
        transform: Transform,
        samples: List<Pair<Long, Point?>>,
    ): List<Float> {
        val clip = Clip(
            "a",
            ClipType.Video,
            0,
            4 * sec,
            MediaRef("tram", 0, 4 * sec),
            transform = Keyframed(transform),
        )
        val project = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = background),
            media = listOf(video),
            layers = listOf(Layer("L1", clips = listOf(clip))),
        )
        val copy = Reframe.apply(
            project,
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            mapOf("a" to samples),
            0,
            null,
        )
        val result = copy.findClip("a")!!.second.transform
        return samples.mapNotNull { (time, point) ->
            point?.let {
                val transform = result.at(time, Keyframes::transform)
                val at = ClipGeometry.toFrame(transform, tall, hd, it.x, it.y)
                at.x / tall.width
            }
        }
    }

    @Test
    fun theBoardsFormatsAreOfferedButNeverTheProjectsOwn() {
        val wide = Project("p", "p", format = Format(ratio = AspectRatio.Landscape16x9))
        assertEquals(
            listOf(AspectRatio.Portrait9x16, AspectRatio.Square1x1, AspectRatio.Portrait4x5),
            Reframe.ratios(wide),
        )
        val shorts = Project("p", "p", format = Format(ratio = AspectRatio.Portrait9x16))
        assertEquals(
            listOf(AspectRatio.Square1x1, AspectRatio.Portrait4x5, AspectRatio.Landscape16x9),
            Reframe.ratios(shorts),
        )
    }

    @Test
    fun onlyClipsCoveringTheFrameGetACropPath() {
        val clip = Clip("v", ClipType.Video, 0, sec, MediaRef("tram", 0, sec))
        assertTrue(Reframe.follows(clip, Background.Black))
        assertTrue(Reframe.follows(clip.copy(type = ClipType.Photo), Background.Black))
        // Picture in picture, turned, fitted, in a mosaic cell, keyframed: they keep their place.
        val black = Background.Black
        assertFalse(
            Reframe.follows(clip.copy(transform = Keyframed(Transform(scale = 0.5f))), black),
        )
        assertFalse(
            Reframe.follows(clip.copy(transform = Keyframed(Transform(rotation = 5f))), black),
        )
        assertFalse(
            Reframe.follows(clip.copy(transform = Keyframed(Transform(fit = Fit.Fit))), black),
        )
        assertFalse(Reframe.follows(clip.copy(cell = 1), black))
        assertFalse(
            Reframe.follows(
                clip.copy(
                    transform = Keyframed(Transform(), listOf(Keyframe(0, Transform(x = 0.1f)))),
                ),
                black,
            ),
        )
        assertFalse(Reframe.follows(clip.copy(type = ClipType.Text, source = null), black))
    }

    @Test
    fun gapsTakeTheNearestSightingAndNothingSeenIsNoPath() {
        val left = Point(0.2f, 0.5f)
        val right = Point(0.8f, 0.5f)
        // Quick, so the smoothing hardly reaches past a sample or two.
        val path = Reframe.path(samples(null, left, null, null, null, null, right, null), 100)!!
        assertEquals(8, path.size)
        // The jump between them tilts the line a little at the ends.
        assertEquals(0.2f, path[0].second.x, 0.025f)
        assertEquals(0.8f, path[7].second.x, 0.025f)
        assertEquals(700_000L, path[7].first)
        assertNull(Reframe.path(samples(null, null), 50))
    }

    @Test
    fun smoothCameraMotionMovesLater() {
        // The subject jumps from left to right after two seconds.
        val points = (0 until 40).map { if (it < 20) Point(0.3f, 0.5f) else Point(0.7f, 0.5f) }
        val quick = Reframe.path(samples(*points.toTypedArray()), 100)!!
        val smooth = Reframe.path(samples(*points.toTypedArray()), 0)!!
        // Half a second before the jump the quick crop is still on the left, the smooth one
        // already on its way.
        assertEquals(0.3f, quick[15].second.x, 0.01f)
        assertTrue(smooth[15].second.x > 0.4f)
        assertTrue(Reframe.sigmaUs(0) > Reframe.sigmaUs(Reframe.DEFAULT_MOTION))
        assertTrue(Reframe.sigmaUs(Reframe.DEFAULT_MOTION) > Reframe.sigmaUs(100))
    }

    @Test
    fun aSteadyMoveIsFollowedRightToTheEnds() {
        // Left to right over three seconds: even the smoothest camera is on it at the cut.
        val walk = (0..30).map { it * Reframe.SAMPLE_US to Point(0.2f + it * 0.02f, 0.5f) }
        val path = Reframe.path(walk, 0)!!
        assertEquals(0.2f, path.first().second.x, 0.005f)
        assertEquals(0.8f, path.last().second.x, 0.005f)
        assertEquals(0.5f, path[15].second.x, 0.005f)
    }

    @Test
    fun theLeashKeepsAJumpingSubjectInFrame() {
        val points = (0 until 40).map { if (it < 20) Point(0.3f, 0.5f) else Point(0.7f, 0.5f) }
        val leash = Point(0.08f, 0.5f)
        val path = Reframe.path(samples(*points.toTypedArray()), 0, leash)!!
        path.forEachIndexed { i, (_, p) ->
            assertTrue("at $i: ${p.x}", abs(p.x - points[i].x) <= 0.08f + 1e-4f)
        }
        // The window of a 16:9 picture in a 9:16 frame is 0.32 of it: 80 % of half is 0.13.
        assertEquals(0.1266f, Reframe.leash(Transform(), tall, hd).x, 0.001f)
        assertEquals(0.4f, Reframe.leash(Transform(), tall, hd).y, 0.001f)
        // A crop trims the picture where it is and does not change its size: the leash is the
        // same with or without one.
        val cropped = Transform(cropLeft = 0.1f, cropRight = 0.1f)
        assertEquals(0.1266f, Reframe.leash(cropped, tall, hd).x, 0.001f)
        val croppedAllRound = cropped.copy(cropTop = 0.1f, cropBottom = 0.1f)
        assertEquals(0.1266f, Reframe.leash(croppedAllRound, tall, hd).x, 0.001f)
        assertEquals(0.4f, Reframe.leash(croppedAllRound, tall, hd).y, 0.001f)
    }

    @Test
    fun theCropKeepsTheSubjectInTheMiddleAsFarAsThePictureReaches() {
        // A 16:9 shot in a 9:16 frame is 3413 px wide: it can move 1.08 frames either way.
        val centred = Reframe.centreOn(Transform(), tall, hd, Point(0.75f, 0.5f))
        val at = ClipGeometry.toFrame(centred, tall, hd, 0.75f, 0.5f)
        assertEquals(540f, at.x, 1f)
        assertEquals(0f, centred.y, 0.0001f)
        // At the picture's edge the crop stops where the picture ends.
        val edge = Reframe.centreOn(Transform(), tall, hd, Point(1f, 0.5f))
        val corners = ClipGeometry.corners(edge, tall, hd)
        assertEquals(1080f, corners.maxOf { it.x }, 1f)
        // A face sits a little above the middle when the picture is taller than the frame.
        val portrait = Size(1080, 1920)
        val face = Reframe.centreOn(
            Transform(),
            Size(1080, 1080),
            portrait,
            Point(0.5f, 0.5f),
            Reframe.aim(Reframe.Follow.Face),
        )
        assertEquals(
            0.42f * 1080,
            ClipGeometry.toFrame(face, Size(1080, 1080), portrait, 0.5f, 0.5f).y,
            1f,
        )
    }

    @Test
    fun theWindowStaysOnTheDrawnPartOfACroppedClip() {
        // A subject at the source's edge is cropped away: the window stops where the drawn
        // part ends, not where the whole source does.
        val sides = Transform(cropLeft = 0.1f, cropRight = 0.1f)
        val across = Reframe.centreOn(sides, tall, hd, Point(1f, 0.5f))
        assertEquals(1080f, ClipGeometry.corners(across, tall, hd).maxOf { it.x }, 1f)
        // The same down, with a portrait clip in a landscape frame.
        val topAndBottom = Transform(cropTop = 0.1f, cropBottom = 0.1f)
        val down = Reframe.centreOn(topAndBottom, hd, tall, Point(0.5f, 1f))
        assertEquals(1080f, ClipGeometry.corners(down, hd, tall).maxOf { it.y }, 1f)
    }

    @Test
    fun thePathBecomesFewKeyframes() {
        val clip = Clip("v", ClipType.Video, 0, 4 * sec, MediaRef("tram", 0, 4 * sec))
        // A steady pan from left to right: a start and an end are enough.
        val pan = (0..40).map { it * Reframe.SAMPLE_US to Point(0.3f + it * 0.01f, 0.5f) }
        val path = Reframe.cropPath(clip, tall, hd, pan, Point(0.5f, 0.5f))
        assertEquals(listOf(0L, 4 * sec), path.keyframes.map { it.timeUs })
        assertEquals(path.value, path.keyframes.first().value)
        assertEquals(Easing.Linear, path.keyframes.first().easing)
        // There and back: the turn gets a keyframe too.
        val back = (0..40).map {
            val f = if (it <= 20) it / 20f else (40 - it) / 20f
            it * Reframe.SAMPLE_US to Point(0.3f + 0.4f * f, 0.5f)
        }
        val turn = Reframe.cropPath(clip, tall, hd, back, Point(0.5f, 0.5f))
        assertTrue(turn.keyframes.any { it.timeUs == 2 * sec })
        // Standing still: no keyframes.
        val still = (0..40).map { it * Reframe.SAMPLE_US to Point(0.6f, 0.5f) }
        assertTrue(Reframe.cropPath(clip, tall, hd, still, Point(0.5f, 0.5f)).keyframes.isEmpty())
    }

    @Test
    fun titlesAreMovedJustInsideTheFrame() {
        // A title on the right of a 16:9 frame is half out of a 9:16 one.
        val moved = Reframe.inside(Transform(x = 0.35f), Reframe.Box(0.3f, 0.45f, 0.7f, 0.55f))
        assertEquals(0.95f, 0.5f + (0.7f - 0.5f) + moved.x, 0.0001f)
        assertEquals(0f, moved.y, 0.0001f)
        // Already inside: it stays.
        assertEquals(
            Transform(y = 0.2f),
            Reframe.inside(Transform(y = 0.2f), Reframe.Box(0.3f, 0.45f, 0.7f, 0.55f)),
        )
        // Too wide to fit: centred.
        val wide = Reframe.inside(Transform(x = 0.2f), Reframe.Box(0f, 0.4f, 1f, 0.6f))
        assertEquals(0f, wide.x, 0.0001f)
    }

    @Test
    fun aCopyInTheNewFormatFollowsCentresAndKeepsTitlesIn() {
        val follow = Clip("a", ClipType.Video, 0, 4 * sec, MediaRef("tram", 0, 4 * sec))
        val other = Clip(
            "b",
            ClipType.Video,
            4 * sec,
            2 * sec,
            MediaRef("tram", 4 * sec, 6 * sec),
            transform = Keyframed(Transform(x = 0.2f)),
        )
        val pip = Clip(
            "pip",
            ClipType.Video,
            0,
            2 * sec,
            MediaRef("tram", 0, 2 * sec),
            transform = Keyframed(Transform(scale = 0.4f, x = 0.25f)),
        )
        val title = Clip(
            "title",
            ClipType.Text,
            0,
            2 * sec,
            text = TextSpec("DAY ONE"),
            transform = Keyframed(Transform(x = 0.35f)),
        )
        val project = Project(
            "p",
            "Lisbon weekend",
            format = Format(ratio = AspectRatio.Landscape16x9),
            media = listOf(video),
            layers = listOf(
                Layer("L1", clips = listOf(follow, other)),
                Layer("L2", clips = listOf(pip)),
                Layer("L3", clips = listOf(title)),
            ),
        )
        val copy = Reframe.apply(
            project,
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples = mapOf("a" to moving),
            motion = Reframe.DEFAULT_MOTION,
            boxes = mapOf("title" to Reframe.Box(0.3f, 0.45f, 0.7f, 0.55f)),
        )
        assertEquals(AspectRatio.Portrait9x16, copy.format.ratio)
        assertEquals(project.format.resolution, copy.format.resolution)
        val (_, a) = copy.findClip("a")!!
        assertEquals(2, a.transform.keyframes.size)
        // b had nothing to follow: the middle of its picture, in the middle.
        val (_, b) = copy.findClip("b")!!
        assertEquals(Transform(), b.transform.value)
        // The picture in picture keeps its place; the title comes inside.
        assertEquals(pip.transform, copy.findClip("pip")!!.second.transform)
        val movedTitle = copy.findClip("title")!!.second.transform.value
        assertTrue(abs(movedTitle.x - 0.25f) < 0.0001f)
        // Without boxes, titles stay where they were.
        val loose = Reframe.apply(
            project,
            AspectRatio.Portrait9x16,
            Reframe.Follow.Fixed,
            emptyMap(),
            Reframe.DEFAULT_MOTION,
            null,
        )
        assertEquals(title.transform, loose.findClip("title")!!.second.transform)
    }

    @Test
    fun aClipPlacedWholeOnBlurFollowsAndCoversLikeAFillClip() {
        fun project(background: Background) = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = background),
            media = listOf(video, photo),
            layers = listOf(
                Layer(
                    "L1",
                    clips = listOf(
                        Clip(
                            "a",
                            ClipType.Video,
                            0,
                            4 * sec,
                            MediaRef("tram", 0, 4 * sec),
                            transform = Keyframed(
                                Transform(fit = background.fitFor(MediaKind.Video)),
                            ),
                        ),
                        Clip(
                            "photo",
                            ClipType.Photo,
                            4 * sec,
                            sec,
                            MediaRef("photo", 0, sec),
                            transform = Keyframed(
                                Transform(fit = background.fitFor(MediaKind.Photo)),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val samples = mapOf("a" to moving)
        val onBlur = Reframe.apply(
            project(Background.Blur),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            Reframe.DEFAULT_MOTION,
            null,
        )
        val onBlack = Reframe.apply(
            project(Background.Black),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            Reframe.DEFAULT_MOTION,
            null,
        )
        val (_, a) = onBlur.findClip("a")!!
        assertEquals(2, a.transform.keyframes.size)
        assertEquals(Fit.Fill, a.transform.value.fit)
        assertTrue(a.transform.keyframes.all { it.value.fit == Fit.Fill })
        assertEquals(onBlack.findClip("a")!!.second.transform, a.transform)
        assertEquals(Background.Blur, onBlur.format.background)
        assertEquals(Keyframed(Transform()), onBlur.findClip("photo")!!.second.transform)
        // Fixed and no samples: the whole clip is centred, with no keyframes either.
        val fixed = Reframe.apply(
            project(Background.Blur),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Fixed,
            emptyMap(),
            Reframe.DEFAULT_MOTION,
            null,
        )
        assertEquals(Keyframed(Transform()), fixed.findClip("a")!!.second.transform)
    }

    @Test
    fun aFollowedBlurClipKeepsItsCropAndFlipInTheCopy() {
        val croppedAndFlipped = Transform(
            fit = Fit.Fit,
            cropLeft = 0.1f,
            cropRight = 0.1f,
            flipHorizontal = true,
        )
        fun project(background: Background, transform: Transform) = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = background),
            media = listOf(video),
            layers = listOf(
                Layer(
                    "L1",
                    clips = listOf(
                        Clip(
                            "a",
                            ClipType.Video,
                            0,
                            4 * sec,
                            MediaRef("tram", 0, 4 * sec),
                            transform = Keyframed(transform),
                        ),
                    ),
                ),
            ),
        )
        val samples = mapOf("a" to moving)
        val onBlur = Reframe.apply(
            project(Background.Blur, croppedAndFlipped),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            Reframe.DEFAULT_MOTION,
            null,
        )
        val onBlack = Reframe.apply(
            project(Background.Black, croppedAndFlipped.copy(fit = Fit.Fill)),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            Reframe.DEFAULT_MOTION,
            null,
        )
        val (_, a) = onBlur.findClip("a")!!
        assertEquals(2, a.transform.keyframes.size)
        assertEquals(0.1f, a.transform.value.cropLeft, 0.0001f)
        assertEquals(0.1f, a.transform.value.cropRight, 0.0001f)
        assertTrue(a.transform.value.flipHorizontal)
        assertTrue(
            a.transform.keyframes.all {
                it.value.cropLeft == 0.1f && it.value.cropRight == 0.1f && it.value.flipHorizontal
            },
        )
        assertEquals(onBlack.findClip("a")!!.second.transform, a.transform)
    }

    @Test
    fun aFillClipKeepsItsScaleAndCropInTheCopy() {
        val clip = Clip(
            "a",
            ClipType.Video,
            0,
            4 * sec,
            MediaRef("tram", 0, 4 * sec),
            transform = Keyframed(
                Transform(
                    fit = Fit.Fill,
                    scale = 1.5f,
                    cropTop = 0.05f,
                    cropBottom = 0.02f,
                    flipVertical = true,
                ),
            ),
        )
        val project = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = Background.Black),
            media = listOf(video),
            layers = listOf(Layer("L1", clips = listOf(clip))),
        )
        val copy = Reframe.apply(
            project,
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            mapOf("a" to moving),
            Reframe.DEFAULT_MOTION,
            null,
        )
        val (_, a) = copy.findClip("a")!!
        assertEquals(2, a.transform.keyframes.size)
        assertEquals(1.5f, a.transform.value.scale, 0.0001f)
        assertEquals(0.05f, a.transform.value.cropTop, 0.0001f)
        assertEquals(0.02f, a.transform.value.cropBottom, 0.0001f)
        assertTrue(a.transform.value.flipVertical)
        assertTrue(
            a.transform.keyframes.all {
                it.value.scale == 1.5f && it.value.cropTop == 0.05f &&
                    it.value.cropBottom == 0.02f && it.value.flipVertical
            },
        )
    }

    @Test
    fun theLeashHoldsAJumpingSubjectOnBlurTheSameAsOnBlack() {
        val jumping = jump(0.1f, 0.9f)
        fun project(background: Background) = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = background),
            media = listOf(video),
            layers = listOf(
                Layer(
                    "L1",
                    clips = listOf(
                        Clip(
                            "a",
                            ClipType.Video,
                            0,
                            4 * sec,
                            MediaRef("tram", 0, 4 * sec),
                            transform = Keyframed(
                                Transform(fit = background.fitFor(MediaKind.Video)),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val samples = mapOf("a" to jumping)
        val onBlur = Reframe.apply(
            project(Background.Blur),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            0,
            null,
        )
        val onBlack = Reframe.apply(
            project(Background.Black),
            AspectRatio.Portrait9x16,
            Reframe.Follow.Subject,
            samples,
            0,
            null,
        )
        assertEquals(
            onBlack.findClip("a")!!.second.transform,
            onBlur.findClip("a")!!.second.transform,
        )
        // Without this, a change of numbers could leave the leash never holding the path, and
        // the comparison above would pass for the wrong reason.
        val leash = Reframe.leash(Transform(fit = Fit.Fill), tall, hd)
        assertNotEquals(Reframe.path(jumping, 0), Reframe.path(jumping, 0, leash))
    }

    @Test
    fun theSubjectStaysInTheWindowOnAScaledFillClip() {
        val track =
            subjectXAcrossTheCopy(Background.Black, Transform(scale = 1.5f), jump(0.1f, 0.9f))
        assertTrue("min ${track.min()} max ${track.max()}", track.all { it in 0.09f..0.91f })
    }

    @Test
    fun theSubjectStaysInTheWindowOnACroppedFillClip() {
        val track = subjectXAcrossTheCopy(
            Background.Black,
            Transform(cropLeft = 0.1f, cropRight = 0.1f),
            jump(0.2f, 0.8f),
        )
        assertTrue("min ${track.min()} max ${track.max()}", track.all { it in 0.09f..0.91f })
    }

    @Test
    fun theSubjectStaysInTheWindowOnACroppedAndFlippedBlurClip() {
        val track = subjectXAcrossTheCopy(
            Background.Blur,
            Transform(fit = Fit.Fit, cropLeft = 0.1f, cropRight = 0.1f, flipHorizontal = true),
            jump(0.2f, 0.8f),
        )
        assertTrue("min ${track.min()} max ${track.max()}", track.all { it in 0.09f..0.91f })
    }

    @Test
    fun aFitClipOnAColourBackgroundKeepsItsPlaceThroughApply() {
        for (background in listOf(Background.Black, Background.White, Background.Yellow)) {
            val clip = Clip(
                "a",
                ClipType.Video,
                0,
                sec,
                MediaRef("tram", 0, sec),
                transform = Keyframed(Transform(fit = Fit.Fit)),
            )
            val project = Project(
                "p",
                "p",
                format = Format(ratio = AspectRatio.Landscape16x9, background = background),
                media = listOf(video),
                layers = listOf(Layer("L1", clips = listOf(clip))),
            )
            val copy = Reframe.apply(
                project,
                AspectRatio.Portrait9x16,
                Reframe.Follow.Subject,
                emptyMap(),
                Reframe.DEFAULT_MOTION,
                null,
            )
            assertEquals(clip.transform, copy.findClip("a")!!.second.transform)
        }
    }

    @Test
    fun followsOnBlurTakesAWholeFitClipToo() {
        val whole = Clip(
            "v",
            ClipType.Video,
            0,
            sec,
            MediaRef("tram", 0, sec),
            transform = Keyframed(Transform(fit = Fit.Fit)),
        )
        assertTrue(Reframe.follows(whole, Background.Blur))
        assertTrue(Reframe.follows(whole.copy(type = ClipType.Photo), Background.Blur))
        // A crop and a flip still show the picture whole, placed where it was added.
        val croppedAndFlipped = whole.copy(
            transform = Keyframed(
                Transform(fit = Fit.Fit, cropLeft = 0.1f, cropRight = 0.1f, flipHorizontal = true),
            ),
        )
        assertTrue(Reframe.follows(croppedAndFlipped, Background.Blur))
        // Scaled, moved or turned: not shown as it was added any more.
        assertFalse(
            Reframe.follows(
                whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, scale = 1.5f))),
                Background.Blur,
            ),
        )
        assertFalse(
            Reframe.follows(
                whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, scale = 0.5f))),
                Background.Blur,
            ),
        )
        assertFalse(
            Reframe.follows(
                whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, x = 0.1f))),
                Background.Blur,
            ),
        )
        assertFalse(
            Reframe.follows(
                whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, y = 0.1f))),
                Background.Blur,
            ),
        )
        assertFalse(
            Reframe.follows(
                whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, rotation = 90f))),
                Background.Blur,
            ),
        )
        // A transform keyframe, or a mosaic cell: not shown plainly as it was added either.
        assertFalse(
            Reframe.follows(
                whole.copy(
                    transform = Keyframed(
                        Transform(fit = Fit.Fit),
                        listOf(Keyframe(0, Transform(fit = Fit.Fit, x = 0.1f))),
                    ),
                ),
                Background.Blur,
            ),
        )
        assertFalse(Reframe.follows(whole.copy(cell = 1), Background.Blur))
        // On a colour background the same clip keeps its place with Fit, but follows with Fill.
        for (background in listOf(Background.Black, Background.White, Background.Yellow)) {
            assertFalse(Reframe.follows(whole, background))
            val fill = whole.copy(transform = Keyframed(Transform(fit = Fit.Fill)))
            assertTrue(Reframe.follows(fill, background))
        }
        // A Fill clip follows on Blur too, as before.
        val fill = whole.copy(transform = Keyframed(Transform(fit = Fit.Fill)))
        assertTrue(Reframe.follows(fill, Background.Blur))
    }

    @Test
    fun onBlurAMovedOrKeyframedFitClipKeepsItsTransformThroughApply() {
        val whole = Clip(
            "v",
            ClipType.Video,
            0,
            sec,
            MediaRef("tram", 0, sec),
            transform = Keyframed(Transform(fit = Fit.Fit)),
        )
        val variants = listOf(
            whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, scale = 1.5f))),
            whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, scale = 0.5f))),
            whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, x = 0.1f))),
            whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, y = 0.1f))),
            whole.copy(transform = Keyframed(Transform(fit = Fit.Fit, rotation = 90f))),
            whole.copy(
                transform = Keyframed(
                    Transform(fit = Fit.Fit),
                    listOf(Keyframe(0, Transform(fit = Fit.Fit, x = 0.1f))),
                ),
            ),
            whole.copy(cell = 1),
        )
        for (clip in variants) {
            val project = Project(
                "p",
                "p",
                format = Format(ratio = AspectRatio.Landscape16x9, background = Background.Blur),
                media = listOf(video),
                layers = listOf(Layer("L1", clips = listOf(clip))),
            )
            val copy = Reframe.apply(
                project,
                AspectRatio.Portrait9x16,
                Reframe.Follow.Subject,
                emptyMap(),
                Reframe.DEFAULT_MOTION,
                null,
            )
            assertEquals(clip.transform, copy.findClip("v")!!.second.transform)
        }
    }

    @Test
    fun followedFindsTheWholeClipOnBlurNotAPictureInPicture() {
        val whole = Clip(
            "v",
            ClipType.Video,
            0,
            sec,
            MediaRef("tram", 0, sec),
            transform = Keyframed(Transform(fit = Fit.Fit)),
        )
        val pip = Clip(
            "pip",
            ClipType.Video,
            0,
            sec,
            MediaRef("tram", 0, sec),
            transform = Keyframed(Transform(scale = 0.4f, x = 0.25f)),
        )
        val blur = Project(
            "p",
            "p",
            format = Format(ratio = AspectRatio.Landscape16x9, background = Background.Blur),
            media = listOf(video),
            layers = listOf(
                Layer("L1", clips = listOf(whole)),
                Layer("L2", clips = listOf(pip)),
            ),
        )
        assertEquals("v", Reframe.followed(blur, 0)?.id)
        assertNull(Reframe.followed(blur, sec))
        val black = blur.copy(format = blur.format.copy(background = Background.Black))
        assertNull(Reframe.followed(black, 0))
        // Two whole clips on two layers: the upper one.
        val upper = whole.copy(id = "upper")
        val twoLayers = blur.copy(
            layers = listOf(Layer("L1", clips = listOf(whole)), Layer("L2", clips = listOf(upper))),
        )
        assertEquals("upper", Reframe.followed(twoLayers, 0)?.id)
    }
}
