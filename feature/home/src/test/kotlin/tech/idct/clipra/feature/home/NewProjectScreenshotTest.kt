package tech.idct.clipra.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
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
import tech.idct.clipra.core.model.Format
import tech.idct.clipra.core.model.Layout
import tech.idct.clipra.core.model.Resolution
import java.util.Locale

/** New project (design/screens/phone/NewProject.png and its 16:9, 2×2, 4K state). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class NewProjectScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    private fun show(format: Format, fontScale: Float = 1f, onChange: (Format) -> Unit = {}) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                ClipraTheme {
                    NewProjectScreen(
                        format = format,
                        onFormatChange = onChange,
                        onCreate = {},
                        onBack = {},
                        fourKSupported = true,
                    )
                }
            }
        }
    }

    @Test
    fun defaults() {
        show(Format())
        compose.onNodeWithTag("output-size").assertTextEquals("1080 × 1920")
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** The design state in Polish, to see that every label fits (#76). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun defaultsInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(Format())
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    /** No word is broken over two lines and no text is cut on a 360 dp phone (#424). */
    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun noTextIsCutOnASmallPhone() {
        show(Format())
        compose.assertNoTextCut()
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun noTextIsCutOnASmallPhoneInPolish() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(Format())
        compose.assertNoTextCut()
    }

    /** A font one step up already broke the longest Polish words at the design's width (#424). */
    @Test
    @Config(qualifiers = "pl-w390dp-h844dp-xhdpi")
    fun noTextIsCutInPolishWithASlightlyLargerFont() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(Format(), fontScale = 1.15f)
        compose.assertNoTextCut()
    }

    @Test
    @Config(qualifiers = "pl-w360dp-h740dp-xhdpi")
    fun noTextIsCutOnASmallPhoneInPolishWithTheLargestFont() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL"))
        show(Format(), fontScale = 2f)
        compose.assertNoTextCut()
    }

    @Test
    fun landscapeMosaic4k() {
        show(
            Format(
                ratio = AspectRatio.Landscape16x9,
                layout = Layout.Grid2x2,
                resolution = Resolution.UHD,
            ),
        )
        compose.onNodeWithTag("output-size").assertTextEquals("3840 × 2160")
        compose.onRoot().captureRoboImage(roborazziOptions = options)
    }

    @Test
    fun choicesChangeTheFormat() {
        var changed: Format? = null
        show(Format()) { changed = it }
        compose.onNodeWithTag("ratio:21:9").performClick()
        assertEquals(AspectRatio.Cinema21x9, changed?.ratio)
        compose.onNodeWithTag("layout:Split3").performClick()
        assertEquals(Layout.Split3, changed?.layout)
        compose.onNodeWithTag("background:Yellow").performScrollTo().performClick()
        assertEquals(tech.idct.clipra.core.model.Background.Yellow, changed?.background)
    }
}
