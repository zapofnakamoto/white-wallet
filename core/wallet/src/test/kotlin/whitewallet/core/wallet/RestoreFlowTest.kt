package whitewallet.core.wallet

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * A restore as a user goes through it: the recovery phrase alone first ([Wallet.restore] without a mint), then the mint, whose scan finds
 * what the phrase holds there ([Wallet.addMint]); a scan that stopped is gone on with from the add screen ("Try again", [Wallet.addMint]
 * again) or from the main screen's "Scan not finished" card ("Scan for notes", [Wallet.scan]).
 */
class RestoreFlowTest {
    private companion object {
        const val PHRASE = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

        /** A valid key that isn't the mint's ([LookupMint.PUBKEY]). */
        const val OTHER_KEY = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
    }

    private val clock = 1_800_000_000_000L
    private val settings =
        WalletSettings(
            scanStopAfterUnusedKeys = 8,
            scanStopAfterUnusedShares = 2,
            scanLookupsAtOnce = 4,
            scanRateLimitedFirstWaitMillis = 10,
            scanRateLimitedLongestWaitMillis = 20,
            scanRateLimitedMaxWaitMillis = 60,
        )
    private val keys = { mint: LookupMint -> testKeys(PHRASE.split(" "), mint.host) }

    private fun wallet() = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), settings = settings, now = { clock })

    private suspend fun Wallet.unfinished() = unscannedMints.first().map { it.host }

    @Test
    fun `a scan the mint rate-limits to a stop keeps what it found, goes on past it, and finds the rest once the mint answers`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val key = { index: Long -> keys(mint).pubkey(KeySet.Wallet, index).toHex() }
                val first = (0L..3).map(key)
                for (q in first) mint.lookups[q] = LookupMint.note(1_000)
                mint.lookups[key(6)] = LookupMint.note(5_000)
                val wallet = wallet()

                // The phrase alone: no mint is asked.
                assertIs<RestoreResult.Restored>(wallet.restore(PHRASE, null, "Main"))
                assertEquals(0, mint.lookupsAsked.get())

                // The mint answers the first lookups, then `rate limited` for as long as it is asked: the scan waits the most it may,
                // stops.
                mint.rateLimitedAfter.set(4)
                mint.rateLimitedFor.set(Int.MAX_VALUE)
                var toldToWait = false
                assertIs<ConnectResult.Failed>(wallet.addMint(mint.host) { if (it.mintAskedToWait) toldToWait = true })
                assertTrue(toldToWait, "the screen said the mint asked to wait")
                assertEquals(listOf(mint.host), wallet.unfinished(), "the mint stays, its scan not finished")
                assertEquals(4_000, wallet.balanceMsat.first(), "what was found until then stays")

                // "Try again" while the mint still limits: stops again, past the notes it has, and nothing is lost.
                mint.keysAsked.clear()
                assertIs<ConnectResult.Failed>(wallet.addMint(mint.host))
                assertEquals(emptyList(), mint.keysAsked.filter { it in first }, "the keys of the notes found aren't asked for again")
                assertTrue(key(4) in mint.keysAsked, "it goes on at the key after them")
                assertEquals(listOf(mint.host), wallet.unfinished())
                assertEquals(4_000, wallet.balanceMsat.first())

                // "Scan for notes" from the main screen while it still limits: the same.
                assertEquals(listOf(mint.host), wallet.scan().stoppedAt)
                assertEquals(listOf(mint.host), wallet.unfinished())
                assertEquals(4_000, wallet.balanceMsat.first())

                // The mint answers again: the scan comes to its end, and the note past the stop is there.
                mint.rateLimitedFor.set(0)
                assertEquals(emptyList(), wallet.scan().stoppedAt)
                assertEquals(emptyList(), wallet.unfinished(), "the mint's scan is finished")
                assertEquals(9_000, wallet.balanceMsat.first(), "the note past where it stopped was found")
            }
        }

    @Test
    fun `a mint whose signing key changes during the scan stops it, and the scan finds the rest once the key matches again`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val key = { index: Long -> keys(mint).pubkey(KeySet.Wallet, index).toHex() }
                for (index in 0L..3) mint.lookups[key(index)] = LookupMint.note(1_000)
                // The fifth note comes signed for by another key, as from a proxy in front of the mint; the one after is fine.
                mint.lookups[key(5)] = LookupMint.note(2_000).replace(LookupMint.PUBKEY, OTHER_KEY)
                mint.lookups[key(6)] = LookupMint.note(5_000)
                val wallet = wallet()
                assertIs<RestoreResult.Restored>(wallet.restore(PHRASE, null, "Main"))

                val failed = assertIs<ConnectResult.Failed>(wallet.addMint(mint.host))
                assertEquals(MintRefusal.KeyChanged, assertIs<OnboardResult.MintInvalid>(failed.result).refusal)
                assertEquals(setOf(mint.host), wallet.mintsWithChangedKey.first())
                assertEquals(listOf(mint.host), wallet.unfinished(), "the mint stays, its scan not finished")
                assertEquals(4_000, wallet.balanceMsat.first(), "what was found before stays, and the note under the other key isn't taken")

                // The key matches again: "Scan for notes" comes to its end.
                mint.lookups[key(5)] = LookupMint.note(2_000)
                assertEquals(emptyList(), wallet.scan().stoppedAt)
                assertEquals(emptySet(), wallet.mintsWithChangedKey.first())
                assertEquals(emptyList(), wallet.unfinished())
                assertEquals(11_000, wallet.balanceMsat.first())
            }
        }

    @Test
    fun `a scan the app is closed during shows as not finished when it opens again, and a scan finds the rest`() =
        runBlocking<Unit> {
            LookupMint().use { mint ->
                val key = { index: Long -> keys(mint).pubkey(KeySet.Wallet, index) }
                for (index in 0L..3) mint.lookups[key(index).toHex()] = LookupMint.note(1_000)
                mint.lookups[key(6).toHex()] = LookupMint.note(5_000)
                // The app as it runs until it is closed: one lookup of the scan never comes back.
                val reached = CountDownLatch(1)
                val closed = CountDownLatch(1)
                val lost = Cp1.encode(key(5))
                val untilClosed = Interceptor { chain ->
                    if (chain.request().url.queryParameter("p") == lost) {
                        reached.countDown()
                        closed.await(30, TimeUnit.SECONDS)
                        throw IOException("the app was closed")
                    }
                    chain.proceed(chain.request())
                }
                val store = InMemoryWalletStore()
                val seeds = InMemorySeedStore()
                val client = LnurlcashClient(http = LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(untilClosed).build())
                val before = Wallet(store, seeds, client, settings = settings, now = { clock })
                assertIs<RestoreResult.Restored>(before.restore(PHRASE, null, "Main"))
                val adding = launch(Dispatchers.Default) { before.addMint(mint.host) }
                assertTrue(reached.await(10, TimeUnit.SECONDS), "the scan got past the first notes")

                // The app opens again on what it had stored: nothing of the scan that ran is left but that.
                val after = Wallet(store, seeds, LnurlcashClient(), settings = settings, now = { clock })
                assertEquals(listOf(mint.host), after.unfinished(), "the mint says its scan isn't finished")
                assertEquals(4_000, after.balanceMsat.first(), "what was found until then is there")
                assertEquals(emptyList(), after.scan().stoppedAt)
                assertEquals(emptyList(), after.unfinished())
                assertEquals(9_000, after.balanceMsat.first(), "the note past where it was cut off was found")

                closed.countDown()
                adding.join()
            }
        }
}
