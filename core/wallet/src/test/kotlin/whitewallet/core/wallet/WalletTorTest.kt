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
import whitewallet.core.model.Mint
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
    private val store = InMemoryWalletStore()
    private val onion = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"

    private fun TestScope.wallet() =
        Wallet(
                store,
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

    /** The active wallet with a mint at [host], held in the store as one the wallet added. */
    private suspend fun withMint(wallet: Wallet, host: String) {
        wallet.createWallet("Main")
        val walletId = checkNotNull(store.account(checkNotNull(store.currentAccountId()))).walletId
        store.saveMint(Mint(walletId, host, "http://$host/w", null, 1_000, 100_000_000, null, null))
    }

    @Test
    fun aTorOnlyMintInTheWalletShowsTheTorLineWithTheSwitchOff() = runTest {
        val wallet = wallet()
        tor.value = TorStatus.Starting(30)
        withMint(wallet, "mint.example")
        runCurrent()
        assertNull(wallet.torNote.value, "no Tor-only mint: nothing about Tor")
        assertEquals(false, wallet.usesTor.value)
        store.saveMint(
            Mint(
                checkNotNull(store.account(checkNotNull(store.currentAccountId()))).walletId,
                onion,
                "http://$onion/w",
                null,
                1_000,
                100_000_000,
                null,
                null,
            )
        )
        runCurrent()
        assertEquals(TorNote.Connecting(30), wallet.torNote.value)
        assertEquals(true, wallet.usesTor.value)
        // Only the switch makes the whole wallet wait for Tor: the other mints are reached directly meanwhile.
        assertNull(wallet.offlineReason.value)
    }

    @Test
    fun theSwitchAloneMeansTheWalletUsesTor() = runTest {
        val wallet = wallet()
        withMint(wallet, "mint.example")
        runCurrent()
        everything.value = true
        runCurrent()
        assertEquals(true, wallet.usesTor.value)
    }

    @Test
    fun theTorMarkShowsTorsStateWhileTheWalletUsesTor() = runTest {
        val wallet = wallet()
        withMint(wallet, onion)
        runCurrent()
        tor.value = TorStatus.Starting(30)
        runCurrent()
        assertEquals(TorStatus.Starting(30), wallet.torMark.value)
        tor.value = TorStatus.Ready
        runCurrent()
        assertEquals(TorStatus.Ready, wallet.torMark.value)
        tor.value = TorStatus.Failed
        runCurrent()
        assertEquals(TorStatus.Failed, wallet.torMark.value)
        // Offline, Tor can't connect: not connected, not failed.
        connection.value = Connection.Offline
        runCurrent()
        assertEquals(TorStatus.Off, wallet.torMark.value)
    }

    @Test
    fun noTorMarkWhileTheWalletDoesNotUseTor() = runTest {
        val wallet = wallet()
        withMint(wallet, "mint.example")
        runCurrent()
        tor.value = TorStatus.Ready
        runCurrent()
        assertNull(wallet.torMark.value)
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
