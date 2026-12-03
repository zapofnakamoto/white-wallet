package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.Assumptions.assumeTrue
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.NoteState
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.Cs1
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.testkit.MockMint

/** The notes page: combine, split, and move notes to another mint. */
class NotesTest {
    private val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" ")

    private class Fixture(val mint: MockMint, val store: InMemoryWalletStore, val wallet: Wallet, val keys: AccountKeys) {
        var next = 0L

        suspend fun fund(vararg sats: Long) {
            sats.forEach { mint.credit(Cp1.encode(keys.pubkey(KeySet.Share(0), next++)), it * 1000) }
            wallet.refresh()
        }

        suspend fun outstanding() = store.notes("a").first().filter { it.state == NoteState.Outstanding }

        suspend fun on(host: String) = outstanding().filter { it.host == host }.map { it.amountMsat }.sorted()

        suspend fun history() = store.activities("a").first()
    }

    private fun withMint(vararg flags: String, test: suspend Fixture.() -> Unit) =
        runBlocking<Unit> {
            assumeTrue(MockMint.available, "no conformance suite; run dev/conformance.sh")
            MockMint.start(*flags).use { mint ->
                val store = InMemoryWalletStore()
                val wallet =
                    Wallet(
                        store,
                        InMemorySeedStore(mapOf("a" to words)),
                        LnurlcashClient(),
                        policies = NotePolicies.InMemory(ManualStrategy.ID),
                    )
                wallet.payWaitMillis = 3_000
                store.addAccount("a", "Main", PrimaryAddress("alice", mint.host))
                assertIs<ConnectResult.Connected>(wallet.connectMint(mint.host))
                Fixture(mint, store, wallet, testKeys(words, mint.host)).test()
            }
        }

    @Test
    fun `combining notes leaves one, with the merge refund`() =
        withMint("--baseFeeMsat=1000") {
            fund(10, 20, 30)
            assertIs<NoteActionResult.Done>(wallet.combineNotes(outstanding().map { it.id }))
            assertEquals(listOf(62_000L), on(mint.host), "60 + 2 refunded base fees")
            val combined = history().single { it.kind == ActivityKind.Combined }
            assertEquals(3, combined.noteCount)
            assertEquals(false, combined.automatic)
        }

    @Test
    fun `a scan gives a held note without a certificate the mint's, as an older build couldn't read it`() = withMint {
        fund(10)
        val note = outstanding().single()
        assertNotNull(note.certificate)
        store.upsertNotes(listOf(note.copy(certificate = null)))
        assertEquals(emptyList(), wallet.scan().stoppedAt)
        val fresh = assertNotNull(Cs1.decode(assertNotNull(outstanding().single().certificate)), "the mint's own, signed again")
        assertEquals(note.amountMsat, fresh.amountMsat)
    }

    @Test
    fun `spent notes are kept, and the wallet's notes leave them out`() = withMint {
        fund(10, 20)
        val inputs = outstanding().map { it.id }.toSet()
        assertIs<NoteActionResult.Done>(wallet.combineNotes(inputs.toList()))
        assertEquals(inputs, store.notes("a").first().filter { it.state == NoteState.Spent }.map { it.id }.toSet(), "kept")
        assertEquals(outstanding(), wallet.notes.first(), "only the combined note")
        assertEquals(30_000, wallet.balanceMsat.first())
    }

    @Test
    fun `combining needs two notes on one mint`() = withMint {
        fund(10)
        assertEquals(NoteActionResult.Failed(NoteProblem.TooFewNotes), wallet.combineNotes(outstanding().map { it.id }))
        assertEquals(NoteActionResult.Failed(NoteProblem.NotFound), wallet.combineNotes(listOf("nope", outstanding().single().id)))
    }

    @Test
    fun `a note is split into the amount and the change, minus the split fee`() =
        withMint("--baseFeeMsat=1000") {
            fund(100)
            val id = outstanding().single().id
            assertEquals(SplitLimits(1_000, 98_000, 1_000, 99_000), wallet.splitLimits(id), "whole sats, leaving change after the fee")
            assertEquals(NoteActionResult.Failed(NoteProblem.InvalidAmount), wallet.splitNote(id, 99_500))
            assertEquals(NoteActionResult.Failed(NoteProblem.InvalidAmount), wallet.splitNote(id, 30_500), "not whole sats")
            assertIs<NoteActionResult.Done>(wallet.splitNote(id, 30_000))
            assertEquals(listOf(30_000L, 69_000L), on(mint.host))
            assertEquals(ActivityKind.Split, history().first().kind)
            assertEquals(true, history().first().kind.isMaintenance)
        }

    @Test
    fun `a split's outputs carry their certified amounts at once, at fd80cdd (with t) and at 92e430f (without)`() {
        for (flags in listOf(arrayOf("--baseFeeMsat=1000"), arrayOf("--baseFeeMsat=1000", "--certificateTime=none"))) {
            withMint(*flags) {
                fund(100)
                assertIs<NoteActionResult.Done>(wallet.splitNote(outstanding().single().id, 30_000))
                val outputs = outstanding().sortedBy { it.amountMsat }
                assertEquals(listOf(30_000L, 69_000L), outputs.map { it.amountMsat }, flags.joinToString())
                val certificates = outputs.map { assertNotNull(Cs1.decode(assertNotNull(it.certificate, flags.joinToString()))) }
                assertEquals(listOf(30_000L, 69_000L), certificates.map { it.amountMsat })
                assertEquals(flags.size == 1, certificates.all { it.signedAt != null }, "the mint's own form")
            }
        }
    }

    @Test
    fun `a split answered without certificates stores what LUD-25 implies, uncertified, never 0`() =
        withMint("--baseFeeMsat=1000", "--signatures=false") {
            fund(100)
            assertIs<NoteActionResult.Done>(wallet.splitNote(outstanding().single().id, 30_000))
            val outputs = outstanding().sortedBy { it.amountMsat }
            assertEquals(listOf(30_000L, 69_000L), outputs.map { it.amountMsat }, "the amount, and the rest less the base fee")
            assertEquals(listOf(null, null), outputs.map { it.certificate })
        }

    @Test
    fun `notes move to another mint, merged and melted here, minted there to our own key`() =
        withMint("--baseFeeMsat=1000", *MockMint.SETTLES_MELTS_BY_LOOKUP) {
            fund(30, 20)
            TargetMint(feeMsat = 2_000).use { target ->
                val ids = outstanding().map { it.id }
                val quote = assertIs<MintMoveQuote.Ready>(wallet.quoteMintMove(ids, target.host))
                assertEquals(51_000, quote.amountMsat, "merged, with the refund")
                assertEquals(49_000, quote.expectedMsat, "the target's 2 sat mint fee")

                // From the 50 sat the user had: the target's 2 sat fee less the merge's 1 sat refund, as a preview of the move says.
                assertEquals(MintMoveResult.Moved(49_000, 1_000), wallet.moveToMint(ids, target.host))
                assertEquals(emptyList(), on(mint.host))
                assertEquals(listOf(49_000L), on(target.host))
                val arrived = outstanding().single()
                assertEquals(KeySet.Wallet.purpose, arrived.purpose, "a wallet key of this account on the target")
                assertEquals(arrived.id, target.mintedTo)
                val moved = history().single { it.kind == ActivityKind.MovedMint }
                assertEquals(ActivityStatus.Done, moved.status)
                assertEquals(target.host, moved.counterparty)
                assertEquals(1_000, moved.feeMsat)
            }
        }

    @Test
    fun `a move whose payment fails gives the money back and expects nothing on the target`() =
        withMint("--meltAlwaysFails") {
            fund(30)
            TargetMint(feeMsat = 0, mints = false).use { target ->
                val id = outstanding().single().id
                assertEquals(MintMoveResult.Failed(NoteProblem.PaymentFailed), wallet.moveToMint(listOf(id), target.host))
                assertEquals(listOf(30_000L), on(mint.host))
                assertEquals(ActivityStatus.Failed, history().single { it.kind == ActivityKind.MovedMint }.status)
                assertEquals(0, store.journal(setOf(JournalStatus.Prepared, JournalStatus.Unknown)).size, "nothing left to reconcile")
            }
        }

    @Test
    fun `moving needs another, working mint`() = withMint {
        fund(30)
        val ids = outstanding().map { it.id }
        assertEquals(MintMoveQuote.Invalid(NoteProblem.SameMint), wallet.quoteMintMove(ids, mint.host))
        assertEquals(MintMoveQuote.Invalid(NoteProblem.Unreachable), wallet.quoteMintMove(ids, "localhost:1"))
        TargetMint(feeMsat = 0, wrongInvoice = true).use { target ->
            assertEquals(MintMoveResult.Failed(NoteProblem.InvoiceMismatch), wallet.moveToMint(ids, target.host))
            assertEquals(listOf(30_000L), on(mint.host), "nothing was melted")
        }
    }

    /**
     * Another LNURLcash mint, just enough of one: a minting payRequest whose invoices (test invoices, unpayable) mint the commented key
     * once requested, unless [mints] is off, and lookups by `p`.
     */
    class TargetMint(private val feeMsat: Long, private val mints: Boolean = true, private val wrongInvoice: Boolean = false) :
        AutoCloseable {
        private val server = MockWebServer()
        val host
            get() = "localhost:${server.port}"

        private val minted = mutableMapOf<String, Long>()
        var mintedTo: String? = null
        private val metadata
            get() = """[["text/plain","target"],["text/plain","Mint fees: $feeMsat,0"]]"""

        private val pubkey = "034f355bdcb7cc0af728ef3cceb9615d90684bb5b2ca5f859ab0f0b704075871aa"

        init {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val base = "http://$host"
                        val url = request.url
                        return when (url.encodedPath) {
                            "/.well-known/lnurlp/mint" ->
                                MockResponse(
                                    body =
                                        """{"tag":"payRequest","callback":"$base/p/cb","minSendable":1000,"maxSendable":100000000,"metadata":"${metadata.replace("\"", "\\\"")}","withdrawLink":"$base/w","commentAllowed":64}"""
                                )
                            "/.well-known/lnurlw/mint" ->
                                MockResponse(
                                    body =
                                        """{"tag":"withdrawRequest","callback":"$base/w/cb","minWithdrawable":0,"maxWithdrawable":1000,"mintPubkey":"$pubkey"}"""
                                )
                            "/p/cb" -> {
                                val amount = url.queryParameter("amount")!!.toLong()
                                val q = Cp1.decode(url.queryParameter("comment")!!)!!.toHex()
                                if (mints) {
                                    minted[q] = amount - feeMsat
                                    mintedTo = q
                                }
                                val hash = if (wrongInvoice) "00".repeat(32) else Payer.sha256Hex(metadata)
                                MockResponse(body = """{"pr":"${TestInvoices.invoice(amount, null, hash)}","routes":[]}""")
                            }
                            "/w" -> {
                                val q = url.queryParameter("p")?.let { Cp1.decode(it)?.toHex() }
                                val value = minted[q] ?: return MockResponse(body = """{"status":"ERROR","reason":"Unknown note."}""")
                                MockResponse(
                                    body =
                                        """{"tag":"withdrawRequest","callback":"$base/w/cb","minWithdrawable":$value,"maxWithdrawable":$value,"mintPubkey":"$pubkey"}"""
                                )
                            }
                            else -> MockResponse(code = 404)
                        }
                    }
                }
            server.start()
        }

        override fun close() = server.close()
    }
}
