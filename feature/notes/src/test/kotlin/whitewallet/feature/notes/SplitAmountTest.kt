package whitewallet.feature.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import whitewallet.core.wallet.SplitLimits

/** Where the split amount starts, and when there is nothing to split. */
class SplitAmountTest {
    /** As the wallet gives them: [noteSats] less the [feeSats], at least one msat each side. */
    private fun dialog(noteSats: Long, feeSats: Long) =
        NotesDialog.Split("n", SplitLimits(1, noteSats * 1000 - feeSats * 1000 - 1, feeSats * 1000, (noteSats - feeSats) * 1000))

    @Test
    fun startsAtHalfOfWhatIsLeftAfterTheFee() {
        assertEquals(4L, dialog(10, 1).halfSats)
        assertEquals(50L, dialog(100, 0).halfSats)
        assertEquals("1 sat and 1 sat", 1L, dialog(3, 1).halfSats)
    }

    @Test
    fun theChangeIsWhatIsLeftOfTheNoteAfterTheAmountAndTheFee() {
        // As the wallet gives them for a 100-sat note at a 1-sat fee: at most 98 sats, in whole sats.
        val split = NotesDialog.Split("n", SplitLimits(1_000, 98_000, 1_000, 99_000), amountText = "30")
        assertEquals(69_000L, split.changeMsat)
        assertEquals(
            "a note with a fraction of a sat keeps it in the change",
            69_500L,
            split.copy(limits = SplitLimits(1_000, 98_000, 1_000, 99_500)).changeMsat,
        )
        assertEquals(null, split.copy(amountText = "99").changeMsat)
    }

    @Test
    fun tooSmallForTwoNotesOfWholeSats() {
        assertFalse(dialog(2, 1).possible)
        assertFalse(dialog(1, 0).possible)
        assertTrue(dialog(2, 0).possible)
        assertEquals(1L, dialog(2, 0).halfSats)
    }
}
