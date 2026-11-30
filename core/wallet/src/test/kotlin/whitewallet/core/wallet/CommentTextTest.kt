package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import whitewallet.core.model.ACTIVITY_COMMENT_MAX

/** A comment as kept: one line whatever breaks or spaces it was typed or pasted with, and cut only between whole characters. */
class CommentTextTest {
    private val max = ACTIVITY_COMMENT_MAX

    /** The text of these code points (named, so the test shows what it types: most of them are invisible). */
    private fun text(vararg codePoints: Int) = codePoints.joinToString("") { String(Character.toChars(it)) }

    private val lineSeparator = text(0x2028)
    private val paragraphSeparator = text(0x2029)
    private val nextLine = text(0x85)
    private val noBreakSpace = text(0xA0)
    private val narrowNoBreakSpace = text(0x202F)
    private val ideographicSpace = text(0x3000)
    private val nul = text(0)
    private val unitSeparator = text(0x1F)
    private val thumbsUpWithSkinTone = text(0x1F44D, 0x1F3FD)
    private val flagOfAustria = text(0x1F1E6, 0x1F1F9)
    private val eWithAccent = text('e'.code, 0x301)

    @Test
    fun `every kind of line break, space or control character is one space`() {
        assertEquals(
            "for Anna and Ben !",
            commentText("for${lineSeparator}Anna${nextLine}and$noBreakSpace${noBreakSpace}Ben$paragraphSeparator$nul!"),
        )
        assertEquals("a b", commentText("${narrowNoBreakSpace}a\t${unitSeparator}b$ideographicSpace"))
        assertNull(commentText("$lineSeparator$noBreakSpace$nextLine"))
    }

    @Test
    fun `the cut never splits a character drawn as one`() {
        assertEquals("x".repeat(max - 2), commentText("x".repeat(max - 2) + thumbsUpWithSkinTone), "a thumbs-up with its skin tone")
        assertEquals("x".repeat(max - 1), commentText("x".repeat(max - 1) + flagOfAustria), "a flag")
        assertEquals("x".repeat(max - 1), commentText("x".repeat(max - 1) + eWithAccent), "a letter with its accent")
        assertEquals("x".repeat(max - 2) + eWithAccent, commentText("x".repeat(max - 2) + eWithAccent + "y"), "a whole one at the end")
    }
}
