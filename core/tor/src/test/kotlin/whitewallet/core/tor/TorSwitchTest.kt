@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import whitewallet.core.model.TorStatus
import whitewallet.lnurlcash.client.Route

class TorSwitchTest {
    private val stored = MutableStateFlow(false)
    private val devProxy = MutableStateFlow<SocksAddress?>(null)

    private fun TestScope.tor(engine: TorEngine) =
        TorLifecycle(engine, backgroundScope, startWaitMillis = 120_000, stopAfterMillis = 300_000)

    private var dropped = 0

    private fun TestScope.switch(tor: TorLifecycle, save: suspend (Boolean) -> Unit = { stored.value = it }) =
        TorSwitch(stored, save, tor, devProxy, backgroundScope, dropConnections = { dropped++ })

    @Test
    fun switchingOnDropsTheDirectConnectionsStillOpen() = runTest {
        val switch = switch(tor(FakeTorEngine()))
        runCurrent()
        switch.set(true)
        assertEquals(1, dropped)
    }

    @Test
    fun aNewIdentityDropsTheConnectionsKeptOpenAndAsksTorForNewCircuits() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val switch = switch(tor)
        val hold = tor.hold()
        tor.socks()
        switch.newIdentity()
        runCurrent()
        assertEquals(1, dropped, "a connection kept open would go on over the old circuit")
        assertEquals(1, engine.identities)
        hold.close()
    }

    @Test
    fun unreadUntilTheStoreAnswers() = runTest {
        val switch = TorSwitch(flow { CompletableDeferred<Unit>().await() }, {}, tor(FakeTorEngine()), devProxy, backgroundScope)
        runCurrent()
        assertNull(switch.on.value)
    }

    @Test
    fun followsTheStore() = runTest {
        val switch = switch(tor(FakeTorEngine()))
        runCurrent()
        assertEquals(false, switch.on.value)
        stored.value = true
        runCurrent()
        assertEquals(true, switch.on.value)
    }

    @Test
    fun aRequestRightAfterTheTapGoesThroughTorWhileTheStoreStillWrites() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        // A store slow to write: the tap is in effect before it has.
        val written = CompletableDeferred<Unit>()
        val switch =
            switch(
                tor,
                save = {
                    written.await()
                    stored.value = it
                },
            )
        val routes = TorRoutes(tor, switch.on, devProxy, connectTimeoutMillis = 60_000, readTimeoutMillis = 60_000)
        runCurrent()
        backgroundScope.launch { switch.set(true) }
        runCurrent()
        assertEquals(true, switch.on.value)
        val route = backgroundScope.launch { assertEquals(Route.Socks::class, routes.withRoute("mint.example") { it }::class) }
        advanceTimeBy(3_000)
        route.join()
        written.complete(Unit)
    }

    @Test
    fun switchingOnStartsTor() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val switch = switch(tor)
        runCurrent()
        switch.set(true)
        advanceTimeBy(3_000)
        assertEquals(1, engine.starts)
        assertEquals(TorStatus.Ready, tor.status.value)
    }

    @Test
    fun switchingOffStartsNothing() = runTest {
        val engine = FakeTorEngine()
        val switch = switch(tor(engine))
        stored.value = true
        runCurrent()
        switch.set(false)
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts)
        assertEquals(false, stored.value)
    }

    @Test
    fun aDevelopersProxyLeavesTheAppsTorOff() = runTest {
        val engine = FakeTorEngine()
        devProxy.value = SocksAddress("127.0.0.1", 8119)
        val switch = switch(tor(engine))
        runCurrent()
        switch.set(true)
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts)
    }

    @Test
    fun aLaterChangeInTheStoreAfterATapIsFollowed() = runTest {
        val switch = switch(tor(FakeTorEngine()))
        runCurrent()
        switch.set(true)
        runCurrent()
        // Written elsewhere (a restore of the app's settings): the store's value is the setting.
        stored.value = false
        runCurrent()
        assertEquals(false, switch.on.value)
    }
}
