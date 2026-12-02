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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.lnurlcash.client.Route
import whitewallet.lnurlcash.client.RouteRefused

class TorRoutesTest {
    private val everything = MutableStateFlow<Boolean?>(false)
    private val devProxy = MutableStateFlow<SocksAddress?>(null)
    private val socks = Route.Socks("127.0.0.1", 9050, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)

    private fun TestScope.routes(engine: FakeTorEngine, tor: TorLifecycle = TorLifecycle(engine, backgroundScope, 120_000, 300_000)) =
        TorRoutes(tor, everything, devProxy, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)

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
    fun needsTor() = runTest {
        val routes = routes(FakeTorEngine())
        assertTrue(routes.needsTor("mint.onion"))
        assertFalse(routes.needsTor("example.com"))
        everything.value = true
        assertTrue(routes.needsTor("example.com"))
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
