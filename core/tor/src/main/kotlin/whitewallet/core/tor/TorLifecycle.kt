package whitewallet.core.tor

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import whitewallet.core.model.TorStatus

/** What a request that needs Tor gets ([TorLifecycle.ask]). */
sealed interface TorAnswer {
    /** Tor's SOCKS port. */
    data class At(val address: SocksAddress) : TorAnswer

    /** Tor didn't start, or ended while it did. */
    data object NotStarted : TorAnswer

    /** The phone is offline: Tor wasn't started, or its start was given up. Says nothing about Tor. */
    data object Offline : TorAnswer
}

/**
 * When Tor runs. It starts when a request needs it ([socks]), or while the app is open and the wallet uses it ([startWhileUsed]), and runs
 * while anything holds it ([hold]: the app in the foreground, a background sync, each request on it); [stopAfterMillis] after the last hold
 * closes, it stops. A request on Tor holds it, so Tor never stops under a request that may have landed. A start that takes longer than
 * [startWaitMillis] fails: requests that need Tor are refused until the next one starts it again. A Tor that ends by itself is Off:
 * requests start it again, and a mint's silence meanwhile isn't the mint's. While the phone is offline Tor isn't started, and a start under
 * way when it goes offline ([startWhileUsed] tells) is given up at once, as Off: nobody waits out a start that can't succeed, and nothing
 * is said to have failed. A Tor that doesn't answer a command (stop, new circuits) within [answerWaitMillis] is taken as not having heard
 * it: nothing here waits for Tor without an end.
 */
class TorLifecycle(
    private val engine: TorEngine,
    private val scope: CoroutineScope,
    private val startWaitMillis: Long,
    private val stopAfterMillis: Long,
    private val answerWaitMillis: Long,
    /** How long a start that failed counts as "lately" ([failedLately]). */
    private val startAgainAfterMillis: Long,
    private val time: TimeSource = TimeSource.Monotonic,
    /** Whether the phone is offline: Tor isn't started then. The one reading of it here, as it is now and as it changes. */
    private val offline: StateFlow<Boolean> = MutableStateFlow(false),
    /**
     * How long a start under way goes on once the phone is offline, before it is given up: a change of network (Wi-Fi to mobile data) is
     * over sooner, and the start finishes on the new one.
     */
    private val startOfflineWaitMillis: Long = 0,
) {
    private val state = MutableStateFlow<TorStatus>(TorStatus.Off)
    val status: StateFlow<TorStatus> = state.asStateFlow()

    /** What happens to Tor, in the order it happened. */
    private sealed interface Event {
        data object Held : Event

        data object Released : Event

        /** A request needs Tor's SOCKS port: [answer] gets it, or why not. */
        class Needed(val answer: CompletableDeferred<TorAnswer>) : Event

        /** The start of [run] ended: at [address], or not at all (null). */
        class Started(val run: Int, val address: SocksAddress?) : Event

        /** Tor of [run] ended by itself. */
        class Died(val run: Int) : Event

        /** New circuits are asked for: [done] once Tor took it, or isn't running. */
        class NewIdentity(val done: CompletableDeferred<Unit>) : Event

        /** The phone has been offline for [startOfflineWaitMillis]: without a connection a start can't finish. */
        data object StayedOffline : Event

        /** The grace period [grace] is over. */
        class GraceOver(val grace: Int) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)

    /** Which start the running Tor is of: a late word from an earlier one is ignored. Written by [Worker] alone. */
    @Volatile private var run = 0

    init {
        scope.launch { Worker().follow() }
        // Back online before the wait is over, nothing is said: collectLatest ends the wait.
        scope.launch {
            offline.collectLatest {
                if (!it) return@collectLatest
                delay(startOfflineWaitMillis)
                events.trySend(Event.StayedOffline)
            }
        }
    }

    /** When the last start failed, if none has succeeded since. */
    @Volatile private var failedAt: TimeMark? = null

    /**
     * Whether Tor failed to start within the last [startAgainAfterMillis] and hasn't started since: what the app does by itself leaves it
     * alone meanwhile, rather than wait for the same start again. What the user asks for starts it whenever.
     */
    fun failedLately(): Boolean = failedAt?.let { it.elapsedNow() < startAgainAfterMillis.milliseconds } ?: false

    /** Tor's SOCKS port, starting Tor if it isn't running; null if it didn't start in time. Call it under a [hold]. */
    suspend fun socks(): SocksAddress? = (ask() as? TorAnswer.At)?.address

    /** [socks], with why not: Tor didn't start, or the phone is offline (no start, or the start under way given up). */
    suspend fun ask(): TorAnswer = CompletableDeferred<TorAnswer>().also { events.trySend(Event.Needed(it)) }.await()

    /**
     * Starts Tor and keeps it running for as long as the app is open ([foreground]), the phone has a connection and the wallet [uses] it,
     * unless a developer's SOCKS proxy ([devProxy]) stands in: Tor is ready before anything asks for it, what Home shows of it means
     * something from the start, and a Tor that ends by itself is started again. Without a connection Tor can't start, so it isn't tried,
     * and a start under way when it is lost is given up; a start that was going or had failed when the connection came says nothing about
     * now, and is tried again, once. A start made here that failed isn't tried again here: the next request does. Runs until cancelled.
     */
    suspend fun startWhileUsed(foreground: Flow<Boolean>, uses: Flow<Boolean>, devProxy: Flow<SocksAddress?>) {
        combine(foreground, offline, uses, devProxy) { open, isOffline, used, proxy -> open && !isOffline && used && proxy == null }
            .distinctUntilChanged()
            .collectLatest { start ->
                if (!start) return@collectLatest
                hold().use {
                    // What Tor stood at before this: begun, or failed, while the app was closed or the phone offline.
                    var before = true
                    // With the connection: a start given up, or not made, while it was gone for a moment is made once it is back.
                    combine(status, offline) { status, isOffline -> status.takeUnless { isOffline } }
                        .collect {
                            val again = it == TorStatus.Off || (it == TorStatus.Failed && before)
                            if (it == TorStatus.Ready || again) before = false
                            if (again) socks()
                        }
                }
            }
    }

    /**
     * New circuits for what is sent from now on, if Tor runs: what was sent before and what comes next don't share one. A Tor that isn't
     * running has none to share. Returns once Tor took it (or didn't answer in time): what is sent after doesn't go out before it.
     */
    suspend fun newIdentity() {
        CompletableDeferred<Unit>().also { events.trySend(Event.NewIdentity(it)) }.await()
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
        private val waiting = mutableListOf<CompletableDeferred<TorAnswer>>()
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
                    is Event.NewIdentity -> {
                        if (address != null) asked { engine.newIdentity() }
                        event.done.complete(Unit)
                    }
                    // A start can't finish without a connection: given up, not failed. Only if the phone is offline still: this word may
                    // be an old one. A Tor that runs finds its way back by itself.
                    Event.StayedOffline -> if (starting != null && offline.value) stop(TorStatus.Off, TorAnswer.Offline)
                    is Event.GraceOver -> if (event.grace == grace && holds == 0 && address != null) stop(TorStatus.Off)
                }
            }
        }

        private fun needed(answer: CompletableDeferred<TorAnswer>) {
            // Offline, nothing gets through a Tor that runs (it would wait in it for a path that can't be built), and Tor can't
            // start: refused at once. Only a start under way is waited for, which is given up if the phone stays offline.
            if (starting == null && offline.value) {
                answer.complete(TorAnswer.Offline)
                return
            }
            address?.let {
                answer.complete(TorAnswer.At(it))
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

        // An engine that fails is a start that didn't finish: Failed, the next request tries again. So is one that cancels by itself,
        // which mustn't end this start without a word (whoever waits would wait forever): ensureActive passes this start's own end on.
        @Suppress("TooGenericExceptionCaught", "SuspendFunSwallowedCancellation")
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
            } catch (_: CancellationException) {
                // This start's own end goes on; an engine that cancels by itself is a start that didn't finish.
                currentCoroutineContext().ensureActive()
                null
            } catch (_: Exception) {
                null
            }

        private suspend fun started(at: SocksAddress?) {
            starting = null
            if (at == null) return stopUnstarted()
            address = at
            failedAt = null
            state.value = TorStatus.Ready
            // Ready while the phone is offline (it knew the network from before): it stays, but nothing gets through it now.
            answer(if (offline.value) TorAnswer.Offline else TorAnswer.At(at))
            if (holds == 0) beginGrace()
        }

        /** Tor ended by itself: while it started, the start failed; later, it is Off and the next request starts it again. */
        private suspend fun died() {
            if (starting != null) stopUnstarted() else if (address != null) stop(TorStatus.Off)
        }

        /** A start ended without Tor: failed, unless the phone is offline, which says nothing about Tor. */
        private suspend fun stopUnstarted() = if (offline.value) stop(TorStatus.Off, TorAnswer.Offline) else stop(TorStatus.Failed)

        /** Tor is stopped, whatever it was doing, and stands at [status]; whoever waited for it gets [why] at once. */
        private suspend fun stop(status: TorStatus, why: TorAnswer = TorAnswer.NotStarted) {
            // A start still going no longer counts: its answer is of an earlier run.
            run++
            starting?.cancel()
            starting = null
            address = null
            endGrace()
            // Said before Tor is asked to stop, which may take a while: nobody waits for that. What comes next waits here behind it.
            failedAt = if (status == TorStatus.Failed) time.markNow() else failedAt
            state.value = status
            answer(why)
            // Stopped or not, nothing is sent through it anymore.
            withContext(NonCancellable) { asked { engine.stop() } }
        }

        /**
         * Asks the engine for something that changes nothing here if it fails, for at most [answerWaitMillis]: a Tor that hangs, fails or
         * cancels by itself doesn't keep the events after it waiting. Whether it answered.
         */
        // Whatever the engine throws, what is decided here stands. A cancellation of the engine's own mustn't end the worker, which
        // would leave every later request waiting: ensureActive passes the worker's own end on.
        @Suppress("TooGenericExceptionCaught", "SuspendFunSwallowedCancellation")
        private suspend fun asked(ask: suspend () -> Unit): Boolean =
            try {
                withTimeoutOrNull(answerWaitMillis) { ask() } != null
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                false
            } catch (_: Exception) {
                false
            }

        private fun answer(with: TorAnswer) {
            waiting.forEach { it.complete(with) }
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
