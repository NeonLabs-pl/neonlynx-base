package tech.idct.clipra.feature.captions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.model.CaptionSpec
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.LinkGroup
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Word
import tech.idct.clipra.core.model.edit.TranslateCaptions
import tech.idct.clipra.core.models.AiModel
import tech.idct.clipra.core.models.ModelCatalog
import tech.idct.clipra.core.models.ModelState
import tech.idct.clipra.core.models.ModelStatus
import java.util.Locale

/** The CaptionsSetup board (design/screens/phone/CaptionsSetup.png) with real model sizes. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class CaptionsSetupScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    private fun clip(id: String, media: String, type: ClipType = ClipType.Video) = Clip(
        id = id,
        type = type,
        startUs = 0,
        durationUs = 5_000_000,
        source = MediaRef(media, 0, 5_000_000),
    )

    private val project = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        media = listOf(
            MediaAsset("talk", "content://1", MediaKind.Video, hasAudio = true),
            MediaAsset("view", "content://2", MediaKind.Video, hasAudio = false),
            MediaAsset("voice", "content://3", MediaKind.Audio, hasAudio = true),
        ),
        layers = listOf(
            Layer("L1", clips = listOf(clip("a", "talk"), clip("b", "view"))),
            Layer("L2", clips = listOf(clip("c", "talk"))),
            Layer("L3", clips = listOf(clip("d", "voice", ClipType.Audio))),
        ),
    )

    private val models = listOf(
        ModelState(ModelCatalog.whisperTiny, ModelStatus.Missing()),
        ModelState(ModelCatalog.whisperBase, ModelStatus.Installed(147_951_465)),
        ModelState(ModelCatalog.whisperSmall, ModelStatus.Missing()),
        ModelState(ModelCatalog.whisperLargeTurbo, ModelStatus.Missing()),
    )

    private val state = CaptionsSetupUiState(project = project, loaded = true, models = models)

    @Test
    fun setupAsDesigned() {
        Locale.setDefault(Locale.US)
        val generated = mutableListOf<Unit>()
        val downloads = mutableListOf<AiModel>()
        var current by mutableStateOf(state)
        compose.setContent {
            ClipraTheme {
                CaptionsSetupScreen(
                    current,
                    actions(
                        onGenerate = { generated += Unit },
                        onDownload = { downloads += it },
                        onModel = { current = current.copy(model = it) },
                    ),
                )
            }
        }
        compose.onNodeWithText("148 MB").assertExists()
        compose.onNodeWithText("Auto-detect").assertExists()
        compose.onNodeWithText("Generate captions").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onNodeWithTag("captions-generate").performClick()
        assertEquals(1, generated.size)

        // A model that is not on the phone is downloaded first.
        compose.onNodeWithTag("model:${ModelCatalog.whisperSmall.id}").performClick()
        compose.onNodeWithText("Download 488 MB and generate").assertExists()
        compose.onAllNodesWithText("Get", useUnmergedTree = true).assertCountEquals(3)

        current = current.copy(
            waitingForModel = true,
            models = models.map {
                if (it.model == ModelCatalog.whisperSmall) {
                    it.copy(status = ModelStatus.Downloading(243_800_984, 487_601_967))
                } else {
                    it
                }
            },
        )
        compose.onNodeWithText("Downloading the model… 50%").assertExists()
        compose.onNodeWithTag("captions-cancel").assertExists()

        current = current.copy(
            waitingForModel = false,
            model = ModelCatalog.whisperBase,
            transcription = TranscriptionState.Running(0.4f),
        )
        compose.onNodeWithText("Transcribing… 40%").assertExists()
        compose.onNodeWithTag("captions-generate").assertIsNotEnabled()
    }

    /** With captions made before from the clips listened to, Generate says it replaces them. */
    @Test
    fun generatingAgainReplacesTheCaptions() {
        Locale.setDefault(Locale.US)
        val caption = Clip(
            id = "cap",
            type = ClipType.Caption,
            startUs = 0,
            durationUs = 2_000_000,
            caption = CaptionSpec(listOf(Word("Hello", 0, 500_000))),
        )
        val captioned = project.copy(
            layers = project.layers + Layer("L4", clips = listOf(caption)),
            links = listOf(LinkGroup("g", listOf("a", "cap"))),
        )
        compose.setContent {
            ClipraTheme { CaptionsSetupScreen(state.copy(project = captioned), actions()) }
        }
        compose.onNodeWithText("Replaces the caption made from these clips, edits included")
            .assertExists()
        assertEquals(1, state.copy(project = captioned).replacing)
        // Listening to the voiceover leaves that caption be.
        assertEquals(0, state.copy(project = captioned, listenTo = ListenTo.Voiceover).replacing)
    }

    /** Generate is off and warns while the caption it would replace is on a locked layer (#414). */
    @Test
    fun generateIsOffWhileTheCaptionItWouldReplaceIsLocked() {
        Locale.setDefault(Locale.US)
        val caption = Clip(
            id = "cap",
            type = ClipType.Caption,
            startUs = 0,
            durationUs = 2_000_000,
            caption = CaptionSpec(listOf(Word("Hello", 0, 500_000))),
        )
        val locked = project.copy(
            layers = project.layers + Layer("L4", clips = listOf(caption), locked = true),
            links = listOf(LinkGroup("g", listOf("a", "cap"))),
        )
        var current by mutableStateOf(state.copy(project = locked))
        compose.setContent { ClipraTheme { CaptionsSetupScreen(current, actions()) } }
        compose.onNodeWithText("That layer is locked").assertExists()
        compose.onNodeWithTag("captions-generate").assertIsNotEnabled()

        current = current.copy(
            project = locked.copy(layers = locked.layers.map { it.copy(locked = false) }),
        )
        compose.onNodeWithText("Replaces the caption made from these clips, edits included")
            .assertExists()
        compose.onNodeWithTag("captions-generate").assertIsEnabled()
    }

    /** Only the translation's layer locked warns and turns Generate off too (#414). */
    @Test
    fun generateIsOffWhileOnlyTheTranslationsLayerIsLocked() {
        Locale.setDefault(Locale.US)
        val caption = Clip(
            id = "cap",
            type = ClipType.Caption,
            startUs = 0,
            durationUs = 2_000_000,
            caption = CaptionSpec(listOf(Word("Hello", 0, 500_000))),
        )
        val captioned = project.copy(
            layers = project.layers + Layer("L4", clips = listOf(caption)),
            links = listOf(LinkGroup("g", listOf("a", "cap"))),
        )
        val translated = TranslateCaptions("pl", mapOf("cap" to "Cześć")).apply(captioned)
        val translationLayer = translated.layers.last().id
        val locked = translated.copy(
            layers = translated.layers.map {
                if (it.id == translationLayer) it.copy(locked = true) else it
            },
        )
        compose.setContent {
            ClipraTheme { CaptionsSetupScreen(state.copy(project = locked), actions()) }
        }
        compose.onNodeWithText("That layer is locked").assertExists()
        compose.onNodeWithTag("captions-generate").assertIsNotEnabled()
    }

    /**
     * `replacingLocked` follows only the captions Generate would replace (#414): a lock on
     * another clip's captions, or on the source's own layer, does not block it.
     */
    @Test
    fun replacingLockedFollowsOnlyTheCaptionsGenerateWouldReplace() {
        fun caption(id: String) = Clip(
            id = id,
            type = ClipType.Caption,
            startUs = 0,
            durationUs = 1_000_000,
            caption = CaptionSpec(emptyList()),
        )

        // R1: the clip's own captions on a locked layer.
        val r1 = project.copy(
            layers = project.layers + Layer("L4", clips = listOf(caption("cap-a")), locked = true),
            links = listOf(LinkGroup("g1", listOf("a", "cap-a"))),
        )
        assertTrue(state.copy(project = r1).replacingLocked)

        // R4: another clip's captions on their own locked layer; Main clips listens to "a".
        val r4 = project.copy(
            layers = project.layers + Layer("L4", clips = listOf(caption("cap-c")), locked = true),
            links = listOf(LinkGroup("g2", listOf("c", "cap-c"))),
        )
        assertFalse(state.copy(project = r4).replacingLocked)

        // R5: the source's own layer locked, with no caption linked to it yet.
        val r5 = project.copy(
            layers = project.layers.map { if (it.id == "L1") it.copy(locked = true) else it },
        )
        assertFalse(state.copy(project = r5).replacingLocked)

        // R8: a detached sound's locked captions, linked to the sound alone, not to its video.
        val video = Clip(
            id = "v",
            type = ClipType.Video,
            startUs = 0,
            durationUs = 5_000_000,
            source = MediaRef("talk2", 0, 5_000_000),
        )
        val sound = Clip(
            id = "snd",
            type = ClipType.Audio,
            startUs = 0,
            durationUs = 5_000_000,
            source = MediaRef("voice", 0, 5_000_000),
        )
        val r8 = Project(
            id = "p2",
            name = "p2",
            media = listOf(
                MediaAsset("talk2", "content://4", MediaKind.Video, hasAudio = true),
                MediaAsset("voice", "content://3", MediaKind.Audio, hasAudio = true),
            ),
            layers = listOf(
                Layer("L1", clips = listOf(video)),
                Layer("L3", clips = listOf(sound)),
                Layer("L4", clips = listOf(caption("cap-snd")), locked = true),
            ),
            links = listOf(
                LinkGroup("g-video-sound", listOf("v", "snd")),
                LinkGroup("g-sound-caption", listOf("snd", "cap-snd")),
            ),
        )
        // Main clips listens to the video, which doesn't reach the caption in one hop.
        assertFalse(state.copy(project = r8).replacingLocked)
        // Voiceover listens to the sound itself, which does.
        assertTrue(state.copy(project = r8, listenTo = ListenTo.Voiceover).replacingLocked)
    }

    /** `importLocked` says the layer is locked, not that the file was unreadable (#414). */
    @Test
    fun importLockedShowsThatTheLayerIsLockedInsteadOfUnreadable() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme { CaptionsSetupScreen(state.copy(importLocked = true), actions()) }
        }
        compose.onNodeWithText("That layer is locked").assertExists()
        compose.onNodeWithText("Couldn't read captions from that file").assertDoesNotExist()
    }

    /** The design state in Polish, to see that every label fits (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun setupAsDesignedInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        val generated = mutableListOf<Unit>()
        val downloads = mutableListOf<AiModel>()
        var current by mutableStateOf(state)
        compose.setContent {
            ClipraTheme {
                CaptionsSetupScreen(
                    current,
                    actions(
                        onGenerate = { generated += Unit },
                        onDownload = { downloads += it },
                        onModel = { current = current.copy(model = it) },
                    ),
                )
            }
        }
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /**
     * A Galaxy S9 in Polish (#237): 360 dp at its default display size. The language field shows
     * "Wykryj" whole, and every model's note fits without "…".
     */
    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun setupFitsA360DpPhoneInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        compose.setContent { ClipraTheme { CaptionsSetupScreen(state, actions()) } }
        compose.onNodeWithText("Wykryj").assertExists()
        compose.onNodeWithText("Dokładniejszy, wolniejszy").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
        compose.assertNoTextCut()
    }

    @Test
    fun polishSuggestsALargerModel() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme { CaptionsSetupScreen(state.copy(language = "pl"), actions()) }
        }
        compose.onNodeWithText("Polish").assertExists()
        compose.onNodeWithText("Small or larger is noticeably more accurate for Polish.")
            .assertExists()
    }

    @Test
    fun sourcesFollowListenTo() {
        assertEquals(listOf("a"), sources(project, ListenTo.MainClips).map { it.id })
        assertEquals(listOf("d"), sources(project, ListenTo.Voiceover).map { it.id })
        assertEquals(listOf("a", "c", "d"), sources(project, ListenTo.AllTracks).map { it.id })
        val muted = project.copy(
            layers = project.layers.mapIndexed { i, layer -> layer.copy(muted = i == 0) },
        )
        assertEquals(listOf("c"), sources(muted, ListenTo.MainClips).map { it.id })
    }

    private fun actions(
        onGenerate: () -> Unit = {},
        onDownload: (AiModel) -> Unit = {},
        onModel: (AiModel) -> Unit = {},
    ) = CaptionsSetupActions(
        onBack = {},
        onListenTo = {},
        onLanguage = {},
        onTranslate = {},
        onModel = onModel,
        onDownload = onDownload,
        onOptions = {},
        onGenerate = onGenerate,
        onCancel = {},
    )
}
