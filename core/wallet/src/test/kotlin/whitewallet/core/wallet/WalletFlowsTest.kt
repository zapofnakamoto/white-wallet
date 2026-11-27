package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.lnurlcash.client.LnurlcashClient

/** What screens follow is passed on only when it changed: a write elsewhere in the store doesn't redraw them. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalletFlowsTest {
    private fun note(q: String, state: NoteState, amountMsat: Long = 5_000) =
        Note(q.repeat(64), "a", "mint.example", NoteKind.KeyPath, 0, 1, amountMsat, null, state, 1)

    private fun <T> TestScope.seen(flow: Flow<T>): List<T> =
        mutableListOf<T>().also { seen -> backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect { seen += it } } }

    @Test
    fun `the balance, notes and mints of the account are passed on once per change`() = runTest {
        val store = InMemoryWalletStore()
        store.addAccount("a", "Main", null, "mint.example")
        val wallet = Wallet(store, InMemorySeedStore(), LnurlcashClient(), scope = backgroundScope)
        val balance = seen(wallet.balanceMsat)
        val notes = seen(wallet.notes)
        val mints = seen(wallet.accountMints)
        runCurrent()
        val before = Triple(balance.size, notes.size, mints.size)

        // A spent note and the same note written again: nothing a screen shows.
        store.upsertNotes(listOf(note("1", NoteState.Spent)))
        store.upsertNotes(listOf(note("1", NoteState.Spent)))
        runCurrent()
        assertEquals(before, Triple(balance.size, notes.size, mints.size), "nothing new")

        store.upsertNotes(listOf(note("2", NoteState.Outstanding)))
        runCurrent()
        assertEquals(5_000L, balance.last())
        assertEquals(Triple(before.first + 1, before.second + 1, before.third + 1), Triple(balance.size, notes.size, mints.size))

        // Paying it changes the notes, and the balance with them; set to the same amount, the balance stays.
        store.upsertNotes(listOf(note("2", NoteState.Paying), note("3", NoteState.Outstanding)))
        runCurrent()
        assertEquals(listOf(5_000L), balance.drop(before.first), "the same balance once")
    }
}
