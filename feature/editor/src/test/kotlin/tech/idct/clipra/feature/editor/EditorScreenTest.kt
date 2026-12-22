package tech.idct.clipra.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.LinkGroup
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.core.model.edit.MIN_CLIP_US
import tech.idct.clipra.feature.editor.timeline.TimelineActions
import tech.idct.clipra.feature.editor.voiceover.VoiceoverActions
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The phone editor with the design's layer stack (design/screens/phone/Editor.png). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class EditorScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val sec = 1_000_000L

    private fun media(id: String, name: String, kind: MediaKind) = MediaAsset(
        id,
        "content://$id",
        kind,
        name,
        durationUs = 60 * sec,
        width = 1080,
        height = 1920,
        hasAudio = kind == MediaKind.Video,
    )

    private fun clip(
        id: String,
        type: ClipType,
        start: Double,
        length: Double,
        media: String? = null,
    ) = Clip(
        id = id,
        type = type,
        startUs = (start * sec).toLong(),
        durationUs = (length * sec).toLong(),
        source = media?.let { MediaRef(it, 0, (length * sec).toLong()) },
    )

    private val project = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        media = listOf(
            media("guitar", "lisbon-guitar.mp3", MediaKind.Audio),
            // Recorded in Clipra (#41), so in the voice colours.
            media("voice", "voiceover.m4a", MediaKind.Audio).copy(recorded = true),
            media("sunset", "sunset.mp4", MediaKind.Video),
            media("tram", "tram.mp4", MediaKind.Video),
            media("stamp", "stamp.png", MediaKind.Photo),
            media("alfama", "alfama.mp4", MediaKind.Video),
        ),
        layers = listOf(
            Layer("L1", clips = listOf(clip("guitar", ClipType.Audio, 0.0, 42.0, "guitar"))),
            Layer("L2", clips = listOf(clip("voice", ClipType.Audio, 16.0, 10.0, "voice"))),
            Layer(
                "L3",
                clips = listOf(
                    clip("sunset", ClipType.Video, 0.0, 9.2, "sunset"),
                    clip("tram", ClipType.Video, 9.2, 4.0, "tram"),
                ),
            ),
            Layer(
                "L4",
                clips = listOf(
                    clip("stamp", ClipType.Photo, 0.0, 3.5, "stamp"),
                    clip("alfama", ClipType.Video, 5.0, 3.5, "alfama"),
                ),
            ),
            Layer(
                "L5",
                clips = listOf(
                    clip("day-one", ClipType.Text, 6.0, 3.0).copy(text = TextSpec("Day one")),
                ),
            ),
            Layer(
                "L6",
                clips = listOf(
                    clip(
                        "cap",
                        ClipType.Caption,
                        6.0,
                        3.5,
                    ).copy(text = TextSpec("We finally made it")),
                ),
            ),
        ),
        // The caption moves and gets cut with the clip it was heard in, as on the board.
        links = listOf(LinkGroup("heard", listOf("sunset", "cap"))),
    )

    private val noop = EditorCallbacks(
        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {}, onRedo = {},
        onPickVisual = {}, onPickAudio = {}, onPickReplacement = {}, onSplit = {}, onDuplicate = {},
        onDelete = {
        }, onFreeze = {}, onExtract = {}, onLayers = {}, onCrop = {}, onDismissMessage = {},
        timeline = TimelineActions({}, {}, {}, { _, _, _ -> }, { _, _, _ -> }, {}),
    )

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    /** With the system font at 200% (#75), Export, play and the clip tools stay on screen. */
    @Test
    fun editorWithLargeFonts() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                ClipraTheme {
                    EditorScreen(
                        state = EditorUiState(
                            project = project,
                            loaded = true,
                            selectedClipId = "sunset",
                            playheadUs = 7_120_000,
                        ),
                        playing = false,
                        callbacks = noop,
                        preview = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("export").assertIsDisplayed()
        compose.onNodeWithTag("play").assertIsDisplayed()
        compose.onNodeWithTag("clip-tools").assertIsDisplayed()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    fun editorWithASelectedClip() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        canUndo = true,
                        selectedClipId = "sunset",
                        playheadUs = 7_120_000,
                    ),
                    playing = false,
                    callbacks = noop,
                    preview = {},
                )
            }
        }
        compose.onNodeWithTag("clip-tools").assertExists()
        compose.onNodeWithTag("undo").assertIsEnabled()
        compose.onNodeWithTag("redo").assertIsNotEnabled()
        compose.onNodeWithTag("timecode").assertExists()
        // TalkBack: type, name, duration and layer, then "selected" from the state.
        compose.onNodeWithContentDescription("Video sunset.mp4, 9.2s, layer L3")
            .assertIsSelected()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** The design state in Polish, to see that every label fits (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun editorWithASelectedClipInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        canUndo = true,
                        selectedClipId = "sunset",
                        playheadUs = 7_120_000,
                    ),
                    playing = false,
                    callbacks = noop,
                    preview = {},
                )
            }
        }
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** On a short lane the duration badge follows the clip's name instead of covering it. */
    @Test
    fun editorWithASelectedVoiceover() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = "voice",
                        playheadUs = 18_000_000,
                    ),
                    playing = false,
                    callbacks = noop,
                    preview = {},
                )
            }
        }
        val name = compose.onNodeWithText("voiceover.m4a", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val badge = compose.onNodeWithText("10.0s", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(badge.left >= name.right)
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /**
     * Gone originals (#213): tram.mp4 still plays from its proxy, so it keeps its filmstrip and
     * says its original is missing; alfama.mp4 and stamp.png have nothing left to play.
     */
    private fun showMissingOriginals(callbacks: EditorCallbacks = noop) {
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = "tram",
                        playheadUs = 7_120_000,
                        missingMedia = setOf("tram", "alfama", "stamp"),
                        previewOnlyMedia = setOf("tram"),
                    ),
                    playing = false,
                    callbacks = callbacks,
                    preview = {},
                    filmstrip = { clip, width, height ->
                        Box(
                            Modifier
                                .size(width.dp, height.dp)
                                .background(ClipraTheme.colors.borderStrong)
                                .testTag("filmstrip:${clip.id}"),
                        )
                    },
                )
            }
        }
    }

    @Test
    fun editorWithAMissingOriginal() {
        Locale.setDefault(Locale.US)
        showMissingOriginals()
        compose.onNodeWithText("Original missing", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription(
            "Video tram.mp4, 4.0s, layer L3, Original missing: the export leaves it out",
        ).assertIsSelected()
        compose.onNodeWithContentDescription("Video alfama.mp4, 3.5s, layer L4, Missing media")
            .assertExists()
        compose.onNodeWithTag("filmstrip:tram", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("filmstrip:sunset", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("filmstrip:alfama", useUnmergedTree = true).assertDoesNotExist()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun editorWithAMissingOriginalInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        showMissingOriginals()
        compose.onNodeWithText("Brak oryginału", useUnmergedTree = true).assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** After a cache clear (#217), the header says the proxies are being made until they are. */
    private fun showHeader(making: () -> Boolean) {
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        makingProxies = making(),
                    ),
                    playing = false,
                    callbacks = noop,
                    preview = {},
                )
            }
        }
    }

    @Test
    fun theHeaderSaysWhileProxiesAreMade() {
        Locale.setDefault(Locale.US)
        var making by mutableStateOf(true)
        showHeader { making }
        compose.onNodeWithText("fps · making proxies", substring = true).assertExists()

        making = false
        compose.onNodeWithText("fps · proxies", substring = true).assertExists()
        compose.onNodeWithText("making proxies", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun theHeaderSaysWhileProxiesAreMadeInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        showHeader { true }
        compose.onNodeWithText("fps · tworzenie proxy", substring = true).assertExists()
    }

    /**
     * The header on narrow phones and at larger fonts, while proxies are made too (#391): no text
     * cut, and the line ends with the proxies' state. The project's name is the user's and may be
     * shortened.
     */
    @Test
    fun theHeaderFitsNarrowPhones() {
        Locale.setDefault(Locale.US)
        val problems = headerAtEachSize(ready = "· proxies", making = "· making proxies")
        assertEquals(emptyList<String>(), problems)
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun theHeaderFitsNarrowPhonesInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        val problems = headerAtEachSize(ready = "· proxy", making = "· tworzenie proxy")
        assertEquals(emptyList<String>(), problems)
    }

    /**
     * What is wrong with the header at 360, 390 and 412 dp, each at 100, 115 and 130%, with the
     * proxies ready and while they are made.
     */
    private fun headerAtEachSize(ready: String, making: String): List<String> {
        var width by mutableStateOf(390.dp)
        var fontScale by mutableFloatStateOf(1f)
        var makingProxies by mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(width).fillMaxHeight()) {
                        EditorScreen(
                            state = EditorUiState(
                                project = project,
                                loaded = true,
                                makingProxies = makingProxies,
                            ),
                            playing = false,
                            callbacks = noop,
                            preview = {},
                        )
                    }
                }
            }
        }
        val rows = listOf(360, 390, 412).flatMap { dp ->
            listOf(1f, 1.15f, 1.3f).flatMap { scale ->
                listOf(false, true).map { Triple(dp, scale, it) }
            }
        }
        return rows.flatMap { (dp, scale, proxies) ->
            width = dp.dp
            fontScale = scale
            makingProxies = proxies
            compose.waitForIdle()
            val row = "$dp dp at ${(scale * 100).roundToInt()}%" +
                if (proxies) " making proxies" else ""
            val line = compose.onNode(
                hasText("fps", substring = true) and hasAnyAncestor(hasTestTag("header")),
                useUnmergedTree = true,
            ).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
            val state = if (proxies) making else ready
            val cut = compose.textsCut(within = "header").filterNot { it == project.name }
            cut.map { "$row: $it" } +
                listOfNotNull("$row: \"$line\" lacks \"$state\"".takeIf { !line.endsWith(state) })
        }
    }

    /**
     * Media the photo picker handed over under a number (#215), named by its kind and date taken,
     * or by its kind alone without a date. TalkBack says the type once.
     */
    private fun showPickerNames(sunset: String, tram: String, stamp: String) {
        val picked = project.copy(
            media = project.media.map {
                when (it.id) {
                    "sunset" -> it.copy(displayName = sunset)
                    "tram" -> it.copy(displayName = tram)
                    "stamp" -> it.copy(displayName = stamp)
                    else -> it
                }
            },
        )
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = picked,
                        loaded = true,
                        selectedClipId = "sunset",
                        playheadUs = 7_120_000,
                    ),
                    playing = false,
                    callbacks = noop,
                    preview = {},
                )
            }
        }
    }

    @Test
    fun clipsNamedByWhenTheyWereTaken() {
        Locale.setDefault(Locale.US)
        showPickerNames("Video · 5 Nov 2026, 15:30", "Video", "Photo · 5 Nov 2026, 15:32")
        compose.onNodeWithContentDescription("Video · 5 Nov 2026, 15:30, 9.2s, layer L3")
            .assertIsSelected()
        compose.onNodeWithContentDescription("Video, 4.0s, layer L3").assertExists()
        compose.onNodeWithContentDescription("Photo · 5 Nov 2026, 15:32, 3.5s, layer L4")
            .assertExists()
        // A file's own name still follows the type.
        compose.onNodeWithContentDescription("Video alfama.mp4, 3.5s, layer L4").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun clipsNamedByWhenTheyWereTakenInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        showPickerNames("Film · 5 lis 2026, 15:30", "Film", "Zdjęcie · 5 lis 2026, 15:32")
        compose.onNodeWithContentDescription("Film · 5 lis 2026, 15:30, 9,2s, warstwa L3")
            .assertIsSelected()
        compose.onNodeWithContentDescription("Film, 4,0s, warstwa L3").assertExists()
        compose.onNodeWithContentDescription("Zdjęcie · 5 lis 2026, 15:32, 3,5s, warstwa L4")
            .assertExists()
    }

    /** The label of a clip whose media is missing opens the Missing media sheet (#216). */
    @Test
    fun tappingAMissingClipsLabelAsksToFindItsFile() {
        Locale.setDefault(Locale.US)
        val tapped = mutableListOf<String>()
        showMissingOriginals(
            EditorCallbacks(
                onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                onSplit = {}, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                onLayers = {}, onCrop = {}, onDismissMessage = {},
                timeline = TimelineActions(
                    {},
                    {},
                    {},
                    { _, _, _ -> },
                    { _, _, _ -> },
                    {},
                    onMissing = { tapped += it },
                ),
            ),
        )

        compose.onNodeWithTag("missing-label:alfama", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("missing-label:tram", useUnmergedTree = true).performClick()
        assertEquals(listOf("alfama", "tram"), tapped)
        // Clips whose media is in place have no such label.
        compose.onNodeWithTag("missing-label:sunset", useUnmergedTree = true).assertDoesNotExist()
    }

    /**
     * The project's name in the header is a button (#421) with a pencil after it, which stays
     * whole and beside Export after a name too long for the header. TalkBack says what it does.
     */
    @Test
    fun theProjectsNameAsksToRenameIt() {
        Locale.setDefault(Locale.US)
        var asked = 0
        val long = "Lisbon weekend with Ana, Tomek and the tram that never came"
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(project = project.copy(name = long), loaded = true),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {}, onDuplicate = {}, onDelete = {}, onFreeze = {},
                        onExtract = {}, onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({}, {}, {}, { _, _, _ -> }, { _, _, _ -> }, {}),
                        onRename = { asked++ },
                    ),
                    preview = {},
                )
            }
        }
        val name = compose.onNodeWithTag("header-title")
        name.assertHeightIsAtLeast(48.dp).assertTextContains(long)
        assertEquals(
            "Rename project",
            name.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        val pencil = compose.onNodeWithTag("header-title-edit", useUnmergedTree = true)
        pencil.assertIsDisplayed().assertWidthIsEqualTo(16.dp)
        val export = compose.onNodeWithTag("export").getUnclippedBoundsInRoot()
        assertTrue(pencil.getUnclippedBoundsInRoot().right <= export.left)

        name.performClick()
        assertEquals(1, asked)
    }

    @Test
    fun selectingAClipSwapsTheTools() {
        var selected by mutableStateOf<String?>(null)
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = selected,
                    ),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {
                        }, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                        onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({
                        }, {}, { selected = it }, { _, _, _ -> }, { _, _, _ -> }, {}),
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithTag("main-tools").assertExists()
        compose.onNodeWithTag("clip:sunset").performClick()
        assertEquals("sunset", selected)
        compose.onNodeWithTag("clip-tools").assertExists()
    }

    private val cuts = listOf("quick-cut-left", "quick-split", "quick-cut-right")
    private val frameSteps = listOf("previous-frame", "next-frame")

    private fun showQuickActions(state: () -> EditorUiState, callbacks: EditorCallbacks = noop) {
        compose.setContent {
            ClipraTheme {
                EditorScreen(state = state(), playing = false, callbacks = callbacks, preview = {})
            }
        }
    }

    /** The quick actions (#293) are there with a selected clip, and not with the voiceover. */
    @Test
    fun theQuickActionsFollowTheSelection() {
        var state by mutableStateOf(EditorUiState(project = project, loaded = true))
        showQuickActions({ state })
        compose.onNodeWithTag("quick-actions").assertDoesNotExist()

        state = state.copy(selectedClipId = "sunset", playheadUs = 7_120_000)
        compose.onNodeWithTag("quick-actions").assertIsDisplayed()
        compose.onNodeWithTag("clip-tools").assertIsDisplayed()

        state = state.copy(voiceover = VoiceoverState())
        compose.onNodeWithTag("quick-actions").assertDoesNotExist()

        state = state.copy(voiceover = null, selectedClipId = null)
        compose.onNodeWithTag("quick-actions").assertDoesNotExist()
    }

    /**
     * The cuts need the playhead a frame inside the clip, as Split does (#293); Layer order needs
     * a second layer. Delete always works.
     */
    @Test
    fun theQuickActionsAreOffWhereTheyCanDoNothing() {
        var state by mutableStateOf(
            EditorUiState(
                project = project,
                loaded = true,
                selectedClipId = "sunset",
                playheadUs = 7_120_000,
            ),
        )
        showQuickActions({ state })
        cuts.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
        compose.onNodeWithTag("quick-layer-order").assertIsEnabled()
        compose.onNodeWithTag("quick-delete").assertIsEnabled()

        // tram is at 9.2-13.2 s, so 7.12 s is outside it.
        state = state.copy(selectedClipId = "tram")
        cuts.forEach { compose.onNodeWithTag(it).assertIsNotEnabled() }
        frameSteps.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
        compose.onNodeWithTag("quick-delete").assertIsEnabled()

        // Less than a frame before its end.
        val end = project.findClip("tram")!!.second.endUs
        state = state.copy(playheadUs = end - MIN_CLIP_US + 1)
        cuts.forEach { compose.onNodeWithTag(it).assertIsNotEnabled() }
        frameSteps.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
        state = state.copy(playheadUs = end - MIN_CLIP_US)
        cuts.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
        // At either end of the project a step changes nothing, and both stay on.
        state = state.copy(playheadUs = 0)
        frameSteps.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
        state = state.copy(playheadUs = project.durationUs)
        frameSteps.forEach { compose.onNodeWithTag(it).assertIsEnabled() }

        val oneLayer = project.copy(layers = listOf(project.layers[2]), links = emptyList())
        state = state.copy(project = oneLayer, selectedClipId = "sunset", playheadUs = 7_120_000)
        compose.onNodeWithTag("quick-layer-order").assertIsNotEnabled()
        cuts.forEach { compose.onNodeWithTag(it).assertIsEnabled() }
    }

    /** Each quick action calls its own callback, named for TalkBack (#293). */
    @Test
    fun eachQuickActionCallsItsCallback() {
        Locale.setDefault(Locale.US)
        val calls = mutableListOf<String>()
        showQuickActions(
            {
                EditorUiState(
                    project = project,
                    loaded = true,
                    selectedClipId = "sunset",
                    playheadUs = 7_120_000,
                )
            },
            EditorCallbacks(
                onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                onSplit = { calls += "split" }, onDuplicate = {}, onDelete = { calls += "delete" },
                onFreeze = {}, onExtract = {}, onLayers = {}, onCrop = {}, onDismissMessage = {},
                timeline = noop.timeline,
                onCutLeft = { calls += "cut left" },
                onCutRight = { calls += "cut right" },
                onStepFrame = { calls += "frame:$it" },
                onMoveLayer = { layer, to -> calls += "move $layer to $to" },
            ),
        )

        compose.onNodeWithTag("previous-frame").assertContentDescriptionEquals("Previous frame")
            .performClick()
        compose.onNodeWithContentDescription("Cut left: remove the part before the playhead")
            .performClick()
        compose.onNodeWithTag("quick-split").assertContentDescriptionEquals("Split").performClick()
        compose.onNodeWithContentDescription("Cut right: remove the part after the playhead")
            .performClick()
        compose.onNodeWithTag("next-frame").assertContentDescriptionEquals("Next frame")
            .performClick()
        compose.onNodeWithTag("quick-delete").assertContentDescriptionEquals("Delete")
            .performClick()
        // sunset is on L3, so its layer can go either way: to L4 (index 3) or L2 (index 1).
        compose.onNodeWithContentDescription("Layer order").performClick()
        compose.onNodeWithText("Move layer up").performClick()
        compose.onNodeWithContentDescription("Layer order").performClick()
        compose.onNodeWithText("Move layer down").performClick()
        assertEquals(
            listOf(
                "frame:false",
                "cut left",
                "split",
                "cut right",
                "frame:true",
                "delete",
                "move L3 to 3",
                "move L3 to 1",
            ),
            calls,
        )
    }

    /** The top layer's clip can only go down, and L1's only up (#293). */
    @Test
    fun layerOrderOffersTheWaysThereAre() {
        var selected by mutableStateOf("cap")
        showQuickActions({
            EditorUiState(project = project, loaded = true, selectedClipId = selected)
        })
        compose.onNodeWithTag("quick-layer-order").performClick()
        compose.onNodeWithTag("quick-layer-up").assertIsNotEnabled()
        compose.onNodeWithTag("quick-layer-down").assertIsEnabled().performClick()

        selected = "guitar"
        compose.onNodeWithTag("quick-layer-order").performClick()
        compose.onNodeWithTag("quick-layer-up").assertIsEnabled()
        compose.onNodeWithTag("quick-layer-down").assertIsNotEnabled()
    }

    /** Closing the clip tools opens the main tools at their start, not where they were left (#295). */
    @Test
    fun toolStripOpensAtAddAfterTheClipTools() {
        var selected by mutableStateOf<String?>("sunset")
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = selected,
                    ),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {
                        }, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                        onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({
                        }, {}, { selected = it }, { _, _, _ -> }, { _, _, _ -> }, {}),
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithText("Delete").performScrollTo()
        compose.onNodeWithText("Split").assertIsNotDisplayed()
        compose.onNodeWithContentDescription("Close clip tools").performClick()
        compose.onNodeWithText("Add").assertIsDisplayed()
    }

    /** Selecting a clip opens the clip tools at their start, not where they were left (#295). */
    @Test
    fun toolStripOpensAtSplitAfterTheMainTools() {
        var selected by mutableStateOf<String?>(null)
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = selected,
                    ),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {
                        }, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                        onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({
                        }, {}, { selected = it }, { _, _, _ -> }, { _, _, _ -> }, {}),
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithText("Masks").performScrollTo()
        compose.onNodeWithText("Add").assertIsNotDisplayed()
        compose.onNodeWithTag("clip:sunset").performClick()
        compose.onNodeWithText("Split").assertIsDisplayed()
    }

    /** The clip tools open at their start again, even after being scrolled before (#295). */
    @Test
    fun toolStripOpensAtSplitAfterReselectingTheClip() {
        var selected by mutableStateOf<String?>("sunset")
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = selected,
                    ),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {
                        }, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                        onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({
                        }, {}, { selected = it }, { _, _, _ -> }, { _, _, _ -> }, {}),
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithText("Delete").performScrollTo()
        compose.onNodeWithText("Split").assertIsNotDisplayed()
        compose.onNodeWithContentDescription("Close clip tools").performClick()
        compose.onNodeWithTag("clip:sunset").performClick()
        compose.onNodeWithText("Split").assertIsDisplayed()
    }

    /** The main tools open at their start again, even after being scrolled before (#295). */
    @Test
    fun toolStripOpensAtAddAfterClosingTheClipTools() {
        var selected by mutableStateOf<String?>(null)
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        selectedClipId = selected,
                    ),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {
                        }, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                        onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = TimelineActions({
                        }, {}, { selected = it }, { _, _, _ -> }, { _, _, _ -> }, {}),
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithText("Masks").performScrollTo()
        compose.onNodeWithText("Add").assertIsNotDisplayed()
        compose.onNodeWithTag("clip:sunset").performClick()
        compose.onNodeWithContentDescription("Close clip tools").performClick()
        compose.onNodeWithText("Add").assertIsDisplayed()
    }

    private fun showVoiceover(panel: VoiceoverState, actions: VoiceoverActions? = null) {
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(
                        project = project,
                        loaded = true,
                        playheadUs = 16_000_000,
                        voiceover = panel,
                    ),
                    playing = panel.recording,
                    callbacks = actions?.let {
                        EditorCallbacks(
                            onClose = {}, onExport = {}, onTool = {}, onPlayPause = {},
                            onUndo = {}, onRedo = {}, onPickVisual = {}, onPickAudio = {},
                            onPickReplacement = {}, onSplit = {}, onDuplicate = {},
                            onDelete = {}, onFreeze = {}, onExtract = {}, onLayers = {},
                            onCrop = {}, onDismissMessage = {},
                            timeline = noop.timeline,
                            voiceover = it,
                        )
                    } ?: noop,
                    preview = {},
                )
            }
        }
    }

    /** A meter's worth of speech-like levels, in dBFS. */
    private val levels = List(40) { -42f + 30f * kotlin.math.abs(kotlin.math.sin(it * 0.45f)) }

    /** Voiceover (#41): Record voiceover from the Add menu opens the panel in place of the tools. */
    @Test
    fun addRecordsAVoiceover() {
        var opened = 0
        compose.setContent {
            ClipraTheme {
                EditorScreen(
                    state = EditorUiState(project = project, loaded = true),
                    playing = false,
                    callbacks = EditorCallbacks(
                        onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                        onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                        onSplit = {}, onDuplicate = {}, onDelete = {}, onFreeze = {},
                        onExtract = {}, onLayers = {}, onCrop = {}, onDismissMessage = {},
                        timeline = noop.timeline,
                        onVoiceover = { opened++ },
                    ),
                    preview = {},
                )
            }
        }
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithTag("add-voiceover").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun voiceoverReady() {
        Locale.setDefault(Locale.US)
        var recorded = 0
        var closed = 0
        showVoiceover(
            VoiceoverState(),
            VoiceoverActions(onRecord = { recorded++ }, onStop = {}, onDiscard = {}, onClose = {
                closed++
            }),
        )
        compose.onNodeWithTag("main-tools").assertDoesNotExist()
        compose.onNodeWithText(
            "Recording lands on the first free layer at the playhead. Cleanup runs offline " +
                "while you keep editing.",
        ).assertExists()
        // TalkBack calls the recorded voiceover by what it is.
        compose.onNodeWithContentDescription("Voiceover voiceover.m4a, 10.0s, layer L2")
            .assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
        compose.onNodeWithTag("voiceover-record").performClick()
        compose.onNodeWithTag("voiceover-close").performClick()
        assertEquals(1, recorded)
        assertEquals(1, closed)
    }

    @Test
    fun voiceoverRecording() {
        Locale.setDefault(Locale.US)
        var stopped = 0
        var discarded = 0
        showVoiceover(
            VoiceoverState(recording = true, elapsedUs = 4_200_000, levels = levels),
            VoiceoverActions(
                onRecord = {},
                onStop = { stopped++ },
                onDiscard = { discarded++ },
                onClose = {},
            ),
        )
        compose.onNodeWithTag("voiceover-time").assertTextEquals("00:04.20")
        compose.onNodeWithContentDescription("Level ${levels.last().roundToInt()} dB")
            .assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
        compose.onNodeWithTag("voiceover-stop").performClick()
        compose.onNodeWithTag("voiceover-discard").performClick()
        assertEquals(1, stopped)
        assertEquals(1, discarded)
    }

    /** Every voiceover label fits in Polish (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun voiceoverRecordingInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        showVoiceover(VoiceoverState(recording = true, elapsedUs = 4_200_000, levels = levels))
        compose.onNodeWithText("Zatrzymaj").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun voiceoverReadyInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        showVoiceover(VoiceoverState())
        compose.onNodeWithText("Nagraj lektora").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** The labels of a tool strip's tools, in their order. */
    private fun toolLabels(strip: String): List<String> =
        compose.onAllNodes(hasAnyAncestor(hasTestTag(strip)) and hasClickAction())
            .fetchSemanticsNodes()
            .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString() }

    /** The labels from [first] on, [count] of them. */
    private fun List<String>.from(first: String, count: Int): List<String> =
        drop(indexOf(first)).take(count)

    /**
     * Copy and Cut follow Duplicate in the clip tools (#340). Paste is there, and after Add in
     * the main tools, only while a clip is copied: the strips have no disabled state. Each tool
     * calls its own callback.
     */
    @Test
    fun copyCutAndPasteFollowDuplicateAndPasteWaitsForACopy() {
        Locale.setDefault(Locale.US)
        val calls = mutableListOf<String>()
        var state by mutableStateOf(EditorUiState(project = project, loaded = true))
        showQuickActions(
            { state },
            EditorCallbacks(
                onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {},
                onRedo = {}, onPickVisual = {}, onPickAudio = {}, onPickReplacement = {},
                onSplit = {}, onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
                onLayers = {}, onCrop = {}, onDismissMessage = {},
                timeline = noop.timeline,
                onCopy = { calls += "copy" },
                onCut = { calls += "cut" },
                onPaste = { calls += "paste" },
            ),
        )
        assertEquals(listOf("Add", "Audio"), toolLabels("main-tools").take(2))
        compose.onNodeWithText("Paste").assertDoesNotExist()

        state = state.copy(selectedClipId = "sunset")
        assertEquals(
            listOf("Duplicate", "Copy", "Cut", "Delete"),
            toolLabels("clip-tools").from("Duplicate", 4),
        )
        compose.onNodeWithText("Paste").assertDoesNotExist()
        compose.onNodeWithText("Copy").performScrollTo().performClick()
        compose.onNodeWithText("Cut").performScrollTo().performClick()

        state = state.copy(canPaste = true)
        assertEquals(
            listOf("Duplicate", "Copy", "Cut", "Paste", "Delete"),
            toolLabels("clip-tools").from("Duplicate", 5),
        )
        compose.onNodeWithText("Paste").performScrollTo().performClick()

        state = state.copy(selectedClipId = null)
        assertEquals(listOf("Add", "Paste", "Audio"), toolLabels("main-tools").take(3))
        compose.onNodeWithText("Paste").performClick()
        assertEquals(listOf("copy", "cut", "paste", "paste"), calls)
    }

    /**
     * The transport on a narrow phone and with large fonts (#354): no text broken or cut, the
     * timecode always shown, nothing over anything else, and Play in the middle.
     */
    @Test
    fun theTransportFitsNarrowPhones() {
        Locale.setDefault(Locale.US)
        assertEquals(emptyList<String>(), transportAtEachSize())
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun theTransportFitsNarrowPhonesInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals(emptyList<String>(), transportAtEachSize())
    }

    /** What is wrong with the transport at 360 and 390 dp, each at 100, 130 and 200%. */
    private fun transportAtEachSize(): List<String> {
        var width by mutableStateOf(390.dp)
        var fontScale by mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(width).fillMaxHeight()) {
                        EditorScreen(
                            state = EditorUiState(
                                project = project,
                                loaded = true,
                                selectedClipId = "sunset",
                                playheadUs = 7_120_000,
                            ),
                            playing = false,
                            callbacks = noop,
                            preview = {},
                        )
                    }
                }
            }
        }
        val rows = listOf(360, 390).flatMap { dp -> listOf(1f, 1.3f, 2f).map { dp to it } }
        return rows.flatMap { (dp, scale) ->
            width = dp.dp
            fontScale = scale
            compose.waitForIdle()
            val problems = compose.transportProblems(
                within = "transport",
                fullSize = mapOf(
                    "play" to 44.dp,
                    "undo" to 48.dp,
                    "redo" to 48.dp,
                    "keyframe" to 48.dp,
                ),
            )
            val row = compose.onNodeWithTag("transport").getUnclippedBoundsInRoot()
            val play = compose.onNodeWithTag("play").getUnclippedBoundsInRoot()
            val off = (play.left + play.right - row.left - row.right) / 2
            val centred = if (abs(off.value) >
                0.5f
            ) {
                listOf("play $off off the middle")
            } else {
                listOf()
            }
            (problems + centred).map { "$dp dp at ${(scale * 100).roundToInt()}%: $it" }
        }
    }

    /**
     * The tool strips' labels stay whole at 360 dp, at 100, 115 and 130% (#388): the main tools
     * with nothing selected, and the clip tools of a video and of a sound. Each label also keeps
     * 2 dp clear of its 60 dp tool's sides, so that neighbours never touch.
     */
    @Test
    fun theToolStripsFitANarrowPhone() {
        Locale.setDefault(Locale.US)
        assertEquals(emptyList<String>(), stripsAtEachSize())
    }

    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun theToolStripsFitANarrowPhoneInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals(emptyList<String>(), stripsAtEachSize())
    }

    /** The cut labels of the strip shown, for each selection and font scale, one line each. */
    private fun stripsAtEachSize(): List<String> {
        var selected by mutableStateOf<String?>(null)
        var fontScale by mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(360.dp).fillMaxHeight()) {
                        EditorScreen(
                            state = EditorUiState(
                                project = project,
                                loaded = true,
                                selectedClipId = selected,
                                playheadUs = 7_120_000,
                            ),
                            playing = false,
                            callbacks = noop,
                            preview = {},
                        )
                    }
                }
            }
        }
        return listOf(null, "sunset", "guitar").flatMap { clip ->
            listOf(1f, 1.15f, 1.3f).flatMap { scale ->
                selected = clip
                fontScale = scale
                compose.waitForIdle()
                val strip = if (clip == null) "main-tools" else "clip-tools"
                val row = "${clip ?: "nothing"} at ${(scale * 100).roundToInt()}%"
                val density = compose.density.density
                val wide = compose.onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and
                        hasAnyAncestor(hasTestTag(strip)),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().flatMap { node ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    layouts
                }.filter { (it.getLineRight(0) - it.getLineLeft(0)) / density > 56.5f }
                    .map { "$row: ${it.layoutInput.text.text} wider than 56 dp" }
                compose.textsCut(within = strip).map { "$row: $it" } + wide
            }
        }
    }
}
