package tech.idct.clipra.core.designsystem.component

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Shrink to fit (#388): the largest font size, from [max] down in quarter-sp steps, at which the
 * text fits its box on its lines without breaking a word over two of them. The floor [min] is in
 * dp, so a larger system font never raises it: a label that fits a box at 100% font still fits
 * the same box at 115% and 130%, at worst at the size it has at 100%. A text that does not fit
 * even at [min] is drawn at [min], and its own overflow (an ellipsis) is the last resort.
 */
@Immutable
data class ShrinkToFit(val max: TextUnit, val min: Dp) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(
        constraints: Constraints,
        text: AnnotatedString,
    ): TextUnit {
        val floor = min.toSp().value
        var size = max.value
        while (size > floor) {
            if (performLayout(constraints, text, size.sp).fits()) return size.sp
            size -= STEP
        }
        return minOf(max.value, floor).sp
    }
}

private fun TextLayoutResult.fits(): Boolean {
    val text = layoutInput.text.text
    val brokenWord = (0 until lineCount - 1).any { line ->
        val end = getLineEnd(line)
        end in 1 until text.length && text[end - 1].isLetter() && text[end].isLetter()
    }
    return !didOverflowWidth && !didOverflowHeight && !brokenWord &&
        (0 until lineCount).none { isLineEllipsized(it) }
}

/** The step of [ShrinkToFit], in sp: the step of Compose's own step-based auto size. */
private const val STEP = 0.25f
