package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.lnurlcash.client.LnurlcashClient

/** What the wallet makes of how its mints are reached ([Reachability]), whoever answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReachabilityTest {
    private val phone = MutableStateFlow(Connection.Online)
    private val settingUp = MutableStateFlow(false)
    private var counts = true
    private var failed = false
    private var otherWallets = 0

    private val reach =
        object : Reachability {
            override val connection: StateFlow<Connection> = phone
            override val preparing: StateFlow<Boolean> = settingUp

            override fun silenceCounts(host: String): Boolean = counts

            override fun preparationFailed(): Boolean = failed

            override suspend fun anotherWallet() {
                otherWallets++
            }
        }

    private fun TestScope.wallet() =
        Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient(), reach = reach, scope = backgroundScope).also { runCurrent() }

    @Test
    fun offlineWhileTheWayToTheMintsIsSetUp() = runTest {
        val wallet = wallet()
        assertFalse(wallet.offline.value)
        settingUp.value = true
        runCurrent()
        assertTrue(wallet.offline.value)
    }

    @Test
    fun backOnceItIsSetUp() = runTest {
        settingUp.value = true
        val wallet = wallet()
        val backs = mutableListOf<Boolean>()
        backgroundScope.launch { wallet.followOffline { _, back -> backs += back } }
        runCurrent()
        settingUp.value = false
        runCurrent()
        assertEquals(listOf(false, true), backs)
    }

    @Test
    fun notBackWhenTheWayCouldNotBeSetUp() = runTest {
        settingUp.value = true
        val wallet = wallet()
        val told = mutableListOf<Pair<Boolean, Boolean>>()
        backgroundScope.launch { wallet.followOffline { offline, back -> told += offline to back } }
        runCurrent()
        failed = true
        settingUp.value = false
        runCurrent()
        // No longer offline, but nothing is asked again by itself: that would only set it up again.
        assertEquals(listOf(true to false, false to false), told)
        // The user's own try sets it up, and this time it is there.
        settingUp.value = true
        runCurrent()
        failed = false
        settingUp.value = false
        runCurrent()
        assertEquals(listOf(true to false, false to false, true to false, false to true), told)
    }

    @Test
    fun thePhonesOwnReturnIsOneWhateverTheSetUpCameToMeanwhile() = runTest {
        phone.value = Connection.Offline
        // Set up while the phone had no connection: it failed, which says nothing about now.
        failed = true
        val wallet = wallet()
        val backs = mutableListOf<Boolean>()
        backgroundScope.launch { wallet.followOffline { _, back -> backs += back } }
        runCurrent()
        phone.value = Connection.Online
        runCurrent()
        assertEquals(listOf(false, true), backs)
    }

    @Test
    fun noWaitForAVerifiedNetworkWhenOnlyTheWayWasSetUp() = runTest {
        // A network the system can't check: never Online.
        phone.value = Connection.Unverified
        settingUp.value = true
        val wallet = wallet()
        assertTrue(wallet.offline.value)
        settingUp.value = false
        runCurrent()
        assertFalse(wallet.offline.value, "the phone's connection didn't change: there is nothing to wait for")
    }

    @Test
    fun anotherWalletIsToldBeforeItIsTheOneInUse() = runTest {
        val wallet = wallet()
        val first = (wallet.createWallet("One") as CreateAccountResult.Created).accountId
        assertEquals(0, otherWallets, "nothing came before the first")
        wallet.createWallet("Two")
        assertEquals(1, otherWallets)
        wallet.switchAccount(first)
        assertEquals(2, otherWallets)
        wallet.switchAccount(first)
        assertEquals(2, otherWallets, "the same wallet again")
    }

    @Test
    fun theOnlyWalletDeletedLeavesNothingForTheNextOne() = runTest {
        val wallet = wallet()
        wallet.createWallet("One")
        wallet.deleteActiveAccount()
        assertEquals(1, otherWallets, "its connections and circuits would serve the wallet made next")
        wallet.createWallet("Two")
        assertEquals(1, otherWallets, "nothing is left to drop")
    }

    @Test
    fun aSilentMintIsOnlyKeptWhenItsSilenceCounts() = runTest {
        val wallet = wallet()
        counts = false
        wallet.heardFrom("mint.example", answered = false)
        assertFalse(wallet.silenceCounts("mint.example"))
        counts = true
        assertTrue(wallet.silenceCounts("mint.example"))
    }

    @Test
    fun aLinkReachesItsHost() = runTest {
        val wallet = wallet()
        assertEquals("abc.onion", wallet.linkHost("pay@abc.onion"))
        assertEquals("mint.example", wallet.linkHost("lnurlw://mint.example/w/1"))
        assertNull(wallet.linkHost("lnbc1invoice"))
    }

    @Test
    fun thePhonesConnectionAloneReachesEveryMintDirectly() {
        val alone = Reachability.of(phone)
        assertFalse(alone.preparing.value)
        assertTrue(alone.silenceCounts("mint.example"))
        phone.value = Connection.Unverified
        assertFalse(alone.silenceCounts("mint.example"))
    }
}
