package whitewallet.feature.home

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import whitewallet.core.designsystem.AccountActions
import whitewallet.core.designsystem.ReceivedNoteActions
import whitewallet.core.model.ACTIVITY_COMMENT_MAX
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus

/**
 * How much of a handed-out note's comment its History row shows, measured with real fonts (NATIVE graphics: else every text fits) on a
 * common phone (393dp wide, the default font size), with a wide amount beside it, in English and German. A comment of [TYPICAL] characters
 * is never cut; one at [ACTIVITY_COMMENT_MAX] ends in "…" within two lines, the amount still there. Narrower phones and larger fonts show
 * less (360dp: about 45; font size 1.3: about 32), and the note's page always shows it whole.
 */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(ParameterizedRobolectricTestRunner::class)
class HistoryCommentFitTest(private val language: String, private val typical: String, private val long: String) {
    companion object {
        /** The length of a comment that says who a note is for, and a little more: always shown whole. */
        const val TYPICAL = 40

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages() =
            listOf(
                arrayOf<Any>(
                    "en",
                    "For Wilhelm and Margarethe, wedding gift",
                    "For Wilhelm and Margarethe, wedding present from all of us at the office. Hand it over on Friday, Jo",
                ),
                arrayOf<Any>(
                    "de",
                    "Für Großmutter Wilhelmine zum Geburtstag",
                    "Für Großmutter Wilhelmine zum Geburtstag, ein Geschenk der ganzen Familie, am Sonntag übergeben, Eva",
                ),
            )
    }

    @get:Rule val compose = createComposeRule()

    private fun sentNote(id: String, comment: String) =
        Activity(
                id,
                "a",
                ActivityKind.SentNote,
                // ₿10,000: wider than most amounts, so the comment's line is no wider than it usually is.
                10_000_000,
                null,
                "mint.example",
                null,
                true,
                null,
                false,
                ActivityStatus.Done,
                null,
                1,
            )
            .copy(comment = comment)

    /** How [comment]'s text is laid out in its row. */
    private fun layout(comment: String): TextLayoutResult {
        // Two nodes have the text: the row's, and one only measured (zero-sized).
        val node = compose.onAllNodes(hasText(comment), useUnmergedTree = true).fetchSemanticsNodes().single { it.size.width > 0 }
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    fun aTypicalCommentShowsWholeAndOneAtTheLimitEndsInAnEllipsis() {
        assertEquals(TYPICAL, typical.length)
        assertEquals(ACTIVITY_COMMENT_MAX, long.length)
        RuntimeEnvironment.setQualifiers("$language-w393dp-h852dp-xxhdpi")
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(),
                history = { listOf(sentNote("note:a", typical), sentNote("note:b", long)) },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onToggleBalance = {},
                onOpenMint = {},
                received = ReceivedNoteActions(),
                notesTab = null,
            )
        }
        compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.home_tab_history)).performClick()

        val shown = layout(typical)
        assertFalse("a typical comment isn't cut", shown.isLineEllipsized(shown.lineCount - 1))
        assertEquals("a typical comment shows whole", typical.length, shown.getLineEnd(shown.lineCount - 1, visibleEnd = true))

        val cut = layout(long)
        assertTrue("at most two lines", cut.lineCount <= 2)
        assertTrue("a comment at the limit ends in an ellipsis", cut.isLineEllipsized(cut.lineCount - 1))
        val amounts = compose.onAllNodes(hasText("000", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("both amounts still shown", 2, amounts.count { it.size.width > 0 })
    }
}
