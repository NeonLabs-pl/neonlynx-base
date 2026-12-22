package tech.idct.clipra.feature.editor.tablet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.model.AspectRatio
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.ClipType
import tech.idct.clipra.core.model.ColorGrade
import tech.idct.clipra.core.model.Effect
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.Layer
import tech.idct.clipra.core.model.MediaAsset
import tech.idct.clipra.core.model.MediaKind
import tech.idct.clipra.core.model.MediaRef
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Resolution
import tech.idct.clipra.core.model.TextSpec
import tech.idct.clipra.feature.editor.EditorCallbacks
import tech.idct.clipra.feature.editor.EditorTool
import tech.idct.clipra.feature.editor.EditorUiState
import tech.idct.clipra.feature.editor.textsCut
import tech.idct.clipra.feature.editor.timeline.LayerHeaderActions
import tech.idct.clipra.feature.editor.timeline.TimelineActions
import tech.idct.clipra.feature.editor.transportProblems
import java.util.Locale
import kotlin.math.roundToInt

/** The tablet editor (#69) with the design's Lisbon weekend (design/screens/tablet). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class TabletEditorScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val sec = 1_000_000L

    private fun media(id: String, name: String, kind: MediaKind, seconds: Long = 60) = MediaAsset(
        id,
        "content://$id",
        kind,
        name,
        durationUs = seconds * sec,
        width = 1920,
        height = 1080,
        hasAudio = kind != MediaKind.Photo,
    )

    private fun clip(id: String, type: ClipType, start: Double, length: Double, media: String?) =
        Clip(
            id = id,
            type = type,
            startUs = (start * sec).toLong(),
            durationUs = (length * sec).toLong(),
            source = media?.let { MediaRef(it, 0, (length * sec).toLong()) },
        )

    private val project = Project(
        id = "lisbon",
        name = "Lisbon weekend",
        format = Format(ratio = AspectRatio.Landscape16x9, resolution = Resolution.UHD),
        media = listOf(
            media("sunset", "sunset.mp4", MediaKind.Video, 9),
            media("tram", "tram.mp4", MediaKind.Video, 6),
            media("sintra", "sintra.mp4", MediaKind.Video, 12),
            media("stamp", "stamp.png", MediaKind.Photo),
            media("alfama", "alfama.mp4", MediaKind.Video, 21),
            media("voice", "voiceover.m4a", MediaKind.Audio, 9).copy(recorded = true),
            media("guitar", "lisbon-guitar.mp3", MediaKind.Audio, 42),
        ),
        layers = listOf(
            Layer("L1", clips = listOf(clip("guitar", ClipType.Audio, 0.0, 42.0, "guitar"))),
            Layer("L2", clips = listOf(clip("voice", ClipType.Audio, 16.0, 9.0, "voice"))),
            Layer(
                "L3",
                clips = listOf(
                    clip("sunset", ClipType.Video, 0.0, 9.2, "sunset").copy(
                        effects = listOf(Effect("cinematic"), Effect("mosaic")),
                    ),
                    clip("tram", ClipType.Video, 9.2, 4.0, "tram"),
                    clip("sintra", ClipType.Video, 18.0, 7.0, "sintra"),
                ),
            ),
            Layer(
                "L4",
                clips = listOf(
                    clip("stamp", ClipType.Photo, 1.0, 3.5, "stamp"),
                    clip("alfama", ClipType.Video, 5.0, 3.5, "alfama"),
                ),
            ),
            Layer(
                "L5",
                clips = listOf(
                    clip("day-one", ClipType.Text, 6.0, 3.0, null).copy(text = TextSpec("Day one")),
                ),
            ),
            Layer(
                "L6",
                clips = listOf(
                    clip("cap", ClipType.Caption, 6.0, 3.5, null)
                        .copy(text = TextSpec("We finally made it to Lisbon")),
                ),
            ),
        ),
    )

    private val calls = mutableListOf<String>()

    private val callbacks = EditorCallbacks(
        onClose = {}, onExport = { calls += "export" }, onTool = { calls += "tool:$it" },
        onPlayPause = {}, onUndo = {}, onRedo = {}, onPickVisual = { calls += "import" },
        onPickAudio = {}, onPickReplacement = {}, onSplit = { calls += "split" },
        onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = { calls += "detach" },
        onLayers = {}, onCrop = {}, onDismissMessage = {},
        timeline = TimelineActions({}, {}, {}, { _, _, _ -> }, { _, _, _ -> }, {}),
        onStepFrame = { calls += "frame:$it" },
    )

    private val actions = TabletEditorActions(
        onAddMedia = { calls += "add:$it" },
        onSnap = { calls += "snap:$it" },
        onRipple = {},
        onAddLayer = {},
        onStabilize = { calls += "stabilize" },
        layers = LayerHeaderActions(
            onHidden = { id, hidden -> calls += "hidden:$id:$hidden" },
            onMuted = { _, _ -> },
            onLocked = { _, _ -> },
        ),
        inspector = InspectorActions(
            onTransform = { _, _ -> },
            onBlend = { _, _, _ -> },
            onColor = { _, grade -> calls += "color:${grade?.lut}" },
            onAutoColor = { calls += "auto" },
            onPasteColor = {},
            onAudio = { _, _ -> },
            onNormalize = { _, on -> calls += "normalize:$on" },
            onSpeed = { _, _ -> },
            onAnimation = { _, _ -> },
            effectName = { type -> type.replaceFirstChar { it.uppercase() } },
        ),
    )

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    private var state by mutableStateOf(
        EditorUiState(
            project = project,
            loaded = true,
            selectedClipId = "sunset",
            playheadUs = 7_120_000,
            canUndo = true,
        ),
    )

    /** The width of the screen and the font's scale, for the rows at each size (#354). */
    private var width by mutableStateOf(1280.dp)
    private var fontScale by mutableFloatStateOf(1f)

    private fun show() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme {
                TabletEditorScreen(
                    state = state,
                    playing = false,
                    callbacks = callbacks,
                    actions = actions,
                    preview = {},
                )
            }
        }
    }

    @Test
    fun theEditorWithAClipSelected() {
        show()
        compose.onNodeWithText("Lisbon weekend").assertExists()
        compose.onNodeWithText("16:9 · 4K").assertExists()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNodeWithText("Cinematic").assertExists()
        compose.onNodeWithTag("layer-header:L3").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onNodeWithTag("bin:tram.mp4").performClick()
        compose.onNodeWithTag("tool:Stabilize").performClick()
        compose.onNodeWithTag("snap").performClick()
        compose.onNodeWithTag("previous-frame").assertContentDescriptionEquals("Previous frame")
            .performClick()
        compose.onNodeWithTag("next-frame").assertContentDescriptionEquals("Next frame")
            .performClick()
        compose.onNodeWithTag("layer-header:L6").assertExists()
        assertEquals(
            listOf("add:tram", "stabilize", "snap:false", "frame:false", "frame:true"),
            calls,
        )
    }

    /** After a cache clear (#217), the header says the proxies are being made until they are. */
    @Test
    fun theHeaderSaysWhileProxiesAreMade() {
        state = state.copy(makingProxies = true)
        show()
        compose.onNodeWithText("fps · making proxies · auto-saved", substring = true)
            .assertExists()
    }

    /** The header's texts stay whole at every tablet width, while proxies are made too (#379). */
    @Test
    fun theHeaderFitsEveryTabletWidth() {
        Locale.setDefault(Locale.US)
        assertEquals(emptyList<String>(), headerAtEachWidth("auto-saved"))
    }

    @Test
    @Config(qualifiers = "pl-w1280dp-h800dp-land-mdpi")
    fun theHeaderFitsEveryTabletWidthInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals(emptyList<String>(), headerAtEachWidth("zapis automatyczny"))
    }

    /** What is wrong with the header's texts at each width the issue measured, one line each. */
    private fun headerAtEachWidth(lastPart: String): List<String> {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(width).fillMaxHeight()) {
                        TabletEditorScreen(
                            state = state,
                            playing = false,
                            callbacks = callbacks,
                            actions = actions,
                            preview = {},
                        )
                    }
                }
            }
        }
        val rows = listOf(840, 960, 1024, 1100, 1199, 1200, 1280).flatMap { dp ->
            listOf(Triple(dp, 1f, false), Triple(dp, 1f, true))
        } + listOf(Triple(840, 1.3f, false), Triple(1280, 1.3f, false), Triple(1280, 1.3f, true))
        return rows.flatMap { (dp, scale, making) ->
            width = dp.dp
            fontScale = scale
            state = state.copy(makingProxies = making)
            compose.waitForIdle()
            val percent = (scale * 100).roundToInt()
            val note = if (making) " making proxies" else ""
            val row = "$dp dp at $percent%$note"
            // From 960 dp the whole line has room: its last part is shown, not only kept whole.
            val line = compose.onNode(
                hasText("×", substring = true) and hasAnyAncestor(hasTestTag("header")),
                useUnmergedTree = true,
            ).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
            val whole = dp >= 960 && scale == 1f && !making
            compose.textsCut(within = "header", oneLine = true).map { "$row: $it" } +
                listOfNotNull(
                    "$row: \"$line\" lacks its last part".takeIf {
                        whole && !line.endsWith(lastPart)
                    },
                )
        }
    }

    @Test
    fun theColorTab() {
        state = state.copy(
            project = project.copy(
                layers = project.layers.map { layer ->
                    layer.copy(
                        clips = layer.clips.map {
                            if (it.id == "sunset") {
                                it.copy(color = ColorGrade(exposure = 10f, contrast = 18f))
                            } else {
                                it
                            }
                        },
                    )
                },
            ),
        )
        show()
        compose.onNodeWithText("Color").performClick()
        compose.onNodeWithText("Grade this clip").assertExists()
        compose.onNodeWithText("+18").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onNodeWithText("Warm film").performScrollTo().performClick()
        compose.onNodeWithTag("color-auto").performScrollTo().performClick()
        assertEquals(listOf("color:builtin:warm_film", "auto"), calls)
    }

    @Test
    fun theAudioTab() {
        show()
        compose.onNode(hasText("Audio") and hasAnyAncestor(hasTestTag("inspector-tabs")))
            .performClick()
        compose.onNodeWithTag("audio-volume").assertExists()
        compose.onRoot().captureRoboImage(roborazziOptions = options)

        compose.onNodeWithTag("audio-normalize").performClick()
        compose.onNodeWithTag("audio-detach").performClick()
        compose.onNodeWithTag("audio-cleanup").performClick()
        assertEquals(listOf("normalize:true", "detach", "tool:Audio"), calls)
    }

    @Test
    fun nothingSelected() {
        state = state.copy(selectedClipId = null)
        show()
        compose.onNodeWithText("Select a clip on the timeline to change it here.").assertExists()
        compose.onNodeWithTag("tool:Split").assertIsNotEnabled()
        compose.onNodeWithText("Gallery").performClick()
        compose.onNodeWithTag("open-gallery").performClick()
        assertEquals(listOf("import"), calls)
    }

    /** Every label fits in Polish (#76). */
    @Test
    @Config(qualifiers = "pl-w1280dp-h800dp-land-mdpi")
    fun theEditorInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        compose.setContent {
            ClipraTheme {
                TabletEditorScreen(
                    state = state,
                    playing = false,
                    callbacks = callbacks,
                    actions = actions,
                    preview = {},
                )
            }
        }
        // The rail and the media bin.
        compose.onAllNodesWithText("Multimedia").assertCountEquals(2)
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /**
     * Copy, Cut and Paste follow Duplicate (#340). Copy and Cut are off with nothing selected,
     * Paste while nothing is copied; each calls its own callback.
     */
    @Test
    fun copyAndCutNeedAClipAndPasteACopy() {
        Locale.setDefault(Locale.US)
        state = state.copy(selectedClipId = null)
        val clipboard = EditorCallbacks(
            onClose = {}, onExport = {}, onTool = {}, onPlayPause = {}, onUndo = {}, onRedo = {},
            onPickVisual = {}, onPickAudio = {}, onPickReplacement = {}, onSplit = {},
            onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {}, onLayers = {},
            onCrop = {}, onDismissMessage = {}, timeline = callbacks.timeline,
            onCopy = { calls += "copy" },
            onCut = { calls += "cut" },
            onPaste = { calls += "paste" },
        )
        compose.setContent {
            ClipraTheme {
                TabletEditorScreen(
                    state = state,
                    playing = false,
                    callbacks = clipboard,
                    actions = actions,
                    preview = {},
                )
            }
        }
        val order = listOf("Duplicate", "Copy", "Cut", "Paste", "Speed").map {
            compose.onNodeWithTag("tool:$it").getUnclippedBoundsInRoot().left
        }
        assertEquals(order.sorted(), order)
        listOf("Copy", "Cut", "Paste").forEach {
            compose.onNodeWithTag("tool:$it").assertIsNotEnabled()
        }

        state = state.copy(selectedClipId = "sunset")
        compose.onNodeWithTag("tool:Copy").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("tool:Cut").assertIsEnabled().performScrollTo().performClick()
        compose.onNodeWithTag("tool:Paste").assertIsNotEnabled()

        state = state.copy(selectedClipId = null, canPaste = true)
        compose.onNodeWithTag("tool:Copy").assertIsNotEnabled()
        compose.onNodeWithTag("tool:Paste").assertIsEnabled().performScrollTo().performClick()
        assertEquals(listOf("copy", "cut", "paste"), calls)
    }

    /**
     * The transport at every tablet width (#354): each control whole at its full size inside the
     * preview pane, the timecode on one line, and every other text whole on one line or not shown.
     */
    @Test
    fun theTransportFitsEveryTabletWidth() {
        Locale.setDefault(Locale.US)
        assertEquals(emptyList<String>(), transportAtEachWidth())
    }

    @Test
    @Config(qualifiers = "pl-w1280dp-h800dp-land-mdpi")
    fun theTransportFitsEveryTabletWidthInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals(emptyList<String>(), transportAtEachWidth())
    }

    /** What is wrong with the transport at each width the issue measured, one line each. */
    private fun transportAtEachWidth(): List<String> {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(width).fillMaxHeight()) {
                        TabletEditorScreen(
                            state = state,
                            playing = false,
                            callbacks = callbacks,
                            actions = actions,
                            preview = {},
                        )
                    }
                }
            }
        }
        // At 200% the Fit readout fits sideways at 1100 dp in English but not in height.
        val rows = listOf(840, 960, 1024, 1100, 1200, 1280).map { it to 1f } +
            listOf(1280 to 1.3f, 1100 to 2f, 1280 to 2f)
        return rows.flatMap { (dp, scale) ->
            width = dp.dp
            fontScale = scale
            compose.waitForIdle()
            val problems = compose.transportProblems(
                within = "preview-pane",
                fullSize = mapOf(
                    "previous-frame" to 48.dp,
                    "play" to 56.dp,
                    "next-frame" to 48.dp,
                    "fullscreen" to 48.dp,
                ),
            )
            problems.map { "$dp dp at ${(scale * 100).roundToInt()}%: $it" }
        }
    }

    /**
     * At 115% and 130% font no text of the screen is cut, on each inspector tab of a video and of a
     * sound, below and above 1200 dp (#388). File names and the clips' own words are the user's
     * and may be shortened; the header has its own test (#379).
     */
    @Test
    fun noTextIsCutAtLargerFonts() {
        Locale.setDefault(Locale.US)
        assertEquals(emptyList<String>(), textsCutAtLargerFonts())
    }

    @Test
    @Config(qualifiers = "pl-w1280dp-h800dp-land-mdpi")
    fun noTextIsCutAtLargerFontsInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        assertEquals(emptyList<String>(), textsCutAtLargerFonts())
    }

    /** The cut texts of each inspector tab, at each width and font scale, one line each. */
    private fun textsCutAtLargerFonts(): List<String> {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    Box(modifier = Modifier.width(width).fillMaxHeight()) {
                        TabletEditorScreen(
                            state = state,
                            playing = false,
                            callbacks = callbacks,
                            actions = actions,
                            preview = {},
                        )
                    }
                }
            }
        }
        val users = project.media.map { it.displayName } +
            project.layers.flatMap { it.clips }.mapNotNull { it.text?.text }
        val tabs = isSelectable() and hasAnyAncestor(hasTestTag("inspector-tabs"))
        return listOf("sunset", "guitar").flatMap { clip ->
            listOf(840, 1199, 1280).flatMap { dp ->
                listOf(1.15f, 1.3f).flatMap { scale ->
                    state = state.copy(selectedClipId = clip)
                    width = dp.dp
                    fontScale = scale
                    compose.waitForIdle()
                    val count =
                        compose.onAllNodes(tabs, useUnmergedTree = true).fetchSemanticsNodes().size
                    (0 until count).flatMap { tab ->
                        compose.onAllNodes(tabs, useUnmergedTree = true)[tab].performClick()
                        compose.waitForIdle()
                        val row = "$clip, tab ${tab + 1}, $dp dp at ${(scale * 100).roundToInt()}%"
                        val header = compose.textsCut(within = "header")
                        compose.textsCut()
                            .filterNot { it in users || it in header }
                            .map { "$row: $it" }
                    }
                }
            }
        }
    }

    /**
     * Below 1200 dp the rail's place and the inspector take turns beside the preview (#354): a
     * place opens in place of the inspector and stays while media is added, the open place gives
     * the side back, and tapping a clip or Speed brings the inspector.
     */
    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun belowTheLargeWidthThePlaceAndTheInspectorTakeTurns() {
        show()
        val media = hasText("Media") and isSelectable()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNodeWithTag("bin:tram.mp4").assertDoesNotExist()
        compose.onNode(media).assertIsNotSelected()

        compose.onNode(media).performClick()
        compose.onNode(media).assertIsSelected()
        compose.onNodeWithTag("inspector").assertDoesNotExist()
        compose.onNodeWithTag("bin:tram.mp4").performClick()
        compose.onNodeWithTag("bin:sintra.mp4").assertExists()

        compose.onNode(media).performClick()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNodeWithTag("bin:tram.mp4").assertDoesNotExist()

        compose.onNode(media).performClick()
        compose.onNodeWithTag("clip:sunset").performClick()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNode(media).assertIsNotSelected()

        compose.onNode(media).performClick()
        compose.onNodeWithTag("tool:Speed").performScrollTo().performClick()
        compose.onNodeWithTag("inspector:speed").assertExists()
        compose.onNodeWithTag("bin:tram.mp4").assertDoesNotExist()
        assertEquals(listOf("add:tram"), calls)
    }

    /** At 1200 dp and wider, the board's three panes (#354). */
    @Test
    @Config(qualifiers = "w1200dp-h800dp-land-mdpi")
    fun fromTheLargeWidthTheBinAndTheInspectorAreBothShown() {
        show()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNodeWithTag("bin:tram.mp4").assertExists()
        compose.onNode(hasText("Media") and isSelectable()).assertIsSelected()
    }

    /** A timeline that selects as the editor does, for the turns' panel paths (#381). */
    private val selecting = EditorCallbacks(
        onClose = {}, onExport = {}, onTool = { calls += "tool:$it" },
        onPlayPause = {}, onUndo = {}, onRedo = {}, onPickVisual = {},
        onPickAudio = {}, onPickReplacement = {}, onSplit = {},
        onDuplicate = {}, onDelete = {}, onFreeze = {}, onExtract = {},
        onLayers = {}, onCrop = {}, onDismissMessage = {},
        timeline = TimelineActions(
            {},
            {},
            { state = state.copy(selectedClipId = it) },
            { _, _, _ -> },
            { _, _, _ -> },
            {},
        ),
    )

    /** Panels shaped as the app's: Captions with Edit by text (wide), a Text panel that selects. */
    private val turnPanels = TabletPanels(
        library = { tool ->
            when (tool) {
                EditorTool.Captions -> { scope, modifier ->
                    Box(modifier.testTag("library:captions")) {
                        Box(
                            Modifier.size(80.dp).testTag("edit-by-text")
                                .clickable { scope.onOpen(EditorTool.Transcript) },
                        ) { Text("Edit by text") }
                    }
                }

                EditorTool.Transcript -> { scope, modifier ->
                    Box(modifier.testTag("library:transcript")) {
                        Box(
                            Modifier.size(80.dp).testTag("edit-by-text-done")
                                .clickable { scope.onOpen(EditorTool.Captions) },
                        ) { Text("Done") }
                    }
                }

                EditorTool.Text -> { scope, modifier ->
                    Box(modifier.testTag("library:text")) {
                        Box(
                            Modifier.size(80.dp).testTag("text-add")
                                .clickable { scope.onSelect("day-one") },
                        ) { Text("Add text") }
                    }
                }

                else -> null
            }
        },
        wide = { it == EditorTool.Transcript },
        inspector = { place, _ ->
            if (place == EditorTool.Captions) {
                { _, modifier -> Box(modifier.testTag("captions-inspector")) }
            } else {
                null
            }
        },
    )

    private fun showTurns() {
        Locale.setDefault(Locale.US)
        compose.setContent {
            ClipraTheme {
                TabletEditorScreen(
                    state = state,
                    playing = false,
                    callbacks = selecting,
                    actions = actions,
                    preview = {},
                    panels = turnPanels,
                )
            }
        }
    }

    /** The rail's item: the first selectable node of that name (the inspector's tabs come later). */
    private fun rail(label: String) =
        compose.onAllNodes(hasText(label) and isSelectable()).onFirst()

    /** Edit by text's Done, after a clip tap, brings the Captions place back, lit (#381). */
    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun editByTextsDoneAfterAClipTapBringsTheCaptionsPlaceBack() {
        showTurns()
        rail("Captions").performClick()
        compose.onNodeWithTag("edit-by-text").performClick()
        compose.onNodeWithTag("clip:sunset").performClick()
        compose.onNodeWithTag("edit-by-text-done").performClick()
        compose.onNodeWithTag("library:captions").assertExists()
        rail("Captions").assertIsSelected()
        compose.onNodeWithTag("captions-inspector").assertDoesNotExist()
        assertEquals("sunset", state.selectedClipId)
    }

    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun aSoundTappedInTheAudioPlaceBringsTheInspector() {
        state = state.copy(selectedClipId = null)
        showTurns()
        rail("Audio").performClick()
        compose.onNodeWithTag("sound:guitar").performClick()
        compose.onNodeWithTag("inspector").assertExists()
        compose.onNodeWithTag("audio-library").assertDoesNotExist()
        assertEquals("guitar", state.selectedClipId)
    }

    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun aClipAPanelSelectsBringsTheInspector() {
        state = state.copy(selectedClipId = null)
        showTurns()
        rail("Text").performClick()
        compose.onNodeWithTag("text-add").performClick()
        compose.onNodeWithTag("inspector").assertExists()
        compose.onNodeWithTag("library:text").assertDoesNotExist()
        assertEquals("day-one", state.selectedClipId)
    }

    @Test
    @Config(qualifiers = "w960dp-h800dp-land-mdpi")
    fun withNothingSelectedANarrowWindowStartsOnTheBin() {
        state = state.copy(selectedClipId = null)
        show()
        compose.onNodeWithTag("bin:tram.mp4").assertExists()
        compose.onNodeWithTag("inspector").assertDoesNotExist()
        compose.onNode(hasText("Media") and isSelectable()).assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w1199dp-h800dp-land-mdpi")
    fun aWindowOf1199DpTakesTurns() {
        show()
        compose.onNodeWithTag("inspector:clip").assertExists()
        compose.onNodeWithTag("bin:tram.mp4").assertDoesNotExist()
    }

    /** The editor in an 840 dp window, the narrowest tablet layout (#354). */
    @Test
    @Config(qualifiers = "w840dp-h800dp-land-mdpi")
    fun theEditorAt840Dp() {
        show()
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    @Config(qualifiers = "pl-w840dp-h800dp-land-mdpi")
    fun theEditorAt840DpInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        compose.setContent {
            ClipraTheme {
                TabletEditorScreen(
                    state = state,
                    playing = false,
                    callbacks = callbacks,
                    actions = actions,
                    preview = {},
                )
            }
        }
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }
}
