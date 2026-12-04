@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.core.model.TorStatus

class TorLifecycleTest {
    /** The phone has a connection. */
    private val offline = MutableStateFlow(false)

    private fun TestScope.tor(engine: TorEngine) =
        TorLifecycle(
            engine,
            backgroundScope,
            startWaitMillis = 120_000,
            stopAfterMillis = 300_000,
            answerWaitMillis = 10_000,
            startAgainAfterMillis = 60_000,
            offline = offline,
        )

    @Test
    fun startsOnDemandAndReportsProgress() = runTest {
        val tor = tor(FakeTorEngine())
        assertEquals(TorStatus.Off, tor.status.value)
        val seen = mutableListOf<TorStatus>()
        backgroundScope.launch { tor.status.collect { seen += it } }
        // The collector follows before anything is asked of Tor.
        runCurrent()
        tor.hold().use { assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks()) }
        runCurrent()
        // Starting(0) may be replaced before a collector sees it (a StateFlow keeps only the latest).
        val progress = seen.filterNot { it == TorStatus.Starting(0) }
        assertEquals(listOf(TorStatus.Off, TorStatus.Starting(10), TorStatus.Starting(60), TorStatus.Ready), progress)
    }

    @Test
    fun torDyingWhileReadyIsOffAndTheNextRequestStartsItAgain() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val hold = tor.hold()
        tor.socks()
        assertEquals(TorStatus.Ready, tor.status.value)
        engine.dies()
        runCurrent()
        // Not Ready: a mint's silence now isn't the mint's.
        assertEquals(TorStatus.Off, tor.status.value)
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks())
        assertEquals(2, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
        hold.close()
    }

    @Test
    fun aLateWordFromAnEarlierRunDoesNotTakeReadyBack() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val hold = tor.hold()
        tor.socks()
        engine.dies()
        runCurrent()
        tor.socks()
        engine.earlierRunSaysStopped()
        runCurrent()
        assertEquals(TorStatus.Ready, tor.status.value)
        hold.close()
    }

    @Test
    fun startsWhileTheAppIsOpenAndTheWalletUsesTor() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val foreground = MutableStateFlow(false)
        val uses = MutableStateFlow(false)
        val proxy = MutableStateFlow<SocksAddress?>(null)
        backgroundScope.launch { tor.startWhileUsed(foreground, uses, proxy) }
        // The app open, but the wallet doesn't use Tor: nothing.
        foreground.value = true
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts)
        // A Tor-only mint added, or the switch on: Tor starts, with nothing asked of it yet.
        uses.value = true
        advanceTimeBy(3_000)
        assertEquals(1, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun notStartedInTheBackgroundNorWithADevelopersProxy() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val foreground = MutableStateFlow(false)
        val proxy = MutableStateFlow<SocksAddress?>(SocksAddress("127.0.0.1", 8119))
        backgroundScope.launch { tor.startWhileUsed(foreground, MutableStateFlow(true), proxy) }
        advanceTimeBy(3_000)
        foreground.value = true
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts, "the proxy stands in for the app's Tor")
        proxy.value = null
        advanceTimeBy(3_000)
        assertEquals(1, engine.starts)
    }

    @Test
    fun goingOfflineGivesUpAStartUnderWayAtOnce() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        runCurrent()
        val hold = tor.hold()
        val asked = async { tor.socks() }
        advanceTimeBy(5_000)
        assertTrue(tor.status.value is TorStatus.Starting)
        offline.value = true
        runCurrent()
        assertNull(asked.await(), "nobody waits out a start that can't succeed")
        assertEquals(5_000, currentTime)
        assertEquals(TorStatus.Off, tor.status.value, "given up, not failed")
        assertFalse(tor.failedLately())
        assertFalse(engine.running)
        // Still offline: asked again, not started again.
        assertNull(tor.socks())
        assertEquals(1, engine.starts)
        assertEquals(5_000, currentTime)
        // Back online, the very next request starts it afresh.
        offline.value = false
        engine.hangs = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks())
        assertEquals(2, engine.starts)
        hold.close()
    }

    @Test
    fun aStartGivenUpOfflineIsAnsweredAsOfflineBeforeTorHasStopped() = runTest {
        // Tor takes its time to stop, and the phone is back before it has.
        val engine = FakeTorEngine(hangs = true, stopMillis = 5_000)
        val tor = tor(engine)
        val hold = tor.hold()
        val asked = async { tor.ask() }
        advanceTimeBy(2_000)
        offline.value = true
        runCurrent()
        offline.value = false
        assertEquals(TorAnswer.Offline, asked.await(), "why is said by Tor's keeper, not guessed from the connection afterwards")
        assertEquals(2_000, currentTime, "nobody waits for Tor to stop")
        hold.close()
    }

    @Test
    fun aConnectionGoneForAMomentWhileTheAppIsOpenStartsTorAgain() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(null)) }
        advanceTimeBy(2_000)
        assertEquals(1, engine.starts)
        offline.value = true
        runCurrent()
        assertEquals(TorStatus.Off, tor.status.value)
        engine.hangs = false
        offline.value = false
        advanceTimeBy(3_000)
        assertEquals(2, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun aStartRidesOutAConnectionGoneForAMoment() = runTest {
        val engine = FakeTorEngine(progress = listOf(10, 30, 60, 90))
        val tor = TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, offline = offline, startOfflineWaitMillis = 3_000)
        val hold = tor.hold()
        val asked = async { tor.socks() }
        advanceTimeBy(1_000)
        // Wi-Fi gone, mobile data there a second later.
        offline.value = true
        advanceTimeBy(1_000)
        offline.value = false
        assertEquals(SocksAddress("127.0.0.1", 9050), asked.await(), "the start goes on, on the new network")
        assertEquals(1, engine.starts)
        advanceTimeBy(10_000)
        assertEquals(TorStatus.Ready, tor.status.value, "the wait that began offline ended with it")
        hold.close()
    }

    @Test
    fun aStartIsGivenUpOnceThePhoneStayedOffline() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, offline = offline, startOfflineWaitMillis = 3_000)
        val hold = tor.hold()
        val asked = async { tor.ask() }
        advanceTimeBy(5_000)
        offline.value = true
        assertEquals(TorAnswer.Offline, asked.await())
        assertEquals(8_000, currentTime)
        assertEquals(TorStatus.Off, tor.status.value)
        hold.close()
    }

    @Test
    fun aStartThatEndsWithoutTorWhileThePhoneIsOfflineIsNotAFailure() = runTest {
        val engine = FakeTorEngine(throws = true)
        val tor =
            TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, offline = offline, startOfflineWaitMillis = 30_000)
        val hold = tor.hold()
        val asked = async { tor.ask() }
        advanceTimeBy(500)
        // Offline before the start has ended, and not yet for long enough to give it up.
        offline.value = true
        assertEquals(TorAnswer.Offline, asked.await())
        assertEquals(TorStatus.Off, tor.status.value, "says nothing about Tor")
        assertFalse(tor.failedLately())
        hold.close()
    }

    @Test
    fun aTorThatRunsAnswersNothingWhileThePhoneIsOffline() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val hold = tor.hold()
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks())
        offline.value = true
        assertEquals(TorAnswer.Offline, tor.ask(), "nothing gets through it now")
        assertEquals(TorStatus.Ready, tor.status.value)
        offline.value = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks())
        assertEquals(1, engine.starts)
        hold.close()
    }

    @Test
    fun goingOfflineLeavesATorThatRunsAlone() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val hold = tor.hold()
        tor.socks()
        offline.value = true
        runCurrent()
        assertEquals(TorStatus.Ready, tor.status.value)
        assertTrue(engine.running)
        hold.close()
    }

    @Test
    fun startWaitEndsInFailed() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        assertNull(tor.socks())
        assertEquals(TorStatus.Failed, tor.status.value)
        assertFalse(engine.running, "a start that didn't finish is stopped")
        engine.hangs = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks(), "the next request starts again")
        assertEquals(2, engine.starts)
    }

    @Test
    fun engineFailingEndsInFailedAndTriesAgain() = runTest {
        val engine = FakeTorEngine(throws = true)
        val tor = tor(engine)
        assertNull(tor.socks())
        assertEquals(TorStatus.Failed, tor.status.value)
        assertFalse(engine.running, "a start that failed is stopped")
        engine.throws = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.hold().use { tor.socks() })
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun progressAfterReadyKeepsReady() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        tor.hold().use {
            tor.socks()
            engine.lastProgress?.invoke(100)
            assertEquals(TorStatus.Ready, tor.status.value)
        }
    }

    @Test
    fun stopsAfterGraceWithoutHolds() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        tor.hold().use { tor.socks() }
        advanceTimeBy(299_000)
        assertTrue(engine.running)
        advanceTimeBy(2_000)
        assertFalse(engine.running)
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun holdKeepsItRunning() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val foreground = tor.hold()
        tor.socks()
        advanceTimeBy(3_600_000)
        assertTrue(engine.running)
        foreground.close()
        advanceTimeBy(301_000)
        assertFalse(engine.running)
    }

    @Test
    fun aHoldDuringGraceCancelsTheStop() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        tor.hold().use { tor.socks() }
        advanceTimeBy(200_000)
        val again = tor.hold()
        advanceTimeBy(200_000)
        assertTrue(engine.running)
        again.close()
        advanceTimeBy(301_000)
        assertFalse(engine.running)
    }

    @Test
    fun startsOnlyOnceForRequestsAtOnce() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        tor.hold().use {
            val a = backgroundScope.launch { tor.socks() }
            val b = backgroundScope.launch { tor.socks() }
            a.join()
            b.join()
        }
        assertEquals(1, engine.starts)
    }

    @Test
    fun aHoldWhileTorStopsLeavesItOffAndTheNextRequestStartsIt() = runTest {
        val engine = FakeTorEngine(stopMillis = 1_000)
        val tor = tor(engine)
        tor.hold().use { tor.socks() }
        // The grace period is over and Tor is stopping when the app comes back.
        advanceTimeBy(300_500)
        val back = tor.hold()
        advanceTimeBy(2_000)
        assertFalse(engine.running)
        assertEquals(TorStatus.Off, tor.status.value, "not Ready: Tor has stopped")
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks())
        assertEquals(TorStatus.Ready, tor.status.value)
        back.close()
    }

    @Test
    fun aStopThatFailsAfterAFailedStartIsStillFailed() = runTest {
        val engine = FakeTorEngine(throws = true, stopThrows = true)
        val tor = tor(engine)
        assertNull(tor.socks())
        assertEquals(TorStatus.Failed, tor.status.value)
    }

    @Test
    fun torDyingWhileItStartsIsFailedAtOnce() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        val asked = backgroundScope.async { tor.hold().use { tor.socks() } }
        advanceTimeBy(5_000)
        assertEquals(TorStatus.Starting(60), tor.status.value)
        engine.dies()
        advanceTimeBy(1_000)
        // Not after the whole start wait: Tor is gone now.
        assertEquals(TorStatus.Failed, tor.status.value)
        assertNull(asked.await())
    }

    @Test
    fun torDyingWhileTheAppIsOpenIsStartedAgain() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(null)) }
        advanceTimeBy(3_000)
        assertEquals(TorStatus.Ready, tor.status.value)
        engine.dies()
        advanceTimeBy(3_000)
        assertEquals(2, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun staysUpWhileTheAppIsOpenAndStopsOnceTheWalletNoLongerUsesIt() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val uses = MutableStateFlow(true)
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), uses, MutableStateFlow(null)) }
        advanceTimeBy(3_600_000)
        assertTrue(engine.running, "held for as long as the app is open and the wallet uses Tor")
        // "Connect through Tor" switched off, no Tor-only mint: nothing keeps Tor, also with the app still open.
        uses.value = false
        advanceTimeBy(301_000)
        assertFalse(engine.running)
        assertEquals(TorStatus.Off, tor.status.value)
    }

    @Test
    fun aNewIdentityIsAskedOfARunningTorOnly() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        tor.newIdentity()
        runCurrent()
        assertEquals(0, engine.identities, "nothing runs: the next start has circuits of its own")
        assertEquals(0, engine.starts)
        val hold = tor.hold()
        tor.socks()
        tor.newIdentity()
        runCurrent()
        assertEquals(1, engine.identities)
        hold.close()
    }

    @Test
    fun aTorThatDoesNotStopKeepsNothingWaiting() = runTest {
        val engine = FakeTorEngine(hangs = true, commandsHang = true)
        val tor = tor(engine)
        // The start wait, then the wait for a stop that never returns: an answer still comes.
        assertNull(tor.socks())
        assertEquals(TorStatus.Failed, tor.status.value)
        engine.hangs = false
        engine.commandsHang = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.hold().use { tor.socks() }, "the next request is taken")
    }

    @Test
    fun aTorThatDoesNotAnswerANewIdentityKeepsNothingWaiting() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val hold = tor.hold()
        tor.socks()
        engine.commandsHang = true
        tor.newIdentity()
        assertEquals(0, engine.identities)
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.socks(), "requests go on")
        hold.close()
    }

    @Test
    fun anEngineCancellingByItselfIsAStartThatFailed() = runTest {
        val engine = FakeTorEngine(cancels = true)
        val tor = tor(engine)
        assertNull(tor.socks(), "answered, not left waiting")
        assertEquals(TorStatus.Failed, tor.status.value)
        engine.cancels = false
        assertEquals(SocksAddress("127.0.0.1", 9050), tor.hold().use { tor.socks() })
    }

    @Test
    fun notStartedWithoutAConnectionAlsoNotByARequest() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        offline.value = true
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(null)) }
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts, "Tor can't connect without the phone's connection")
        assertNull(tor.socks())
        assertEquals(0, engine.starts)
        assertEquals(TorStatus.Off, tor.status.value, "not started is not failed")
        offline.value = false
        advanceTimeBy(3_000)
        assertEquals(1, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun aFailureFromBeforeTheConnectionWasLostIsTriedAgainOnceItIsBack() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(null)) }
        advanceTimeBy(130_000)
        assertEquals(TorStatus.Failed, tor.status.value)
        offline.value = true
        advanceTimeBy(3_000)
        engine.hangs = false
        offline.value = false
        advanceTimeBy(3_000)
        assertEquals(2, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun aStartMadeWhileTheAppIsOpenThatFailedIsNotTriedAgainByItself() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = tor(engine)
        backgroundScope.launch { tor.startWhileUsed(MutableStateFlow(true), MutableStateFlow(true), MutableStateFlow(null)) }
        advanceTimeBy(600_000)
        assertEquals(1, engine.starts)
        assertEquals(TorStatus.Failed, tor.status.value)
    }

    @Test
    fun failedLatelyUntilSomeTimePassedOrTorStarted() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val tor = TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, testScheduler.timeSource)
        assertFalse(tor.failedLately())
        assertNull(tor.socks())
        assertTrue(tor.failedLately())
        advanceTimeBy(59_000)
        assertTrue(tor.failedLately())
        advanceTimeBy(2_000)
        assertFalse(tor.failedLately())
        // Failed again, then started: nothing failed lately.
        assertNull(tor.socks())
        assertTrue(tor.failedLately())
        engine.hangs = false
        tor.hold().use { tor.socks() }
        assertFalse(tor.failedLately())
    }
}
