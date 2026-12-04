package whitewallet.app

import androidx.work.ListenableWorker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorEngine
import whitewallet.core.tor.TorLifecycle
import whitewallet.lnurlcash.client.RouteRefused

/** A background sync keeps Tor running while it refreshes, and tries again next time when Tor didn't start. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncTorTest {
    private class Engine : TorEngine {
        var running = false

        override suspend fun start(onProgress: (Int) -> Unit, onStopped: () -> Unit): SocksAddress =
            SocksAddress("127.0.0.1", 9050).also { running = true }

        override suspend fun newIdentity() = Unit

        override suspend fun stop() {
            running = false
        }
    }

    @Test
    fun syncHoldsTorWhileRefreshing() = runTest {
        val engine = Engine()
        val tor =
            TorLifecycle(
                engine,
                backgroundScope,
                startWaitMillis = 120_000,
                stopAfterMillis = 300_000,
                answerWaitMillis = 10_000,
                startAgainAfterMillis = 60_000,
            )
        var runningLate = false
        val result =
            sync(tor) {
                tor.socks()
                delay(600_000)
                runningLate = engine.running
            }
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(runningLate, "Tor stays up for the whole refresh")
        advanceTimeBy(301_000)
        assertFalse(engine.running, "and stops a grace period after it")
    }

    @Test
    fun torFailedRetriesLater() = runTest {
        val tor =
            TorLifecycle(
                Engine(),
                backgroundScope,
                startWaitMillis = 120_000,
                stopAfterMillis = 300_000,
                answerWaitMillis = 10_000,
                startAgainAfterMillis = 60_000,
            )
        val result = sync(tor) { throw RouteRefused("mint.onion", RouteRefused.Reason.TorUnavailable) }
        assertEquals(ListenableWorker.Result.retry(), result)
    }
}
