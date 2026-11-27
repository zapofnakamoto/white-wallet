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

/** The notes of a failed payment are renewed on each refresh, but a mint that refuses a renewal is left alone for a while. */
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
                wallet.store.putJournal(failedMelt(mint, accountId, listOf(first, second)))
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

    /** A note of the account's own on [mint] at wallet key [index]; its key as hex. */
    private suspend fun held(wallet: Wallet, accountId: String, mint: LookupMint, index: Long): String {
        val id = KeySet.Wallet.key(accountId, mint.host, index)
        val q = wallet.keys(accountId, mint.host).pubkey(id).toHex()
        wallet.store.upsertNotes(
            listOf(Note(q, accountId, mint.host, NoteKind.KeyPath, 0, index, 5_000, null, NoteState.Outstanding, clock))
        )
        return q
    }

    private fun failedMelt(mint: LookupMint, accountId: String, inputs: List<String>) =
        JournalEntry(
            id = "melt",
            accountId,
            OperationType.Melt,
            mint.host,
            mint.withdrawUrl,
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
