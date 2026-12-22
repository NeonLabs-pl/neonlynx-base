package tech.idct.clipra.feature.effects.masks

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Effect
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.Mask
import tech.idct.clipra.core.model.MaskShape
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.feature.effects.assertNoTextCut
import java.util.Locale

/** The Masks board: Mosaic inside an oval over the face (design/screens/phone/Masks.png). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class MasksScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val oval = Mask(
        shape = MaskShape.Oval,
        x = 0.5f,
        y = 0.57f,
        width = 0.37f,
        height = 0.27f,
        feather = 0.04f,
        effect = "mosaic",
    )

    private fun clip(mask: Mask, effects: List<Effect>) = Clip(
        id = "sunset",
        type = ClipType.Video,
        startUs = 0,
        durationUs = 9_200_000,
        source = MediaRef("sunset", 0, 9_200_000),
        effects = effects,
        mask = mask,
    )

    private fun project(mask: Mask, effects: List<Effect>) = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        media = listOf(
            MediaAsset("sunset", "content://1", MediaKind.Video, "sunset.mp4", 0, 1080, 1920),
        ),
        layers = listOf(Layer("L1", clips = listOf(clip(mask, effects)))),
    )

    private val shapes = mutableListOf<MaskShape>()
    private val masks = mutableListOf<Mask>()

    private val follows = mutableListOf<Boolean>()

    /** The Follow face card's note; a test may change it once the screen shows. */
    private val shownNote = mutableStateOf<FollowFaces.Note?>(null)

    private fun show(
        mask: Mask,
        locale: Locale = Locale.US,
        tracking: Float? = null,
        note: FollowFaces.Note? = null,
        // A Mosaic a mask added is at full strength (#239).
        effects: List<Effect> = listOf(Effect("mosaic", 1f)),
        fontScale: Float = 1f,
    ) {
        Locale.setDefault(locale)
        shownNote.value = note
        val project = project(mask, effects)
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                ClipraTheme {
                    MasksScreen(
                        state = MasksUiState(
                            project,
                            project.layers[0].clips[0],
                            loaded = true,
                            tracking = tracking,
                            note = shownNote.value,
                        ),
                        mask = mask,
                        strength = effects.firstOrNull()?.strength ?: 1f,
                        blockSize = 0.08f,
                        actions = MasksActions(
                            onBack = {},
                            onShape = { shapes += it },
                            onMaskLive = {},
                            onMask = { masks += it },
                            onMaskDone = {},
                            onBlockSizeLive = {},
                            onBlockSizeDone = {},
                            onFollowFace = { follows += it },
                        ),
                        preview = {},
                    )
                }
            }
        }
    }

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    @Test
    fun ovalOverTheFace() {
        show(oval)
        compose.onNodeWithText("Mosaic effect · sunset.mp4").assertExists()
        compose.onNodeWithText("Inside oval · feather 43").assertExists()
        compose.onNodeWithTag("shape:Oval").assertIsSelected()
        compose.onNodeWithTag("mask-block-size").assertExists()
        compose.onNodeWithTag("mask-strength").assertExists()
        compose.onNodeWithText("100").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onNodeWithTag("shape:Rectangle").performClick()
        assertEquals(listOf(MaskShape.Rectangle), shapes)
        compose.onNodeWithTag("mask-invert").performClick()
        assertTrue(masks.last().invert)
    }

    /** The strength of the effect the mask limits, which the Effects board also shows (#239). */
    @Test
    fun theStrengthOfTheLimitedEffectShows() {
        show(oval.copy(effect = "blur"), effects = listOf(Effect("blur", 0.6f)))
        compose.onNodeWithText("Blur effect · sunset.mp4").assertExists()
        compose.onNodeWithTag("mask-strength").assertExists()
        compose.onNodeWithText("60").assertExists()
        compose.onNodeWithTag("mask-block-size").assertDoesNotExist()
    }

    @Test
    fun noStrengthBeforeTheClipHasTheEffect() {
        show(Mask(MaskShape.None), effects = emptyList())
        compose.onNodeWithTag("mask-strength").assertDoesNotExist()
    }

    /** The design state in Polish, to see that every label fits (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun ovalOverTheFaceInPolish() {
        show(oval, locale = Locale.forLanguageTag("pl-PL"))
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    fun rectangleInverted() {
        show(oval.copy(shape = MaskShape.Rectangle, invert = true, cornerRadius = 0.05f))
        compose.onNodeWithText("Outside rectangle · feather 43").assertExists()
        compose.onNodeWithTag("mask-radius").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    // Follow face (#52).

    @Test
    fun followingTheFace() {
        val following = Mask(MaskShape.Oval, feather = 0.01f, followFace = true)
        show(following)
        compose.onNodeWithText("Tracking face · feather 11").assertExists()
        compose.onNodeWithText("Tracked on the phone, frame by frame").assertExists()
        compose.onNodeWithTag("mask-follow-face").assertIsOn()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
        compose.onNodeWithTag("mask-follow-face").performClick()
        assertEquals(listOf(false), follows)
    }

    @Test
    fun trackingShowsHowFarItIs() {
        show(Mask(MaskShape.Oval), tracking = 0.4f)
        compose.onAllNodesWithText("Tracking face 40%").assertCountEquals(2)
        compose.onNodeWithTag("mask-follow-face").assertIsOn()
    }

    @Test
    fun noFaceFound() {
        show(Mask(MaskShape.Oval), note = FollowFaces.Note.NoFace)
        compose.onNodeWithText("No face found in this clip").assertExists()
        compose.onNodeWithTag("mask-follow-face").performClick()
        assertEquals(listOf(true), follows)
    }

    /** The media could not be read, or the path could not be applied (#336). */
    @Test
    fun trackingFailed() {
        show(Mask(MaskShape.Oval), note = FollowFaces.Note.Failed)
        compose.onNodeWithText("Couldn't track the face in this clip").assertExists()
        compose.onNodeWithTag("mask-follow-face").assertIsOff()
    }

    /** The clip was trimmed at its start, sped up or reversed while it was tracked (#336). */
    @Test
    fun theClipChangedWhileItWasTracked() {
        show(Mask(MaskShape.Oval), note = FollowFaces.Note.Changed)
        compose.onNodeWithText("The clip changed during tracking").assertExists()
        compose.onNodeWithTag("mask-follow-face").assertIsOff()
    }

    /**
     * Every note fits the card on a 360 dp phone, without "…" (#336). The default note is
     * checked as well. Only the note is checked.
     */
    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun everyNoteFitsA360DpPhone() = assertEveryNoteFits(Locale.US)

    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun everyNoteFitsA360DpPhoneInPolish() = assertEveryNoteFits(Locale.forLanguageTag("pl-PL"))

    private fun assertEveryNoteFits(locale: Locale) {
        show(Mask(MaskShape.Oval), locale)
        (listOf(null) + FollowFaces.Note.entries).forEach { note ->
            shownNote.value = note
            compose.waitForIdle()
            compose.assertNoTextCut(tag = "mask-follow-note")
        }
    }

    // Every text at the narrowest supported phone width, at 100% and at 130% font (#386).

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun everyTextFitsA360DpPhone() {
        show(oval)
        compose.assertNoTextCut()
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun everyTextFitsA360DpPhoneInPolish() {
        show(oval, locale = Locale.forLanguageTag("pl-PL"))
        compose.assertNoTextCut()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun everyTextFitsA360DpPhoneAtALargeFontScale() {
        show(oval, fontScale = 1.3f)
        compose.assertNoTextCut()
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun everyTextFitsA360DpPhoneInPolishAtALargeFontScale() {
        show(oval, locale = Locale.forLanguageTag("pl-PL"), fontScale = 1.3f)
        compose.assertNoTextCut()
    }

    /**
     * The design's width, and the only one of these five that catches the header's subtitle
     * staying on the title's line at a large font scale when the switch is keyed on the width
     * instead of the font scale (#386).
     */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun everyTextFitsA390DpPhoneInPolishAtALargeFontScale() {
        show(oval, locale = Locale.forLanguageTag("pl-PL"), fontScale = 1.3f)
        compose.assertNoTextCut()
    }
}
