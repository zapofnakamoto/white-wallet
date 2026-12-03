package whitewallet.core.tor

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import whitewallet.core.model.TorStatus

/**
 * When Tor runs. It starts when a request needs it ([socks]), or while the app is open and the wallet uses it ([startWhileUsed]), and runs
 * while anything holds it ([hold]: the app in the foreground, a background sync, each request on it); [stopAfterMillis] after the last hold
 * closes, it stops. A request on Tor holds it, so Tor never stops under a request that may have landed. A start that takes longer than
 * [startWaitMillis] fails: requests that need Tor are refused until the next one starts it again. A Tor that ends by itself is Off:
 * requests start it again, and a mint's silence meanwhile isn't the mint's.
 */
class TorLifecycle(
    private val engine: TorEngine,
    private val scope: CoroutineScope,
    private val startWaitMillis: Long,
    private val stopAfterMillis: Long,
) {
    private val state = MutableStateFlow<TorStatus>(TorStatus.Off)
    val status: StateFlow<TorStatus> = state.asStateFlow()

    /** What happens to Tor, in the order it happened. */
    private sealed interface Event {
        data object Held : Event

        data object Released : Event

        /** A request needs Tor's SOCKS port: [answer] gets it, or null if Tor didn't start. */
        class Needed(val answer: CompletableDeferred<SocksAddress?>) : Event

        /** The start of [run] ended: at [address], or not at all (null). */
        class Started(val run: Int, val address: SocksAddress?) : Event

        /** Tor of [run] ended by itself. */
        class Died(val run: Int) : Event

        data object NewIdentity : Event

        /** The grace period [grace] is over. */
        class GraceOver(val grace: Int) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)

    /** Which start the running Tor is of: a late word from an earlier one is ignored. Written by [Worker] alone. */
    @Volatile private var run = 0

    init {
        scope.launch { Worker().follow() }
    }

    /** Tor's SOCKS port, starting Tor if it isn't running; null if it didn't start in time. Call it under a [hold]. */
    suspend fun socks(): SocksAddress? = CompletableDeferred<SocksAddress?>().also { events.trySend(Event.Needed(it)) }.await()

    /**
     * Starts Tor and keeps it running for as long as the app is open ([foreground]) and the wallet [uses] it, unless a developer's SOCKS
     * proxy ([devProxy]) stands in: Tor is ready before anything asks for it, what Home shows of it means something from the start, and a
     * Tor that ends by itself is started again. A start that failed isn't tried again here: the next request does. Runs until cancelled.
     */
    suspend fun startWhileUsed(foreground: Flow<Boolean>, uses: Flow<Boolean>, devProxy: Flow<SocksAddress?>) {
        combine(foreground, uses, devProxy) { open, used, proxy -> open && used && proxy == null }
            .distinctUntilChanged()
            .collectLatest { start ->
                if (!start) return@collectLatest
                hold().use {
                    if (status.value == TorStatus.Failed) socks()
                    status.collect { if (it == TorStatus.Off) socks() }
                }
            }
    }

    /**
     * New circuits for what is sent from now on, if Tor runs: what was sent before and what comes next don't share one. A Tor that isn't
     * running has none to share.
     */
    fun newIdentity() {
        events.trySend(Event.NewIdentity)
    }

    /**
     * A new identity whenever another wallet becomes the one in use ([activeWallet], its id), and none of the connections kept open
     * ([dropConnections]): a mint both wallets use doesn't see them come over one circuit or one connection. Runs until cancelled.
     */
    suspend fun newIdentityPerWallet(activeWallet: Flow<String?>, dropConnections: () -> Unit) {
        var last: String? = null
        activeWallet.filterNotNull().distinctUntilChanged().collect { wallet ->
            if (last != null) {
                dropConnections()
                newIdentity()
            }
            last = wallet
        }
    }

    /** Keeps Tor running (it doesn't start it) until closed. */
    fun hold(): AutoCloseable {
        events.trySend(Event.Held)
        val closed = AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) events.trySend(Event.Released) }
    }

    /**
     * The one place that starts and stops Tor and knows where it stands: it takes the [events] one at a time, so nothing here is shared
     * between threads. A start runs beside it (it takes a while) and reports back as an event.
     */
    private inner class Worker {
        private var holds = 0
        private var address: SocksAddress? = null
        private var starting: Job? = null
        private val waiting = mutableListOf<CompletableDeferred<SocksAddress?>>()
        private var grace = 0
        private var graceJob: Job? = null

        suspend fun follow() {
            for (event in events) {
                when (event) {
                    Event.Held -> {
                        holds++
                        endGrace()
                    }
                    Event.Released -> {
                        holds--
                        if (holds == 0 && address != null) beginGrace()
                    }
                    is Event.Needed -> needed(event.answer)
                    is Event.Started -> if (event.run == run && starting != null) started(event.address)
                    is Event.Died -> if (event.run == run) died()
                    Event.NewIdentity -> if (address != null) newIdentity()
                    is Event.GraceOver -> if (event.grace == grace && holds == 0 && address != null) stop(TorStatus.Off)
                }
            }
        }

        private fun needed(answer: CompletableDeferred<SocksAddress?>) {
            address?.let {
                answer.complete(it)
                return
            }
            waiting += answer
            if (starting == null) start()
        }

        private fun start() {
            val thisRun = ++run
            state.value = TorStatus.Starting(0)
            starting = scope.launch { events.trySend(Event.Started(thisRun, startEngine(thisRun))) }
        }

        @Suppress("TooGenericExceptionCaught") // An engine that fails is a start that didn't finish: Failed, the next request tries again.
        private suspend fun startEngine(thisRun: Int): SocksAddress? =
            try {
                withTimeoutOrNull(startWaitMillis) {
                    engine.start(
                        // Progress counts only while this run starts: an engine may report it again later, which must not take Ready back.
                        onProgress = { p ->
                            state.update { if (run == thisRun && it is TorStatus.Starting) TorStatus.Starting(p.coerceIn(0, 100)) else it }
                        },
                        onStopped = { events.trySend(Event.Died(thisRun)) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

        private suspend fun started(at: SocksAddress?) {
            starting = null
            if (at == null) return stop(TorStatus.Failed)
            address = at
            state.value = TorStatus.Ready
            answer(at)
            if (holds == 0) beginGrace()
        }

        /** Tor ended by itself: while it started, the start failed; later, it is Off and the next request starts it again. */
        private suspend fun died() {
            if (starting != null) stop(TorStatus.Failed) else if (address != null) stop(TorStatus.Off)
        }

        /** Tor is stopped, whatever it was doing, and stands at [status]; whoever waited for it gets nothing. */
        @Suppress("TooGenericExceptionCaught") // A stop that fails leaves nothing to do: Tor is taken as stopped either way.
        private suspend fun stop(status: TorStatus) {
            // A start still going no longer counts: its answer is of an earlier run.
            run++
            starting?.cancel()
            starting = null
            address = null
            endGrace()
            try {
                withContext(NonCancellable) { engine.stop() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Stopped or not, nothing is sent through it anymore.
            }
            state.value = status
            answer(null)
        }

        @Suppress("TooGenericExceptionCaught") // Tor not taking it changes nothing here: the circuits stay as they were.
        private suspend fun newIdentity() {
            try {
                engine.newIdentity()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Asked, not promised.
            }
        }

        private fun answer(at: SocksAddress?) {
            waiting.forEach { it.complete(at) }
            waiting.clear()
        }

        /** Stops Tor [stopAfterMillis] from now, unless a hold comes first. */
        private fun beginGrace() {
            endGrace()
            val thisGrace = ++grace
            graceJob = scope.launch {
                delay(stopAfterMillis)
                events.trySend(Event.GraceOver(thisGrace))
            }
        }

        private fun endGrace() {
            grace++
            graceJob?.cancel()
            graceJob = null
        }
    }
}
