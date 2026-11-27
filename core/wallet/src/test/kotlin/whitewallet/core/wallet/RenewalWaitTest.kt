package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.core.wallet.LookupMint.Companion.error
import whitewallet.core.wallet.LookupMint.Companion.note
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * The notes of a failed payment are renewed on each refresh, but a mint that refuses a renewal is left alone for a while; the payment is
 * read until none of its notes can come back.
 */
class RenewalWaitTest {
    private var clock = 1_800_000_000_000L

    @Test
    fun `a mint that refuses to renew a failed payment's note is asked again only after the wait`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val wallet = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), now = { clock })
                val accountId = (wallet.createAccount(mint.host, "Main") as CreateAccountResult.Created).accountId
                val first = held(wallet, accountId, mint, 900)
                val second = held(wallet, accountId, mint, 901)
                wallet.store.putJournal(failedMelt(mint.host, accountId, listOf(first, second)))
                mint.lookups[first] = note(5_000)
                mint.lookups[second] = note(5_000)
                mint.callback = error("Not now.")
                val rotator = NoteRotator(wallet)

                rotator.renewAfterFailedPayments(setOf(accountId))
                assertEquals(1, mint.callbacks, "one refusal stops the renewals at that mint")
                clock += wallet.settings.noteRenewalWaitAfterRefusalMillis - 1
                rotator.renewAfterFailedPayments(setOf(accountId))
                assertEquals(1, mint.callbacks, "nothing during the wait")
                assertEquals(NoteState.Outstanding, wallet.store.note(first)?.state, "the note stays in the balance")

                clock += 1
                rotator.renewAfterFailedPayments(setOf(accountId))
                assertEquals(2, mint.callbacks, "asked again once the wait is over")
            }
        }

    @Test
    fun `a failed payment is read until each of its notes is spent or gone, not while one may come back`() =
        runBlocking<Unit> {
            val store = InMemoryWalletStore()
            val wallet = Wallet(store, InMemorySeedStore(), LnurlcashClient(), now = { clock })
            store.addAccount("a", "Main", null, "mint.example")
            fun note(q: String, state: NoteState) = Note(q, "a", "mint.example", NoteKind.KeyPath, 0, 1, 5_000, null, state, clock)
            val (first, second) = "1".repeat(64) to "2".repeat(64)
            store.upsertNotes(listOf(note(first, NoteState.Paying), note(second, NoteState.Spent)))
            store.putJournal(failedMelt("mint.example", "a", listOf(first, second)))
            val rotator = NoteRotator(wallet)

            for (state in listOf(NoteState.Paying, NoteState.Ambiguous, NoteState.Unknown, NoteState.Shared)) {
                store.upsertNotes(listOf(note(first, state)))
                rotator.renewAfterFailedPayments(setOf("a"))
                assertEquals(listOf("melt"), store.failedMelts(setOf("a")).map { it.id }, "$state may still come back")
            }
            store.upsertNotes(listOf(note(first, NoteState.Spent)))
            rotator.renewAfterFailedPayments(setOf("a"))
            assertEquals(emptyList(), store.failedMelts(setOf("a")), "every note spent")
            assertEquals(clock, store.journalEntry("melt")?.renewedAtMillis)

            store.putJournal(failedMelt("mint.example", "a", listOf("3".repeat(64))).copy(id = "gone"))
            rotator.renewAfterFailedPayments(setOf("a"))
            assertEquals(emptyList(), store.failedMelts(setOf("a")), "its note is no longer in the wallet")
        }

    @Test
    fun `a note a scan finds again opens its failed payment again, and is renewed`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val wallet = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), now = { clock })
                val accountId = (wallet.createAccount(mint.host, "Main") as CreateAccountResult.Created).accountId
                val q = held(wallet, accountId, mint, 900)
                wallet.store.putJournal(failedMelt(mint.host, accountId, listOf(q)))
                val rotator = NoteRotator(wallet)
                // Answered 0 later: taken for spent, so the payment is done with.
                wallet.store.upsertNotes(listOf(wallet.store.note(q)!!.copy(state = NoteState.Spent)))
                rotator.renewAfterFailedPayments(setOf(accountId))
                assertEquals(emptyList(), wallet.store.failedMelts(setOf(accountId)))

                mint.lookups[q] = note(5_000)
                wallet.recheckKey(mint.host, KeySet.Wallet, 900)
                assertEquals(NoteState.Outstanding, wallet.store.note(q)?.state, "the mint holds it again")
                assertEquals(listOf("melt"), wallet.store.failedMelts(setOf(accountId)).map { it.id }, "open again")
                mint.callback = error("Not now.")
                rotator.renewAfterFailedPayments(setOf(accountId))
                assertEquals(1, mint.callbacks, "its renewal is tried")
            }
        }

    /** A note of the account's own on [mint] at wallet key [index]; its key as hex. */
    private suspend fun held(wallet: Wallet, accountId: String, mint: LookupMint, index: Long): String {
        val id = KeySet.Wallet.key(accountId, mint.host, index)
        val q = wallet.keys(accountId, mint.host).pubkey(id).toHex()
        wallet.store.upsertNotes(
            listOf(Note(q, accountId, mint.host, NoteKind.KeyPath, 0, index, 5_000, null, NoteState.Outstanding, clock))
        )
        return q
    }

    private fun failedMelt(host: String, accountId: String, inputs: List<String>) =
        JournalEntry(
            id = "melt",
            accountId,
            OperationType.Melt,
            host,
            "http://$host/w",
            inputIds = inputs,
            inputK1s = emptyList(),
            outputs = emptyList(),
            requestUrl = "",
            status = JournalStatus.Rejected,
            detail = null,
            createdAtMillis = clock,
            updatedAtMillis = clock,
        )
}
