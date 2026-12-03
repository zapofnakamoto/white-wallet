package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import whitewallet.core.model.KeyCounter
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.spendDomain

/**
 * A mint may rate-limit a scan with `rate limited` (LUD-26 "Recovery", fd80cdd), which a wallet retries: a scan the user waits for waits
 * and asks that key again, up to [WalletSettings.scanRateLimitedMaxWaitMillis]; a refresh doesn't wait.
 */
class RateLimitedScanTest {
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
