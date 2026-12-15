package tech.idct.clipra.feature.text

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.model.Animation
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.TextAlign
import tech.idct.clipra.core.model.TextColors
import tech.idct.clipra.core.model.TextFonts
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.core.model.TextTemplate
import tech.idct.clipra.core.model.TextTemplates
import java.util.Locale

/** The Text board: "Day two" on a black card (design/screens/phone/Text.png). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class TextScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val card = TextSpec(
        "Day two",
        font = TextFonts.BRICOLAGE,
        weight = 800,
        size = 0.08f,
        color = TextColors.WHITE,
        background = TextColors.BLACK,
    )

    private fun project(spec: TextSpec) = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        layers = listOf(
            Layer("L1"),
            Layer("L2"),
            Layer(
                "L3",
                clips = listOf(
                    Clip(
                        "title",
                        if (spec.background != null) ClipType.TextCard else ClipType.Text,
                        11_000_000,
                        3_000_000,
                        text = spec,
                    ),
                ),
            ),
        ),
    )

    private val specs = mutableListOf<TextSpec>()

    private fun show(spec: TextSpec, locale: Locale = Locale.US) {
        Locale.setDefault(locale)
        val project = project(spec)
        compose.setContent {
            ClipraTheme {
                TextScreen(
                    state = TextUiState(project, project.layers[2].clips[0], loaded = true),
                    draft = spec.text,
                    actions = TextActions(onBack = {}, onDraft = {}, onSpec = { specs += it }),
                    preview = {},
                )
            }
        }
    }

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    @Test
    fun textCard() {
        show(card)
        compose.onAllNodesWithText("Text card")[0].assertExists()
        compose.onNodeWithText("Layer L3 · 00:11.00 - 00:14.00").assertExists()
        compose.onAllNodesWithContentDescription("Black")[0].assertIsSelected()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onAllNodesWithContentDescription("Yellow")[0].performClick()
        assertEquals(TextColors.YELLOW, specs.last().background)
        compose.onNodeWithTag("text-align").performClick()
        assertEquals(TextAlign.End, specs.last().align)
    }

    /** None and the 11 text effects (#32), drawn by the clip's renderer; Retro as in the design. */
    @Test
    fun textEffects() {
        show(card.copy(text = "Day two", effect = "retro"))
        compose.onNodeWithTag("effect:retro").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("text-effects").captureRoboImage(roborazziOptions = options)
        compose.onNodeWithTag("effect:neon").performClick()
        assertEquals("neon", specs.last().effect)
        compose.onNodeWithTag("effect:none").performClick()
        assertEquals(null, specs.last().effect)
    }

    /** Animation in and out (#33): Typewriter as in the design. */
    @Test
    fun textAnimations() {
        val animated = mutableListOf<Animation>()
        val spec = card.copy(text = "Day two")
        val project = project(spec).let { p ->
            val clip = p.layers[2].clips[0].copy(animation = Animation(enter = "typewriter"))
            p.copy(layers = p.layers.take(2) + p.layers[2].copy(clips = listOf(clip)))
        }
        compose.setContent {
            ClipraTheme {
                TextScreen(
                    state = TextUiState(project, project.layers[2].clips[0], loaded = true),
                    draft = spec.text,
                    actions = TextActions(
                        onBack = {},
                        onDraft = {},
                        onSpec = {},
                        onAnimation = { animated += it },
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithTag("text-in:typewriter").performScrollTo().assertIsSelected()
        // The Length of In (#332): 0.6 s until one is picked; none for Out while it is None.
        compose.onNodeWithTag("text-in-length").performScrollTo().assertTextContains("0.6 s")
        compose.onNodeWithTag("text-out-length").assertDoesNotExist()
        compose.onNodeWithTag("text-in-length").performSemanticsAction(SemanticsActions.OnClick)
        // Going one way, In has the whole 3 s clip.
        compose.onNodeWithTag("text-in-length:3000000").assertExists()
        compose.onNodeWithTag("text-in-length:5000000").assertDoesNotExist()
        compose.onNodeWithTag("text-in-length:1500000")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(Animation(enter = "typewriter", enterUs = 1_500_000), animated.last())
        compose.onNodeWithTag("text-out:fade").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(Animation(enter = "typewriter", exit = "fade"), animated.last())
        compose.onNodeWithTag("text-in:none").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(Animation(), animated.last())
    }

    /** A clip with [animation] and [durationUs], shared by the Length tests below (#351). */
    private fun showAnimated(
        animation: Animation,
        durationUs: Long = 3_000_000,
        onAnimation: (Animation) -> Unit = {},
    ) {
        val spec = card.copy(text = "Day two")
        val base = project(spec)
        val clip = base.layers[2].clips[0].copy(durationUs = durationUs, animation = animation)
        val layer3 = base.layers[2].copy(clips = listOf(clip))
        val project = base.copy(layers = base.layers.take(2) + layer3)
        compose.setContent {
            ClipraTheme {
                TextScreen(
                    state = TextUiState(project, project.layers[2].clips[0], loaded = true),
                    draft = spec.text,
                    actions = TextActions(
                        onBack = {},
                        onDraft = {},
                        onSpec = {},
                        onAnimation = onAnimation,
                    ),
                    preview = {},
                )
            }
        }
    }

    /** The Out field's own length (#351): it is Out's, not a copy of In's. */
    @Test
    fun textOutLengthIsItsOwn() {
        val animated = mutableListOf<Animation>()
        showAnimated(
            Animation(enter = "typewriter", exit = "fade", enterUs = 1_200_000),
            onAnimation = { animated += it },
        )
        compose.onNodeWithTag("text-in-length").performScrollTo().assertTextContains("1.2 s")
        compose.onNodeWithTag("text-out-length").performScrollTo().assertTextContains("0.6 s")
        compose.onNodeWithTag("text-out-length").performSemanticsAction(SemanticsActions.OnClick)
        // Going both ways, Out's room is half the 3 s clip: up to 1.5 s, not 2 s.
        compose.onNodeWithTag("text-out-length:1500000").assertExists()
        compose.onNodeWithTag("text-out-length:2000000").assertDoesNotExist()
        compose.onNodeWithTag("text-out-length:1000000")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(
            Animation(enter = "typewriter", exit = "fade", enterUs = 1_200_000, exitUs = 1_000_000),
            animated.last(),
        )
    }

    /** When nothing fits, the field opens no menu (#351). */
    @Test
    fun textLengthFieldIsDisabledWhenNothingFits() {
        showAnimated(Animation(enter = "typewriter", exit = "fade"), durationUs = 150_000)
        compose.onNodeWithTag("text-out-length").performScrollTo().assertTextContains("0.08 s")
        compose.onNodeWithTag("text-out-length").assertIsNotEnabled()
    }

    /** Two decimals for a length that is not a whole tenth (#351). */
    @Test
    fun textLengthShowsTwoDecimalsWhenNotATenth() {
        showAnimated(Animation(enter = "typewriter", enterUs = 250_000))
        compose.onNodeWithTag("text-in-length").performScrollTo().assertTextContains("0.25 s")
    }

    /**
     * Templates (#34): the board's six, drawn in their looks, and a saved one; a tap applies,
     * "Save as template" keeps the look, a long press deletes a saved one.
     */
    @Test
    fun textTemplates() {
        val applied = mutableListOf<TextTemplate>()
        val deleted = mutableListOf<String>()
        var saves = 0
        val saved = TextTemplate("saved:1", card.copy(text = "Sunset", effect = "neon"))
        // The clip already has Text card's look, with its own words.
        val spec = TextTemplates.builtIn[0].spec.copy(text = "Day two")
        val project = project(spec)
        compose.setContent {
            ClipraTheme {
                TextScreen(
                    state = TextUiState(project, project.layers[2].clips[0], loaded = true),
                    draft = spec.text,
                    actions = TextActions(
                        onBack = {},
                        onDraft = {},
                        onSpec = {},
                        onTemplate = { applied += it },
                        onSaveTemplate = { saves++ },
                        onDeleteTemplate = { deleted += it },
                    ),
                    preview = {},
                    templates = TextTemplates.builtIn + saved,
                )
            }
        }
        compose.onNodeWithTag("template:card").assertIsSelected()
        compose.onNodeWithTag("save-template").performScrollTo()
        compose.onNodeWithTag("text-templates").captureRoboImage(roborazziOptions = options)
        compose.onNodeWithTag("template:lower_third").performClick()
        assertEquals("lower_third", applied.last().id)
        compose.onNodeWithTag("save-template").performClick()
        assertEquals(1, saves)
        compose.onNodeWithTag("template:saved:1").performTouchInput { longClick() }
        assertEquals(listOf("saved:1"), deleted)
        // Built-ins can't be deleted.
        compose.onNodeWithTag("template:title").performTouchInput { longClick() }
        assertEquals(listOf("saved:1"), deleted)
    }

    /** The design state in Polish, to see that every label fits (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun textCardInPolish() {
        show(card, locale = Locale.forLanguageTag("pl-PL"))
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    fun textOverVideo() {
        show(card.copy(background = null))
        compose.onAllNodesWithText("Text")[0].assertExists()
        compose.onNodeWithContentDescription("No card, text over the video").assertIsSelected()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }
}
