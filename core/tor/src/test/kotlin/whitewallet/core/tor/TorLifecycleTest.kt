@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class TorLifecycleTest {
    private fun TestScope.tor(engine: TorEngine) =
        TorLifecycle(engine, backgroundScope, startWaitMillis = 120_000, stopAfterMillis = 300_000)

    @Test
    fun startsOnDemandAndReportsProgress() = runTest {
        val tor = tor(FakeTorEngine())
        assertEquals(TorStatus.Off, tor.status.value)
        val seen = mutableListOf<TorStatus>()
        backgroundScope.launch { tor.status.collect { seen += it } }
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
}
