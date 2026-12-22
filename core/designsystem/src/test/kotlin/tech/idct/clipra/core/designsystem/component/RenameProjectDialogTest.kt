package tech.idct.clipra.core.designsystem.component

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tech.idct.clipra.core.designsystem.ClipraTheme

/**
 * Rename project, on Home and in the editor (#421). On a tablet's width: Robolectric lays a dialog
 * with a text field out without end on screens under 600 dp, focused or not.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w600dp-h844dp-xhdpi")
class RenameProjectDialogTest {
    @get:Rule
    val compose = createComposeRule()

    private val renamed = mutableListOf<String>()
    private var dismissed = 0

    private val options = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.001f),
    )

    private fun show() {
        compose.setContent {
            ClipraTheme {
                RenameProjectDialog(
                    current = "Lisbon weekend",
                    onRename = { renamed += it },
                    onDismiss = { dismissed++ },
                )
            }
        }
    }

    @Test
    fun itOpensWithTheNameSelectedSoTypingReplacesIt() {
        show()
        val field = compose.onNodeWithTag("rename-field").assertIsFocused()
        assertEquals(
            TextRange(0, "Lisbon weekend".length),
            field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange],
        )

        field.performTextInput("Porto trip")
        compose.onNodeWithTag("rename-confirm").performClick()

        assertEquals(listOf("Porto trip"), renamed)
        assertEquals(0, dismissed)
    }

    @Test
    fun doneOnTheKeyboardRenames() {
        show()
        compose.onNodeWithTag("rename-field").performTextReplacement("Porto trip")
        compose.onNodeWithTag("rename-field").performImeAction()

        assertEquals(listOf("Porto trip"), renamed)
    }

    @Test
    fun anEmptyNameIsNotTaken() {
        show()
        compose.onNodeWithTag("rename-confirm").assertIsEnabled()
        compose.onNodeWithTag("rename-field").performTextReplacement("   ")
        compose.onNodeWithTag("rename-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("rename-field").performImeAction()

        assertEquals(emptyList<String>(), renamed)
    }

    @Test
    fun cancelChangesNothing() {
        show()
        compose.onNodeWithTag("rename-field").performTextReplacement("Porto trip")
        compose.onNodeWithTag("rename-cancel").performClick()

        assertEquals(emptyList<String>(), renamed)
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "pl-w600dp-h844dp-xhdpi")
    fun renameProjectInPolish() {
        show()
        compose.onNode(isDialog()).captureRoboImage(roborazziOptions = options)
    }
}
