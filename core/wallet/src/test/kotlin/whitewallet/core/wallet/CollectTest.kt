@file:OptIn(RevealsNoteSecret::class)

package whitewallet.core.wallet

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.secp256k1.Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import whitewallet.core.model.Account
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.Spend
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.testkit.MockMint

/**
 * "Collect at home mint": notes on other mints move to the home mint when the move costs at most the fee cap. The account's notes start on
 * the mock mint ([MockMint]); its home mint is a [NotesTest.TargetMint].
 */
class CollectTest {
    private val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" ")
    private var clock = 1_800_000_000_000L

    private class Fixture(
        val mint: MockMint,
        val store: InMemoryWalletStore,
        val policies: NotePolicies,
        val wallet: Wallet,
        val keys: AccountKeys,
    ) {
        var next = 0L

        /** Notes paid to the address on the mock mint, found by a refresh. */
        suspend fun fund(vararg sats: Long) {
            sats.forEach { mint.credit(Cp1.encode(keys.pubkey(KeySet.Share(0), next++)), it * 1000) }
            wallet.refresh()
        }

        suspend fun on(host: String) =
            store.notes("a").first().filter { it.state == NoteState.Outstanding && it.host == host }.map { it.amountMsat }.sorted()

        suspend fun melts() = store.journal(JournalStatus.entries.toSet()).count { it.type == OperationType.Melt }

        /** Makes [host] the account's home mint, as the setting would (without connecting to it). */
        suspend fun moveHomeTo(host: String) = store.saveAccount(store.account("a")!!.copy(homeHost = host))
    }

    private fun withMint(vararg flags: String, defaults: CollectDefaults = CollectDefaults(), test: suspend Fixture.() -> Unit) =
        runBlocking<Unit> {
            assumeTrue(MockMint.available, "no conformance suite; run dev/conformance.sh")
            MockMint.start(*flags, *MockMint.SETTLES_MELTS_BY_LOOKUP).use { mint ->
                val store = InMemoryWalletStore()
                val policies = NotePolicies.InMemory(ManualStrategy.ID)
                val wallet = newWallet(store, policies, defaults)
                store.addAccount("a", "Main", PrimaryAddress("alice", mint.host))
                assertIs<ConnectResult.Connected>(wallet.connectMint(mint.host))
                Fixture(mint, store, policies, wallet, testKeys(words, mint.host)).test()
            }
        }

    /** A wallet over [store] and [policies], as the app builds one on every start. */
    private fun newWallet(store: InMemoryWalletStore, policies: NotePolicies, defaults: CollectDefaults = CollectDefaults()) =
        Wallet(
                store,
                InMemorySeedStore(mapOf("a" to words)),
                LnurlcashClient(),
                now = { clock },
                policies = policies,
                collectDefaults = defaults,
            )
            .apply { payWaitMillis = 3_000 }

    @Test
    fun `notes on another mint move home when the fee is under the cap`() = withMint {
        fund(30, 20)
        NotesTest.TargetMint(feeMsat = 1_000).use { home ->
            moveHomeTo(home.host)
            wallet.setCollectAtHome(true)
            assertEquals(emptyList(), on(mint.host))
            assertEquals(listOf(49_000L), on(home.host))
            val moved = store.activities("a").first().single { it.kind == ActivityKind.MovedMint }
            assertEquals(true, moved.automatic)
            assertEquals(listOf(Collected(mint.host, 49_000, 1_000)), wallet.lastPolicyRun.first()?.collected)
        }
    }

    @Test
    fun `a note claimed from a mint the wallet never used is collected right away`() =
        runBlocking<Unit> {
            assumeTrue(MockMint.available, "no conformance suite; run dev/conformance.sh")
            MockMint.start(*MockMint.SETTLES_MELTS_BY_LOOKUP).use { other ->
                NotesTest.TargetMint(feeMsat = 0).use { home ->
                    val store = InMemoryWalletStore()
                    val wallet =
                        Wallet(
                            store,
                            InMemorySeedStore(mapOf("a" to words)),
                            LnurlcashClient(),
                            now = { clock },
                            policies = NotePolicies.InMemory(ManualStrategy.ID),
                            collectDefaults = CollectDefaults(enabled = true),
                        )
                    wallet.payWaitMillis = 3_000
                    store.addAccount("a", "Main", null, host = home.host)
                    val bearer = Spend.Bearer(ByteVector32(Hex.decode("55".repeat(32))))
                    other.credit(bearer.h.toHex(), 21_000)
                    assertIs<ClaimResult.Claimed>(
                        wallet.claim(assertIs<ClaimPreview.Ready>(wallet.previewClaim("lnurlw://${other.host}/w?k1=${bearer.k1}")))
                    )
                    assertNotNull(store.mint(other.host), "the claimed note's mint is remembered")
                    val notes = store.notes("a").first().filter { it.state == NoteState.Outstanding }
                    assertEquals(listOf(home.host to 21_000L), notes.map { it.host to it.amountMsat })
                }
            }
        }

    @Test
    fun `collecting and the home mint are each account's, and only the active account's notes move`() = withMint {
        fund(30)
        NotesTest.TargetMint(feeMsat = 0).use { home ->
            // Another account of the same wallet, with another home, collects there.
            store.saveAccount(Account("b", "Savings", clock, walletId = "a", index = 1, homeHost = home.host))
            wallet.switchAccount("b")
            wallet.setCollectAtHome(true)
            wallet.refresh()
            assertEquals(true, wallet.collectAtHome.first())
            assertEquals(home.host, wallet.homeHost.first())
            assertEquals(listOf(30_000L), on(mint.host), "account a isn't active: its notes stay")
            assertEquals(0, melts())

            // Account a never chose to collect, and its home is where its notes are: nothing of b's settings applies to it.
            wallet.switchAccount("a")
            assertEquals(false, wallet.collectAtHome.first(), "its own setting")
            assertEquals(mint.host, wallet.homeHost.first(), "its own home")
            wallet.refresh()
            assertEquals(listOf(30_000L), on(mint.host))
            assertEquals(0, melts())

            // Once a collects at that mint too, its notes move there.
            moveHomeTo(home.host)
            wallet.setCollectAtHome(true)
            assertEquals(listOf(30_000L), on(home.host))
            assertEquals(home.host, store.homeOf("b"), "b's home is untouched")
        }
    }

    @Test
    fun `payments take the home mint's notes first, or the other mints' if the account says so`() = withMint {
        moveHomeTo("home.example")
        store.saveAccount(Account("b", "Savings", clock, walletId = "a", index = 1, homeHost = "third.example"))
        val order = { id: String -> listOf("other.example", "home.example", "third.example").sortedBy(runBlocking { wallet.payOrder(id) }) }
        assertEquals(listOf("home.example", "other.example", "third.example"), order("a"))
        wallet.setPayFromOtherMintsFirst(true)
        assertEquals(true, wallet.payFromOtherMintsFirst.first())
        assertEquals(listOf("other.example", "third.example", "home.example"), order("a"))
        assertEquals(listOf("third.example", "other.example", "home.example"), order("b"), "another account: its own home, its own order")
    }

    @Test
    fun `over the cap nothing is sent, until the cap allows it`() = withMint {
        fund(50)
        NotesTest.TargetMint(feeMsat = 2_000).use { home ->
            moveHomeTo(home.host)
            wallet.setCollectAtHome(true)
            assertEquals(listOf(50_000L), on(mint.host))
            assertEquals(0, melts(), "nothing was paid")
            assertEquals(
                listOf(NotCollected(mint.host, 50_000, NotCollected.Reason.FeeTooHigh(2_000, 2))),
                wallet.lastPolicyRun.first()?.notCollected,
            )

            wallet.setCollectFeeCap(5)
            assertEquals(listOf(48_000L), on(home.host))
        }
    }

    @Test
    fun `notes worth less than the home mint's fee stay`() = withMint {
        fund(3)
        NotesTest.TargetMint(feeMsat = 5_000).use { home ->
            moveHomeTo(home.host)
            wallet.setCollectFeeCap(100)
            wallet.setCollectAtHome(true)
            assertEquals(listOf(3_000L), on(mint.host))
            assertIs<NotCollected.Reason.TooSmall>(wallet.lastPolicyRun.first()?.notCollected?.single()?.reason)
        }
    }

    @Test
    fun `after a failed payment the mint is left alone for an hour`() =
        withMint("--meltAlwaysFails") {
            fund(30)
            NotesTest.TargetMint(feeMsat = 0, mints = false).use { home ->
                moveHomeTo(home.host)
                wallet.setCollectAtHome(true)
                assertEquals(1, melts())
                assertEquals(
                    NotCollected.Reason.Failed(NoteProblem.PaymentFailed),
                    wallet.lastPolicyRun.first()?.notCollected?.single()?.reason,
                )
                assertEquals(listOf(30_000L), on(mint.host), "the money is back")

                wallet.refresh()
                assertEquals(1, melts(), "no second payment right away")
                clock += 61 * 60_000L
                wallet.refresh()
                assertEquals(2, melts(), "tried again after the cooldown")
            }
        }

    @Test
    fun `a failed mint is still left alone after the app restarts`() =
        withMint("--meltAlwaysFails") {
            fund(30)
            NotesTest.TargetMint(feeMsat = 0, mints = false).use { home ->
                moveHomeTo(home.host)
                wallet.setCollectAtHome(true)
                assertEquals(1, melts())
                wallet.refresh()
                val rows = store.activities("a").first()

                clock += 10 * 60_000L
                newWallet(store, policies).refresh()
                assertEquals(1, melts(), "nothing sent inside the wait")
                assertEquals(rows, store.activities("a").first(), "no new history row")

                clock += 51 * 60_000L
                newWallet(store, policies).refresh()
                assertEquals(2, melts(), "tried again an hour after the failure")

                clock -= 24 * 60 * 60_000L
                newWallet(store, policies).refresh()
                assertEquals(3, melts(), "a clock set back a day doesn't make the wait a day longer")
            }
        }

    @Test
    fun `a brand sets how long a failed mint is left alone`() =
        withMint("--meltAlwaysFails", defaults = CollectDefaults(retryAfterMillis = 5 * 60_000L)) {
            fund(30)
            NotesTest.TargetMint(feeMsat = 0, mints = false).use { home ->
                moveHomeTo(home.host)
                wallet.setCollectAtHome(true)
                assertEquals(1, melts())
                clock += 4 * 60_000L
                wallet.refresh()
                assertEquals(1, melts(), "four minutes on, still left alone")
                clock += 2 * 60_000L
                wallet.refresh()
                assertEquals(2, melts(), "tried again after the brand's five minutes")
            }
        }

    @Test
    fun `a brand's fee caps to choose from, and its retry time`() {
        val brand = CollectDefaults.fromConfig("on", 3, feeCaps = "1, 3,20", retryAfterMillis = 600_000L)
        assertEquals(listOf(1, 3, 20), brand.feeCaps)
        assertEquals(600_000L, brand.retryAfterMillis)
        assertEquals(listOf(1, 3, 7, 20), brand.feeCapChoices(7), "an account's own cap stays selectable")
        assertEquals(listOf(1, 2, 5, 10), CollectDefaults.fromConfig("off", 2).feeCaps)
        assertFailsWith<IllegalArgumentException> { CollectDefaults(feeCaps = listOf(0, 2)) }
        assertFailsWith<IllegalArgumentException> { CollectDefaults(feeCaps = emptyList()) }
    }

    @Test
    fun `a payment still unsettled on that mint holds collecting back`() = withMint {
        fund(30)
        NotesTest.TargetMint(feeMsat = 0).use { home ->
            moveHomeTo(home.host)
            store.putJournal(
                JournalEntry(
                    "melt",
                    "a",
                    OperationType.Melt,
                    mint.host,
                    "http://${mint.host}/w",
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    "lnbc1",
                    JournalStatus.Unknown,
                    null,
                    clock,
                    clock,
                )
            )
            wallet.setCollectAtHome(true)
            assertEquals(listOf(30_000L), on(mint.host))
        }
    }

    @Test
    fun `the home mint's notes stay, and collecting is off unless chosen or the brand starts it on`() = withMint {
        fund(30)
        assertEquals(false, wallet.collectAtHome.first())
        wallet.setCollectAtHome(true)
        assertEquals(listOf(30_000L), on(mint.host), "already home")
        assertNull(wallet.lastPolicyRun.first()?.collected?.firstOrNull())
    }

    @Test
    fun `a brand can hide it or start it on`() =
        withMint(defaults = CollectDefaults(offered = false)) {
            assertEquals(false, wallet.collectAtHome.first())
            assertFailsWith<IllegalStateException> { wallet.setCollectAtHome(true) }
            val on = CollectDefaults.fromConfig("on", 5)
            assertEquals(CollectDefaults(offered = true, enabled = true, feeCapPercent = 5), on)
            assertEquals(CollectDefaults(offered = false, enabled = false, feeCapPercent = 2), CollectDefaults.fromConfig("hidden", 2))
            assertFailsWith<IllegalStateException> { CollectDefaults.fromConfig("sometimes", 2) }
            assertNotNull(Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), collectDefaults = on))
        }

    @Test
    fun `a brand can make every account collect, with no switch`() =
        withMint(defaults = CollectDefaults.fromConfig("always", 2)) {
            assertEquals(
                CollectDefaults(offered = false, enabled = true, feeCapPercent = 2, always = true),
                CollectDefaults.fromConfig("always", 2),
            )
            assertFailsWith<IllegalStateException> { wallet.setCollectAtHome(false) }
            assertEquals(true, wallet.collectAtHome.first())
            fund(30, 20)
            NotesTest.TargetMint(feeMsat = 1_000).use { home ->
                moveHomeTo(home.host)
                wallet.refresh()
                assertEquals(emptyList(), on(mint.host))
                assertEquals(listOf(49_000L), on(home.host))
            }
        }

    @Test
    fun `where notes are shown is a brand choice`() {
        assertEquals(NotesView.Hidden, NotesView.fromConfig(" Hidden "))
        assertEquals(NotesView.Tab, NotesView.fromConfig("tab"))
        assertFailsWith<IllegalStateException> { NotesView.fromConfig("drawer") }
    }

    @Test
    fun `which history filters there are is a brand choice`() {
        assertEquals(HistoryFilterOption.Types, HistoryFilterOption.fromConfig("types"))
        assertEquals(HistoryFilterOption.None, HistoryFilterOption.fromConfig(" None "))
        assertEquals(HistoryFilterOption.Maintenance, HistoryFilterOption.fromConfig("maintenance"))
        assertFailsWith<IllegalStateException> { HistoryFilterOption.fromConfig("all") }
    }

    @Test
    fun `which note actions there are is a brand choice`() {
        assertEquals(NoteAction.entries.toSet(), NoteAction.fromConfig(null))
        assertEquals(setOf(NoteAction.Share, NoteAction.Recheck), NoteAction.fromConfig(" share, Recheck "))
        assertEquals(setOf(NoteAction.Print), NoteAction.fromConfig("print"))
        assertEquals(emptySet<NoteAction>(), NoteAction.fromConfig(""))
        assertFailsWith<IllegalStateException> { NoteAction.fromConfig("share,burn") }
    }
}
