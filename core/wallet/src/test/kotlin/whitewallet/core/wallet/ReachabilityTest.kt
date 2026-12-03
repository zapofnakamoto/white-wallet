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

    private val reach =
        object : Reachability {
            override val connection: StateFlow<Connection> = phone
            override val preparing: StateFlow<Boolean> = settingUp

            override fun silenceCounts(host: String): Boolean = counts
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
