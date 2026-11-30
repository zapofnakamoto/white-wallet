package whitewallet.core.designsystem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import whitewallet.brand.ui.fitTo

/**
 * Where the default field's cursor goes. Opened by the app, at the end of its text. With a most length, what is typed or pasted is cut to
 * the room left, the text already there kept, never half a character, and the cursor stays right after what went in.
 */
@RunWith(RobolectricTestRunner::class)
class TextFieldTest {
    @get:Rule val compose = createComposeRule()

    private val max = 10

    /** [before] with its cursor at [at], changed to [text] with the cursor at [cursor], fitted to [max]. */
    private fun fit(before: String, at: Int, text: String, cursor: Int) =
        TextFieldValue(text, TextRange(cursor)).fitTo(max, TextFieldValue(before, TextRange(at)))

    @Test
    fun typingInAFullFieldChangesNothingAndTheCursorStays() {
        assertEquals(TextFieldValue("abcdefghij", TextRange(0)), fit("abcdefghij", 0, "Xabcdefghij", 1))
        assertEquals(TextFieldValue("abcdefghij", TextRange(4)), fit("abcdefghij", 4, "abcdXefghij", 5))
    }

    @Test
    fun aLongPasteKeepsItsFirstPartAndTheTextAroundIt() {
        assertEquals(TextFieldValue("abc1234567", TextRange(10)), fit("abc", 3, "abc123456789", 12))
        assertEquals(TextFieldValue("he1234tail", TextRange(6)), fit("hetail", 2, "he123456789tail", 11))
    }

    @Test
    fun aRepeatedLetterGoesWhereTheCursorWas() {
        assertEquals(TextFieldValue("aaaaaaaaaa", TextRange(3)), fit("aaaaaaaaaa", 3, "aaaaaaaaaaa", 4))
    }

    @Test
    fun neverHalfACharacter() {
        assertEquals(TextFieldValue("abcdefghi", TextRange(9)), fit("abcdefghi", 9, "abcdefghi😀", 11))
    }

    @Test
    fun neverPartOfACharacterDrawnAsOne() {
        val thumbsUpWithSkinTone = String(Character.toChars(0x1F44D)) + String(Character.toChars(0x1F3FD))
        assertEquals(TextFieldValue("abcdefgh", TextRange(8)), fit("abcdefgh", 8, "abcdefgh$thumbsUpWithSkinTone", 12))
        val eWithAccent = "e" + String(Character.toChars(0x301))
        assertEquals(TextFieldValue("abcdefghi", TextRange(9)), fit("abcdefghi", 9, "abcdefghi$eWithAccent", 11))
    }

    @Test
    fun withinTheLengthNothingChanges() {
        val typed = TextFieldValue("abcX", TextRange(4))
        assertEquals(typed, typed.fitTo(max, TextFieldValue("abc", TextRange(3))))
    }

    @Test
    fun aFieldTheAppFocusesHasItsCursorAtTheEnd() {
        var text by mutableStateOf("for Anna")
        val focus = FocusRequester()
        compose.setContent { WalletTextField(text, { text = it }, Modifier.focusRequester(focus)) }
        compose.runOnIdle { focus.requestFocus() }
        compose.onNode(hasSetTextAction()).performTextInput("!")
        assertEquals("for Anna!", text)
    }

    @Test
    fun theFieldKeepsTheCursorWhereNothingFitAndTakesTheNextKeyThere() {
        var text by mutableStateOf("abcdefghij")
        compose.setContent { WalletTextField(text, { text = it }, maxLength = max) }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInputSelection(TextRange(0))
        field.performTextInput("XYZ")
        assertEquals("abcdefghij", text)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0)))
        text = "bcdefghij"
        compose.waitForIdle()
        field.performTextInput("Q")
        assertEquals("Qbcdefghij", text)
    }
}
