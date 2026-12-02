package whitewallet.core.wallet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.core.model.TorNote
import whitewallet.core.tor.TorStatus
import whitewallet.lnurl.Lnurl
import whitewallet.lnurlcash.client.LnurlcashClient

/** What Tor's state means to the wallet: offline while it starts for every request, and a silent mint not counted while it isn't ready. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalletTorTest {
    private val connection = MutableStateFlow(Connection.Online)
    private val tor = MutableStateFlow<TorStatus>(TorStatus.Off)
    private val everything = MutableStateFlow(false)

    private fun TestScope.wallet() =
        Wallet(
                InMemoryWalletStore(),
                InMemorySeedStore(),
                LnurlcashClient(),
                connection = connection,
                torStatus = tor,
                torForEverything = everything,
                needsTor = { everything.value || Lnurl.isOnion(it) },
                scope = backgroundScope,
            )
            .also { runCurrent() }

    @Test
    fun torStartingIsOfflineWhenForEverything() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        runCurrent()
        assertEquals(OfflineReason.TorStarting(40), wallet.offlineReason.value)
        assertTrue(wallet.offline.value)
    }

    @Test
    fun torFailedIsSaidButNotOffline() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Failed
        runCurrent()
        assertEquals(OfflineReason.TorFailed, wallet.offlineReason.value)
        assertFalse(wallet.offline.value, "requests are still tried: the next one starts Tor again")
    }

    @Test
    fun torOffWithTheSwitchOnIsNotOffline() = runTest {
        val wallet = wallet()
        everything.value = true
        runCurrent()
        assertNull(wallet.offlineReason.value, "the first request starts Tor")
        assertFalse(wallet.offline.value)
    }

    @Test
    fun torNotOfflineWhenSwitchOff() = runTest {
        val wallet = wallet()
        tor.value = TorStatus.Starting(40)
        runCurrent()
        assertNull(wallet.offlineReason.value, "only an onion mint's request waits")
        assertFalse(wallet.offline.value)
    }

    @Test
    fun phoneOfflineWinsOverTor() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Failed
        connection.value = Connection.Offline
        runCurrent()
        assertEquals(OfflineReason.Phone, wallet.offlineReason.value)
    }

    @Test
    fun torReadyIsBack() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Starting(10)
        runCurrent()
        val backs = mutableListOf<Boolean>()
        backgroundScope.launch { wallet.followOffline { _, back -> backs += back } }
        runCurrent()
        tor.value = TorStatus.Ready
        runCurrent()
        assertEquals(listOf(false, true), backs)
    }

    @Test
    fun onionSilenceNotCountedWhileTorStarting() = runTest {
        val wallet = wallet()
        tor.value = TorStatus.Starting(10)
        assertFalse(wallet.silenceCounts("mint.onion"))
        tor.value = TorStatus.Ready
        assertTrue(wallet.silenceCounts("mint.onion"))
    }

    @Test
    fun clearnetSilenceCountedWhileTorStarting() = runTest {
        val wallet = wallet()
        tor.value = TorStatus.Starting(10)
        assertTrue(wallet.silenceCounts("mint.example"))
    }

    @Test
    fun torNoteFollowsTheReasonButNotThePhone() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Starting(30)
        runCurrent()
        assertEquals(TorNote.Connecting(30), wallet.torNote.value)
        tor.value = TorStatus.Failed
        runCurrent()
        assertEquals(TorNote.Failed, wallet.torNote.value)
        connection.value = Connection.Offline
        runCurrent()
        assertNull(wallet.torNote.value, "the phone's own offline line says it")
    }

    @Test
    fun torNoteForAnOnionHostWithTheSwitchOff() = runTest {
        val wallet = wallet()
        tor.value = TorStatus.Starting(55)
        val notes = mutableListOf<TorNote?>()
        backgroundScope.launch { wallet.torNoteFor("abc.onion").collect { notes += it } }
        backgroundScope.launch { wallet.torNoteFor("mint.example").collect { notes += it } }
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(55), null), notes)
        connection.value = Connection.Offline
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(55), null, null), notes, "offline, the phone's own line says so")
    }

    @Test
    fun torNoteWithNoHostYetWhenEverythingGoesThroughTor() = runTest {
        val wallet = wallet()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        val notes = mutableListOf<TorNote?>()
        // A screen that knows no host yet (an empty input, a bare invoice): its request still waits for Tor.
        backgroundScope.launch { wallet.torNoteFor(null).collect { notes += it } }
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(40)), notes)
    }

    @Test
    fun aLinkReachesItsHost() = runTest {
        val wallet = wallet()
        assertEquals("abc.onion", wallet.linkHost("pay@abc.onion"))
        assertEquals("mint.example", wallet.linkHost("lnurlw://mint.example/w/1"))
        assertNull(wallet.linkHost("lnbc1invoice"))
    }

    @Test
    fun everythingThroughTorFollowsTheSwitch() = runTest {
        val wallet = wallet()
        assertFalse(wallet.everythingThroughTor.value)
        everything.value = true
        runCurrent()
        assertTrue(wallet.everythingThroughTor.value)
        assertFalse(wallet.torOnly("mint.example"), "reached through Tor, but not only through it")
        assertTrue(wallet.torOnly("ABC.onion."))
    }
}
