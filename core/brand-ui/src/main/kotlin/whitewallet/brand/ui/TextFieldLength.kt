package whitewallet.brand.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.text.BreakIterator

/**
 * This change of a field's [before] value, at most [maxLength] characters ([TextFieldParams.maxLength]), as the platform's fields cut: what
 * was typed or pasted is cut to the room left, never the text already there, and never inside a character as drawn (an emoji with its skin
 * tone, a flag, a letter with its accent); the cursor is right after what went in (where it was, when nothing fit). Within the length, the
 * change as it is. For a brand's own text field.
 */
fun TextFieldValue.fitTo(maxLength: Int, before: TextFieldValue): TextFieldValue {
    if (text.length <= maxLength) return this
    // Where the change starts: where the cursor (or the text it replaced) was, or earlier where the two texts part (a word corrected).
    val start = minOf(before.text.commonPrefixWith(text).length, before.selection.min)
    // Where it ends: the cursor after typing or pasting, else where the text both share at the end begins.
    val end =
        if (selection.collapsed && selection.end >= start) selection.end
        else text.length - before.text.substring(start).commonSuffixWith(text.substring(start)).length
    val room = (maxLength - start - (text.length - end)).coerceAtLeast(0)
    val typed = text.substring(start, end).takeWhole(room)
    return TextFieldValue(text.take(start) + typed + text.substring(end), TextRange(start + typed.length))
}

/** The first [count] characters at most, cut only between characters as drawn. */
private fun String.takeWhole(count: Int): String {
    if (length <= count) return this
    val characters = BreakIterator.getCharacterInstance().apply { setText(this@takeWhole) }
    return take((if (characters.isBoundary(count)) count else characters.preceding(count)).coerceAtLeast(0))
}
