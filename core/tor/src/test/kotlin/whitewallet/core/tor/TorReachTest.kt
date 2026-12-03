package whitewallet.core.tor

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
import whitewallet.core.model.TorStatus
import whitewallet.core.wallet.Connection

/** What Tor's state means for reaching the mints: to the wallet, and in what the screens say. */
@OptIn(ExperimentalCoroutinesApi::class)
class TorReachTest {
    private val connection = MutableStateFlow(Connection.Online)
    private val tor = MutableStateFlow<TorStatus>(TorStatus.Off)
    private val everything = MutableStateFlow<Boolean?>(false)
    private val mints = MutableStateFlow(emptyList<String>())
    private val onion = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"

    private fun TestScope.reach() = TorReach(connection, tor, everything, mints, backgroundScope).also { runCurrent() }

    @Test
    fun torStartingForEveryRequestIsPreparing() = runTest {
        val reach = reach()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        runCurrent()
        assertTrue(reach.preparing.value)
        tor.value = TorStatus.Ready
        runCurrent()
        assertFalse(reach.preparing.value)
    }

    @Test
    fun aTorThatFailedOrHasNotStartedIsNotPreparing() = runTest {
        val reach = reach()
        everything.value = true
        runCurrent()
        assertFalse(reach.preparing.value, "the first request starts Tor")
        tor.value = TorStatus.Failed
        runCurrent()
        assertFalse(reach.preparing.value, "requests are still tried: the next one starts Tor again")
        assertEquals(TorNote.Failed, reach.note.value)
    }

    @Test
    fun notPreparingWithTheSwitchOff() = runTest {
        val reach = reach()
        tor.value = TorStatus.Starting(40)
        runCurrent()
        assertFalse(reach.preparing.value, "only an onion mint's request waits")
    }

    @Test
    fun thePhoneOfflineIsNotTorPreparing() = runTest {
        val reach = reach()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        connection.value = Connection.Offline
        runCurrent()
        assertFalse(reach.preparing.value, "the phone's connection says it")
    }

    @Test
    fun aTorOnlyMintInTheWalletShowsTheTorLineWithTheSwitchOff() = runTest {
        val reach = reach()
        tor.value = TorStatus.Starting(30)
        mints.value = listOf("mint.example")
        runCurrent()
        assertNull(reach.note.value, "no Tor-only mint: nothing about Tor")
        assertEquals(false, reach.uses.value)
        mints.value = listOf("mint.example", onion)
        runCurrent()
        assertEquals(TorNote.Connecting(30), reach.note.value)
        assertEquals(true, reach.uses.value)
        // Only the switch makes the whole wallet wait for Tor: the other mints are reached directly meanwhile.
        assertFalse(reach.preparing.value)
    }

    @Test
    fun theSwitchAloneMeansTheWalletUsesTor() = runTest {
        val reach = reach()
        mints.value = listOf("mint.example")
        everything.value = true
        runCurrent()
        assertEquals(true, reach.uses.value)
    }

    @Test
    fun theTorMarkShowsTorsStateWhileTheWalletUsesTor() = runTest {
        val reach = reach()
        mints.value = listOf(onion)
        tor.value = TorStatus.Starting(30)
        runCurrent()
        assertEquals(TorStatus.Starting(30), reach.mark.value)
        tor.value = TorStatus.Ready
        runCurrent()
        assertEquals(TorStatus.Ready, reach.mark.value)
        tor.value = TorStatus.Failed
        runCurrent()
        assertEquals(TorStatus.Failed, reach.mark.value)
        // Offline, Tor can't connect: not connected, not failed.
        connection.value = Connection.Offline
        runCurrent()
        assertEquals(TorStatus.Off, reach.mark.value)
    }

    @Test
    fun noTorMarkWhileTheWalletDoesNotUseTor() = runTest {
        val reach = reach()
        mints.value = listOf("mint.example")
        tor.value = TorStatus.Ready
        runCurrent()
        assertNull(reach.mark.value)
    }

    @Test
    fun onionSilenceNotCountedWhileTorStarting() = runTest {
        val reach = reach()
        tor.value = TorStatus.Starting(10)
        assertFalse(reach.silenceCounts("mint.onion"))
        tor.value = TorStatus.Ready
        assertTrue(reach.silenceCounts("mint.onion"))
    }

    @Test
    fun clearnetSilenceCountedWhileTorStarting() = runTest {
        val reach = reach()
        tor.value = TorStatus.Starting(10)
        assertTrue(reach.silenceCounts("mint.example"))
    }

    @Test
    fun noSilenceCountsBeforeTheSwitchIsRead() = runTest {
        val reach = reach()
        everything.value = null
        assertFalse(reach.silenceCounts("mint.example"), "the request waits for the setting: it may go through Tor")
    }

    @Test
    fun noSilenceCountsOverANetworkNotKnownToReachTheInternet() = runTest {
        val reach = reach()
        connection.value = Connection.Unverified
        assertFalse(reach.silenceCounts("mint.example"))
    }

    @Test
    fun theTorLineFollowsTorButNotThePhone() = runTest {
        val reach = reach()
        everything.value = true
        tor.value = TorStatus.Starting(30)
        runCurrent()
        assertEquals(TorNote.Connecting(30), reach.note.value)
        tor.value = TorStatus.Failed
        runCurrent()
        assertEquals(TorNote.Failed, reach.note.value)
        connection.value = Connection.Offline
        runCurrent()
        assertNull(reach.note.value, "the phone's own offline line says it")
    }

    @Test
    fun theTorLineForAnOnionHostWithTheSwitchOff() = runTest {
        val reach = reach()
        tor.value = TorStatus.Starting(55)
        val notes = mutableListOf<TorNote?>()
        backgroundScope.launch { reach.noteFor("abc.onion").collect { notes += it } }
        backgroundScope.launch { reach.noteFor("mint.example").collect { notes += it } }
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(55), null), notes)
        connection.value = Connection.Offline
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(55), null, null), notes, "offline, the phone's own line says so")
    }

    @Test
    fun theTorLineWithNoHostYetWhenEverythingGoesThroughTor() = runTest {
        val reach = reach()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        val notes = mutableListOf<TorNote?>()
        // A screen that knows no host yet (an empty input, a bare invoice): its request still waits for Tor.
        backgroundScope.launch { reach.noteFor(null).collect { notes += it } }
        runCurrent()
        assertEquals(listOf<TorNote?>(TorNote.Connecting(40)), notes)
    }

    @Test
    fun everythingFollowsTheSwitch() = runTest {
        val reach = reach()
        assertFalse(reach.everything.value)
        everything.value = true
        runCurrent()
        assertTrue(reach.everything.value)
        assertFalse(reach.torOnly("mint.example"), "reached through Tor, but not only through it")
        assertTrue(reach.torOnly("ABC.onion."))
    }

    @Test
    fun aHostIsReachedThroughTorWhenItIsTorOnlyOrTheSwitchIsOn() = runTest {
        val reach = reach()
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { reach.throughTor(MutableStateFlow<String?>("mint.example")).collect { seen += it } }
        backgroundScope.launch { reach.throughTor(MutableStateFlow<String?>(onion)).collect { seen += it } }
        runCurrent()
        assertEquals(listOf(false, true), seen)
        everything.value = true
        runCurrent()
        assertEquals(listOf(false, true, true), seen)
    }

    @Test
    fun withoutTorNothingIsSaidOfIt() = runTest {
        val reach = TorReach.none()
        assertFalse(reach.preparing.value)
        assertNull(reach.note.value)
        assertNull(reach.mark.value)
        assertTrue(reach.silenceCounts("mint.example"))
    }

    @Test
    fun aTorThatFailedForEveryRequestIsAPreparationThatFailed() = runTest {
        val reach = reach()
        everything.value = true
        tor.value = TorStatus.Starting(40)
        runCurrent()
        assertFalse(reach.preparationFailed())
        tor.value = TorStatus.Failed
        runCurrent()
        assertTrue(reach.preparationFailed(), "not offline anymore, and not back")
        tor.value = TorStatus.Ready
        assertFalse(reach.preparationFailed())
        // With the switch off, only an onion mint's requests wait for Tor: the wallet was never offline for it.
        everything.value = false
        tor.value = TorStatus.Failed
        assertFalse(reach.preparationFailed())
    }
}
