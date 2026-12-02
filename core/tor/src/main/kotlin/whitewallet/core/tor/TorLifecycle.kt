package whitewallet.core.tor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

    private val lock = Mutex()
    private var address: SocksAddress? = null
    private var starting: Deferred<SocksAddress?>? = null
    private var holds = 0
    private var stopping: Job? = null

    /** Which start the running Tor is of: a late word from an earlier one is ignored. */
    private var run = 0

    /** Tor's SOCKS port, starting Tor if it isn't running; null if it didn't start in time. Call it under a [hold]. */
    suspend fun socks(): SocksAddress? {
        val start = lock.withLock {
            address?.let {
                return it
            }
            starting ?: scope.async { start() }.also { starting = it }
        }
        return start.await()
    }

    private suspend fun start(): SocksAddress? {
        state.value = TorStatus.Starting(0)
        val thisRun = lock.withLock { ++run }
        // Progress counts only while starting: an engine may report it again later, which must not take Ready back.
        val started =
            try {
                withTimeoutOrNull(startWaitMillis) {
                    engine.start(
                        onProgress = { p -> state.update { if (it is TorStatus.Starting) TorStatus.Starting(p.coerceIn(0, 100)) else it } },
                        onStopped = { scope.launch { stopped(thisRun) } },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // An engine that fails is a start that didn't finish: Failed, and the next request tries again.
                null
            }
        return lock.withLock {
            starting = null
            if (started == null) {
                withContext(NonCancellable) { engine.stop() }
                state.value = TorStatus.Failed
            } else {
                address = started
                state.value = TorStatus.Ready
                synchronized(this) { if (holds == 0) stopLater() }
            }
            started
        }
    }

    /** Tor of [thatRun] ended by itself: Off, so the next request starts it again. Not a start still going, nor a later run. */
    private suspend fun stopped(thatRun: Int) = lock.withLock {
        if (thatRun != run || address == null) return@withLock
        address = null
        state.value = TorStatus.Off
    }

    /**
     * Starts Tor whenever the app is open ([foreground]) and the wallet [uses] it, unless a developer's SOCKS proxy ([devProxy]) stands in:
     * Tor is ready before anything asks for it, and what Home shows of it means something from the start. Runs until cancelled.
     */
    suspend fun startWhileUsed(foreground: Flow<Boolean>, uses: Flow<Boolean>, devProxy: Flow<SocksAddress?>) {
        combine(foreground, uses, devProxy) { open, used, proxy -> open && used && proxy == null }
            .distinctUntilChanged()
            .collectLatest { start -> if (start) hold().use { socks() } }
    }

    /** Keeps Tor running (it doesn't start it) until closed. */
    fun hold(): AutoCloseable {
        synchronized(this) {
            holds++
            stopping?.cancel()
            stopping = null
        }
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (closed) return@AutoCloseable
                closed = true
                holds--
                if (holds == 0) stopLater()
            }
        }
    }

    /** Stops Tor [stopAfterMillis] from now, unless a hold comes first. Called holding this object's monitor. */
    private fun stopLater() {
        stopping?.cancel()
        stopping = scope.launch {
            delay(stopAfterMillis)
            lock.withLock {
                if (synchronized(this@TorLifecycle) { holds } > 0 || address == null) return@withLock
                address = null
                withContext(NonCancellable) { engine.stop() }
                state.value = TorStatus.Off
            }
        }
    }
}
