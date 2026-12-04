@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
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
        TorLifecycle(
            engine,
            backgroundScope,
            startWaitMillis = 120_000,
            stopAfterMillis = 300_000,
            answerWaitMillis = 10_000,
            startAgainAfterMillis = 60_000,
        )

    private var dropped = 0

    private fun TestScope.switch(tor: TorLifecycle, save: suspend (Boolean) -> Unit = { stored.value = it }) =
        TorSwitch(stored, save, tor, devProxy, backgroundScope, dropConnections = { dropped++ })

    @Test
    fun switchingOnDropsTheDirectConnectionsStillOpen() = runTest {
        val switch = switch(tor(FakeTorEngine()))
        runCurrent()
        switch.set(true)
        runCurrent()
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
        switch.set(true)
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
    fun tryingAgainStartsATorThatFailed() = runTest {
        val engine = FakeTorEngine()
        val tor = tor(engine)
        val switch = switch(tor)
        engine.throws = true
        tor.socks()
        assertEquals(TorStatus.Failed, tor.status.value)
        engine.throws = false
        switch.tryAgain()
        advanceTimeBy(3_000)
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

    @Test
    fun offThenOnQuicklyStaysOnWhileTheFirstWriteLands() = runTest {
        stored.value = true
        // A store slow to write: each write lands when let through.
        val writes = Channel<Unit>(Channel.UNLIMITED)
        val switch =
            switch(
                tor(FakeTorEngine()),
                save = {
                    writes.receive()
                    stored.value = it
                },
            )
        runCurrent()
        switch.set(false)
        switch.set(true)
        assertEquals(true, switch.on.value)
        writes.send(Unit)
        runCurrent()
        assertEquals(false, stored.value, "the first tap is written")
        assertEquals(true, switch.on.value, "what the store holds meanwhile is older than the last tap")
        writes.send(Unit)
        runCurrent()
        assertEquals(true, stored.value)
        assertEquals(true, switch.on.value)
    }

    @Test
    fun aTapIsWrittenWhateverBecomesOfTheScreen() = runTest {
        val switch = switch(tor(FakeTorEngine()))
        runCurrent()
        // The screen's own scope, gone right after the tap.
        val screen = launch(start = CoroutineStart.UNDISPATCHED) { switch.set(true) }
        screen.cancel()
        runCurrent()
        assertEquals(true, stored.value)
    }

    @Test
    fun theAppsTorIsNotStartedBeforeTheDevelopersProxyIsRead() = runTest {
        val engine = FakeTorEngine()
        val unread = MutableSharedFlow<SocksAddress?>()
        val switch = TorSwitch(stored, { stored.value = it }, tor(engine), unread, backgroundScope)
        runCurrent()
        switch.set(true)
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts)
        unread.emit(SocksAddress("127.0.0.1", 8119))
        advanceTimeBy(3_000)
        assertEquals(0, engine.starts, "the proxy stands in")
    }

    @Test
    fun aWordFromTheStoreOlderThanTheLastTapIsNotTaken() = runTest {
        stored.value = true
        // A store slow to answer a read, once [slow]: each answer comes when let through.
        val reads = Channel<Unit>(Channel.UNLIMITED)
        var slow = false
        val slowStore = flow {
            stored.collect {
                if (slow) reads.receive()
                emit(it)
            }
        }
        val writes = Channel<Unit>(Channel.UNLIMITED)
        val switch =
            TorSwitch(
                slowStore,
                {
                    writes.receive()
                    stored.value = it
                },
                tor(FakeTorEngine()),
                devProxy,
                backgroundScope,
            )
        runCurrent()
        switch.set(false)
        switch.set(true)
        val seen = mutableListOf<Boolean?>()
        backgroundScope.launch { switch.on.collect { seen += it } }
        slow = true
        // Off is written, and the store is asked what it holds: off, an answer still on its way...
        writes.send(Unit)
        reads.send(Unit)
        runCurrent()
        // ...when on is written.
        writes.send(Unit)
        runCurrent()
        // The answer from before arrives: older than the last tap, it isn't taken, and the store is asked again.
        reads.send(Unit)
        runCurrent()
        assertEquals(true, switch.on.value, "what the store said before the last tap was written")
        repeat(8) { reads.send(Unit) }
        runCurrent()
        assertEquals(true, stored.value)
        assertEquals(listOf<Boolean?>(true), seen, "never off after the last tap: no request goes direct")
    }
}
