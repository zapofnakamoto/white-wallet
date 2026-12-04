@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import whitewallet.lnurlcash.client.Route
import whitewallet.lnurlcash.client.RouteMemory
import whitewallet.lnurlcash.client.RouteRefused

class TorRoutesTest {
    private val everything = MutableStateFlow<Boolean?>(false)
    private val devProxy = MutableStateFlow<SocksAddress?>(null)
    private val socks = Route.Socks("127.0.0.1", 9050, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)

    private fun TestScope.routes(
        engine: FakeTorEngine,
        tor: TorLifecycle = TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, testScheduler.timeSource, offline),
    ) = TorRoutes(tor, everything, devProxy, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)

    private val offline = MutableStateFlow(false)

    @Test
    fun clearnetDirectWhenSwitchOff() = runTest {
        val engine = FakeTorEngine()
        assertEquals(Route.Direct, routes(engine).withRoute("example.com") { it })
        assertEquals(0, engine.starts)
    }

    @Test
    fun onionPayeeStartsTor() = runTest {
        val engine = FakeTorEngine()
        assertEquals(socks, routes(engine).withRoute("PAYEE.onion.") { it })
        assertEquals(1, engine.starts)
    }

    @Test
    fun switchOnRoutesNextRequestThroughTor() = runTest {
        val engine = FakeTorEngine()
        val routes = routes(engine)
        assertEquals(Route.Direct, routes.withRoute("example.com") { it })
        everything.value = true
        val next = async { routes.withRoute("example.com") { it } }
        runCurrent()
        assertFalse(next.isCompleted, "waits for Tor, never direct")
        advanceTimeBy(3_000)
        assertEquals(socks, next.await())
    }

    @Test
    fun torUnavailableRefusesBeforeSending() = runTest {
        val engine = FakeTorEngine(hangs = true)
        var sent = false
        val refused = assertFailsWith<RouteRefused> { routes(engine).withRoute("mint.onion") { sent = true } }
        assertEquals(RouteRefused.Reason.TorUnavailable, refused.reason)
        assertFalse(sent)
    }

    @Test
    fun offlineARequestThatNeedsTorIsRefusedAtOnceAndTorIsNotStarted() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val routes = routes(engine)
        offline.value = true
        var sent = false
        val refused = assertFailsWith<RouteRefused> { routes.withRoute("mint.onion") { sent = true } }
        assertEquals(RouteRefused.Reason.Offline, refused.reason)
        everything.value = true
        assertFailsWith<RouteRefused> { routes.withRoute("example.com") { sent = true } }
        assertFalse(sent)
        assertEquals(0, engine.starts)
        assertEquals(0, currentTime, "no wait for a start that can't succeed")
        // Back online, the next request starts it.
        offline.value = false
        engine.hangs = false
        assertEquals(socks, routes.withRoute("mint.onion") { it })
    }

    @Test
    fun goingOfflineWhileTorStartsRefusesTheRequestAsOffline() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val routes = routes(engine)
        val memory = RouteMemory()
        val asked = async { assertFailsWith<RouteRefused> { withContext(memory) { routes.withRoute("mint.onion") {} } } }
        advanceTimeBy(5_000)
        offline.value = true
        runCurrent()
        // Back at once: the request still hears that it was the connection, not Tor.
        offline.value = false
        assertEquals(RouteRefused.Reason.Offline, asked.await().reason)
        assertEquals(5_000, currentTime, "the start isn't waited out")
        assertFalse(memory.unavailable, "nothing was learned about Tor")
    }

    @Test
    fun offlineNothingIsSentThroughATorThatRuns() = runTest {
        val engine = FakeTorEngine()
        val routes = routes(engine)
        assertEquals(socks, routes.withRoute("mint.onion") { it })
        offline.value = true
        var sent = false
        val refused = assertFailsWith<RouteRefused> { routes.withRoute("mint.onion") { sent = true } }
        assertEquals(RouteRefused.Reason.Offline, refused.reason, "not sent into a Tor that can't build a path")
        assertFalse(sent)
    }

    @Test
    fun offlineADirectRequestGoesOutAsBefore() = runTest {
        val engine = FakeTorEngine()
        offline.value = true
        assertEquals(Route.Direct, routes(engine).withRoute("example.com") { it })
    }

    @Test
    fun stopWaitsForRequestInFlight() = runTest {
        val engine = FakeTorEngine()
        val routes = routes(engine)
        val answer = CompletableDeferred<Unit>()
        val request = async { routes.withRoute("mint.onion") { answer.await() } }
        advanceTimeBy(3_600_000)
        assertTrue(engine.running, "a request on Tor keeps it up past the grace")
        answer.complete(Unit)
        request.await()
        advanceTimeBy(301_000)
        assertFalse(engine.running)
    }

    @Test
    fun devProxyWins() = runTest {
        val engine = FakeTorEngine()
        devProxy.value = SocksAddress("10.0.2.2", 9050)
        assertEquals(Route.Socks("10.0.2.2", 9050, 60_000, 60_000), routes(engine).withRoute("mint.onion") { it })
        assertEquals(0, engine.starts)
    }

    @Test
    fun torThatDidNotStartIsNotStartedAgainForTheSameWork() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val routes = routes(engine)
        // One piece of work asking three times in a row: the start is waited for once.
        withContext(RouteMemory()) {
            repeat(3) { assertFailsWith<RouteRefused> { routes.withRoute("mint.onion") {} } }
        }
        assertEquals(1, engine.starts)
        assertEquals(120_000, currentTime)
        // The next piece of work tries again.
        engine.hangs = false
        assertEquals(socks, withContext(RouteMemory()) { routes.withRoute("mint.onion") { it } })
        assertEquals(2, engine.starts)
    }

    @Test
    fun workNobodyAskedForLeavesATorThatJustFailedAlone() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val routes = routes(engine)
        assertFailsWith<RouteRefused> { routes.withRoute("mint.onion") {} }
        assertEquals(1, engine.starts)
        // The next refresh by itself: refused at once, the wallet isn't kept busy by the same start again.
        val before = currentTime
        assertFailsWith<RouteRefused> { withContext(RouteMemory(unasked = true)) { routes.withRoute("mint.onion") {} } }
        assertEquals(1, engine.starts)
        assertEquals(before, currentTime)
        // What the user asks for starts it whenever.
        engine.hangs = false
        assertEquals(socks, withContext(RouteMemory()) { routes.withRoute("mint.onion") { it } })
        assertEquals(2, engine.starts)
    }

    @Test
    fun workNobodyAskedForStartsTorAgainAfterAWhile() = runTest {
        val engine = FakeTorEngine(hangs = true)
        val routes = routes(engine)
        assertFailsWith<RouteRefused> { routes.withRoute("mint.onion") {} }
        advanceTimeBy(61_000)
        engine.hangs = false
        assertEquals(socks, withContext(RouteMemory(unasked = true)) { routes.withRoute("mint.onion") { it } })
    }

    @Test
    fun waitsForTheDevelopersProxySettingBeforeStartingTor() = runTest {
        val engine = FakeTorEngine()
        val unread = MutableSharedFlow<SocksAddress?>(replay = 1)
        val tor = TorLifecycle(engine, backgroundScope, 120_000, 300_000, 10_000, 60_000, testScheduler.timeSource)
        val routes = TorRoutes(tor, everything, unread, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)
        val next = async { routes.withRoute("mint.onion") { it } }
        advanceTimeBy(3_000)
        assertFalse(next.isCompleted)
        assertEquals(0, engine.starts, "the app's Tor isn't started on a guess")
        unread.emit(SocksAddress("10.0.2.2", 9050))
        assertEquals(Route.Socks("10.0.2.2", 9050, 60_000, 60_000), next.await())
        assertEquals(0, engine.starts)
    }

    @Test
    fun waitsForTheSettingBeforeSendingDirect() = runTest {
        everything.value = null
        val routes = routes(FakeTorEngine())
        val next = async { routes.withRoute("example.com") { it } }
        runCurrent()
        assertFalse(next.isCompleted, "not direct before the setting is read")
        everything.value = false
        assertEquals(Route.Direct, next.await())
    }
}
