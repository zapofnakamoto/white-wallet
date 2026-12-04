@file:OptIn(RevealsNoteSecret::class)

package whitewallet.core.wallet

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.secp256k1.Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.core.model.OutputRef
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.Spend
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.protocol.MutationType
import whitewallet.lnurlcash.protocol.Requests
import whitewallet.lnurlcash.spendDomain
import whitewallet.testkit.MockMint

class WalletMockMintTest {
    private companion object {
        const val ACCOUNT = "main"
    }

    private val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" ")

    @BeforeEach fun requireMockMint() = assumeTrue(MockMint.available, "no conformance suite; run dev/conformance.sh")

    private suspend fun wallet(
        mint: MockMint,
        store: InMemoryWalletStore = InMemoryWalletStore(),
        client: LnurlcashClient = LnurlcashClient(),
    ): Wallet {
        val wallet = Wallet(store, InMemorySeedStore(mapOf(ACCOUNT to words)), client)
        store.addAccount(ACCOUNT, "Main", PrimaryAddress("alice", mint.host))
        assertIs<ConnectResult.Connected>(wallet.connectMint(mint.host))
        return wallet
    }

    @Test
    fun `connecting pins the mint key`() =
        runBlocking<Unit> {
            MockMint.start().use { mint ->
                val store = InMemoryWalletStore()
                wallet(mint, store)
                val known = assertNotNull(store.mint(mint.host))
                assertEquals("034f355bdcb7cc0af728ef3cceb9615d90684bb5b2ca5f859ab0f0b704075871aa", known.mintPubkey)
            }
        }

    @Test
    fun `refresh finds auto-minted Lightning address notes across a gap`() =
        runBlocking<Unit> {
            MockMint.start().use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store)
                val keys = testKeys(words, mint.host)
                for ((index, amount) in listOf(0L to 1_000L, 1L to 2_000L, 5L to 4_000L)) {
                    mint.credit(Cp1.encode(keys.pubkey(KeySet.Share(0), index)), amount)
                }
                val result = wallet.refresh()
                assertEquals(3, result.newNotes)
                assertEquals(7_000, wallet.balanceMsat.first())
                assertEquals(6, store.indexOf(ACCOUNT, mint.host, KeySet.Share(0)))
                assertTrue(store.allNotes().all { it.certificate != null }, "certificates verified and kept")
                assertEquals(0, wallet.refresh().newNotes)
            }
        }

    @Test
    fun `claiming a bearer note rotates it into the wallet`() =
        runBlocking<Unit> {
            MockMint.start().use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store)
                val bearer = Spend.Bearer(ByteVector32(Hex.decode("22".repeat(32))))
                mint.credit(bearer.h.toHex(), 21_000)
                val preview =
                    assertIs<ClaimPreview.Ready>(wallet.previewClaim("lightning:lnurlw://${mint.host}/w?k1=${bearer.k1}&amount=21000"))
                assertEquals(21_000, preview.amountMsat)
                assertTrue(preview.certified)
                assertTrue(preview.isOwnMint)

                val claimed = assertIs<ClaimResult.Claimed>(wallet.claim(preview))
                assertEquals(21_000, claimed.amountMsat)
                assertTrue(claimed.certified)
                assertEquals(21_000, wallet.balanceMsat.first())
                assertEquals(JournalStatus.Confirmed, store.journal.values.single().status)
                assertEquals(1, store.keyCounters[Triple(ACCOUNT, spendDomain(mint.host), KeyCounter.Wallet)])

                // Opened again here, it is known as claimed; anywhere else, the sender's copy is now worthless.
                assertIs<ClaimPreview.AlreadyInWallet>(wallet.previewClaim("lnurlw://${mint.host}/w?k1=${bearer.k1}"))
                assertIs<ClaimPreview.AlreadySpent>(wallet(mint).previewClaim("lnurlw://${mint.host}/w?k1=${bearer.k1}"))
            }
        }

    @Test
    fun `a claim answered without a certificate keeps the note's whole amount, as a rotate costs no fee`() =
        runBlocking<Unit> {
            MockMint.start("--baseFeeMsat=1000", "--signatures=false").use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store)
                val bearer = Spend.Bearer(ByteVector32(Hex.decode("44".repeat(32))))
                mint.credit(bearer.h.toHex(), 21_000)
                val preview = assertIs<ClaimPreview.Ready>(wallet.previewClaim("lnurlw://${mint.host}/w?k1=${bearer.k1}"))
                assertIs<ClaimResult.Claimed>(wallet.claim(preview))
                val note = store.notes(ACCOUNT).first().single()
                assertEquals(21_000, note.amountMsat, "one note in, one out")
                assertNull(note.certificate)
            }
        }

    @Test
    fun `a claim whose answer is lost is settled by reconciliation`() =
        runBlocking<Unit> {
            MockMint.start("--dropAfterMutation").use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store, LnurlcashClient(mutationReplays = 0))
                val bearer = Spend.Bearer(ByteVector32(Hex.decode("33".repeat(32))))
                mint.credit(bearer.h.toHex(), 5_000)
                val preview = assertIs<ClaimPreview.Ready>(wallet.previewClaim("lnurlw://${mint.host}/w?k1=${bearer.k1}"))
                assertIs<ClaimResult.Claimed>(wallet.claim(preview))
                assertEquals(5_000, wallet.balanceMsat.first())
                assertEquals(JournalStatus.Confirmed, store.journal.values.single().status)
            }
        }

    @Test
    fun `a prepared entry that never reached the mint is rejected on refresh`() =
        runBlocking<Unit> {
            MockMint.start().use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store)
                val bearer = Spend.Bearer(ByteVector32(Hex.decode("44".repeat(32))))
                mint.credit(bearer.h.toHex(), 3_000)
                val known = assertNotNull(store.mint(mint.host))
                val q = testKeys(words, mint.host).pubkey(KeySet.Wallet, 0)
                store.putJournal(
                    JournalEntry(
                        "crashed",
                        ACCOUNT,
                        OperationType.Rotate,
                        mint.host,
                        known.withdrawUrl,
                        listOf(bearer.q.toHex()),
                        listOf(bearer.k1),
                        listOf(OutputRef(ACCOUNT, 0, 0, q.toHex())),
                        Requests.rotate("${mint.url}/w/cb", bearer.k1, q),
                        JournalStatus.Prepared,
                        null,
                        0,
                        0,
                    )
                )
                wallet.refresh()
                assertEquals(JournalStatus.Rejected, store.journal.getValue("crashed").status)
                assertEquals(0L, wallet.balanceMsat.first())
            }
        }

    @Test
    fun `an open operation with no output to look up landed if its inputs are gone, and not if they are all there`() =
        runBlocking<Unit> {
            MockMint.start().use { mint ->
                val store = InMemoryWalletStore()
                val wallet = wallet(mint, store)
                val known = assertNotNull(store.mint(mint.host))
                val spent = Spend.Bearer(ByteVector32(Hex.decode("44".repeat(32))))
                val live = Spend.Bearer(ByteVector32(Hex.decode("55".repeat(32))))
                for (note in listOf(spent, live)) {
                    mint.credit(note.h.toHex(), 3_000)
                    // Waiting for an answer, as a note an operation went out with stays until it is settled.
                    store.upsertNotes(
                        listOf(Note(note.q.toHex(), ACCOUNT, mint.host, NoteKind.Bearer, null, null, 3_000, null, NoteState.Ambiguous, 0))
                    )
                }
                // Its output was on a key the wallet doesn't derive (an older one, which version 9 of the database dropped): a stand-in.
                val other = "legal winner thank year wave sausage worth useful legal winner thank yellow".split(" ")
                val elsewhere = testKeys(other, mint.host).pubkey(KeySet.Wallet, 0)
                LnurlcashClient().mutate(MutationType.Rotate, Requests.rotate("${mint.url}/w/cb", spent.k1, elsewhere))
                for ((id, note) in listOf("landed" to spent, "never" to live)) {
                    store.putJournal(
                        JournalEntry(
                            id,
                            ACCOUNT,
                            OperationType.Rotate,
                            mint.host,
                            known.withdrawUrl,
                            listOf(note.q.toHex()),
                            listOf(note.k1),
                            emptyList(),
                            Requests.rotate("${mint.url}/w/cb", note.k1, elsewhere),
                            JournalStatus.Unknown,
                            null,
                            0,
                            0,
                        )
                    )
                }
                wallet.refresh()
                assertEquals(JournalStatus.Confirmed, store.journal.getValue("landed").status)
                assertEquals(NoteState.Spent, store.note(spent.q.toHex())?.state)
                assertEquals(JournalStatus.Rejected, store.journal.getValue("never").status)
                assertEquals(NoteState.Outstanding, store.note(live.q.toHex())?.state)
            }
        }
}
