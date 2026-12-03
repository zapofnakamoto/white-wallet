package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import whitewallet.core.model.KeyCounter
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.spendDomain

/**
 * A mint may rate-limit a scan with `rate limited` (LUD-26 "Recovery", fd80cdd), which a wallet retries: a scan the user waits for waits
 * and asks that key again, up to [WalletSettings.scanRateLimitedMaxWaitMillis]; a refresh doesn't wait.
 */
class RateLimitedScanTest {
    private companion object {
        const val PHRASE = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    }

    private val clock = 1_800_000_000_000L
    private val settings =
        WalletSettings(
            scanStopAfterUnusedKeys = 8,
            scanStopAfterUnusedShares = 2,
            scanLookupsAtOnce = 4,
            scanRateLimitedFirstWaitMillis = 10,
            scanRateLimitedLongestWaitMillis = 40,
            scanRateLimitedMaxWaitMillis = 400,
        )

    private suspend fun wallet(mint: LookupMint, settings: WalletSettings = this.settings): Pair<Wallet, String> {
        val store = InMemoryWalletStore()
        val wallet = Wallet(store, InMemorySeedStore(), LnurlcashClient(), settings = settings, now = { clock })
        val accountId = assertIs<CreateAccountResult.Created>(wallet.createAccount(mint.host, "Main")).accountId
        return wallet to accountId
    }

    @Test
    fun `a scan waits for a mint that answers rate limited, asks that key again and finishes`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val (wallet, _) = wallet(mint)
                mint.rateLimitedAfter.set(5)
                mint.rateLimitedFor.set(3)
                var toldToWait = false
                val result = wallet.scan { _, progress -> if (progress.mintAskedToWait) toldToWait = true }
                assertEquals(3, mint.rateLimited.get())
                assertEquals(emptyList(), result.stoppedAt, "finished")
                assertTrue(toldToWait, "the scan screen says the mint asked to wait")
            }
        }

    @Test
    fun `a scan stops at a mint that keeps answering rate limited once it waited the most it may, and the next one finishes`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val (wallet, _) = wallet(mint)
                mint.rateLimitedAfter.set(5)
                mint.rateLimitedFor.set(Int.MAX_VALUE)
                val started = System.nanoTime()
                assertEquals(listOf(mint.host), wallet.scan().stoppedAt)
                val waitedMillis = (System.nanoTime() - started) / 1_000_000
                assertTrue(waitedMillis >= 400, "waited $waitedMillis ms, the most it may")
                assertTrue(mint.rateLimited.get() in 2..20, "asked again after each wait, not in a loop: ${mint.rateLimited.get()}")

                mint.rateLimitedFor.set(0)
                assertEquals(emptyList(), wallet.scan().stoppedAt)
            }
        }

    @Test
    fun `a scan finishes at a mint that answers rate limited again and again, as long as it answers in between`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                // The most it may wait is for one stretch of `rate limited`, not for the whole scan: four waits in a row use it up.
                val (wallet, _) = wallet(mint, settings.copy(scanRateLimitedMaxWaitMillis = 100))
                mint.rateLimitedEvery.set(2)
                assertEquals(emptyList(), wallet.scan().stoppedAt, "finished")
                assertTrue(mint.rateLimited.get() > 4, "rate limited more often than one stretch may be: ${mint.rateLimited.get()}")
            }
        }

    @Test
    fun `the first wait is no longer than the longest wait`() =
        runBlocking<Unit> {
            // Each setting is within what it allows, and together they contradict: the longest wait is the one that holds.
            val contradicting = settings.copy(scanRateLimitedFirstWaitMillis = 60_000, scanRateLimitedMaxWaitMillis = 300_000)
            val run = LookupRun(contradicting, patient = true)
            assertNotNull(withTimeoutOrNull(5_000) { run.waitFor("mint.example") }, "waited the longest wait, not the first")
        }

    @Test
    fun `a refresh asks a rate-limited key again, alone, and goes on one at a time`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val (wallet, accountId) = wallet(mint, settings.copy(scanRateLimitedFirstWaitMillis = 60_000))
                (wallet.store as InMemoryWalletStore).setKeyIndex(accountId, spendDomain(mint.host), KeyCounter.Shares, 1)
                val keys = testKeys(wallet.recoveryPhrase(), mint.host)
                val key = { index: Long -> keys.pubkey(KeySet.Share(0), index).toHex() }
                mint.lookups[key(0)] = LookupMint.note(5_000)
                mint.lookups[key(2)] = LookupMint.note(7_000)
                // One of the first lookups, which go out together, is one too many for the mint.
                mint.rateLimitedOnce += key(1)
                wallet.refresh()
                assertEquals(1, mint.rateLimited.get())
                assertEquals(12_000, wallet.balanceMsat.first(), "the payment past the rate-limited key was found")
            }
        }

    @Test
    fun `a restore at a mint says when the mint asks it to wait`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val wallet = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), settings = settings, now = { clock })
                mint.rateLimitedFor.set(1)
                var toldToWait = false
                val restored = wallet.restore(PHRASE, mint.host, "Main") { if (it.mintAskedToWait) toldToWait = true }
                assertIs<RestoreResult.Restored>(restored)
                assertTrue(toldToWait, "whoever shows the restore can say the mint asked to wait")
            }
        }

    @Test
    fun `adding a mint says when another mint, looked through again, asks it to wait`() =
        runBlocking<Unit> {
            LookupMint().use { a ->
                LookupMint("127.0.0.1").use { b ->
                    val wallet = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), settings = settings, now = { clock })
                    assertIs<RestoreResult.Restored>(wallet.restore(PHRASE, a.host, "Main"))
                    // The second account holds a note at b: found there, it is then looked for at a, which is behind.
                    b.lookups[testKeys(PHRASE.split(' '), b.host, account = 1).pubkey(KeySet.Wallet, 0).toHex()] = LookupMint.note(5_000)
                    a.rateLimitedFor.set(1)
                    val shown = mutableListOf<ScanProgress>()
                    assertIs<ConnectResult.Connected>(wallet.addMint(b.host) { shown += it })
                    assertEquals(1, a.rateLimited.get(), "the other mint was looked through again, and asked to wait")
                    assertTrue(shown.any { it.mintAskedToWait }, "the screen says a mint asked to wait")
                    assertTrue(!shown.last().mintAskedToWait, "and no longer once it goes on")
                }
            }
        }

    @Test
    fun `a wait while the notes it holds are looked up shows how far that is`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val (wallet, _) = wallet(mint)
                mint.lookups[testKeys(wallet.recoveryPhrase(), mint.host).pubkey(KeySet.Wallet, 0).toHex()] = LookupMint.note(5_000)
                wallet.scan()
                assertEquals(5_000, wallet.balanceMsat.first(), "holds a note")

                val shown = mutableListOf<ScanProgress>()
                val result = wallet.scan { _, progress ->
                    // The keys are through and the held note comes next: its lookup is the one the mint limits.
                    if (progress.notesToCheck > 0 && shown.none { it.notesToCheck > 0 }) mint.rateLimitedFor.set(1)
                    shown += progress
                }
                assertEquals(emptyList(), result.stoppedAt)
                assertEquals(1, mint.rateLimited.get())
                val waiting = shown.single { it.mintAskedToWait }
                assertEquals(1, waiting.notesToCheck, "the wait shows the notes being looked up, not the keys before them")
            }
        }

    @Test
    fun `a refresh doesn't wait for a mint that answers rate limited`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val (wallet, accountId) = wallet(mint, settings.copy(scanRateLimitedFirstWaitMillis = 60_000))
                // Two shares handed out: addresses the phone doesn't know the names of, which a refresh looks for payments on.
                (wallet.store as InMemoryWalletStore).setKeyIndex(accountId, spendDomain(mint.host), KeyCounter.Shares, 2)
                mint.rateLimitedFor.set(Int.MAX_VALUE)
                val started = System.nanoTime()
                wallet.refresh()
                assertTrue(mint.rateLimited.get() > 0, "the refresh was rate limited")
                assertTrue((System.nanoTime() - started) / 1_000_000 < 30_000, "and went on without waiting")
            }
        }
}
