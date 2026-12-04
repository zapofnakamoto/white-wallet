package whitewallet.core.tor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/**
 * Tor as the tests have it: reports each of [progress] for a second, then listens at 127.0.0.1:9050, or never ([hangs]), or fails
 * ([throws]). Keeps the progress callback ([lastProgress]), as a real engine's listener outlives the start; [dies] is Tor's process ending
 * by itself.
 */
class FakeTorEngine(
    private val progress: List<Int> = listOf(10, 60),
    var hangs: Boolean = false,
    var throws: Boolean = false,
    /** [stop] fails, as a real engine's may. */
    var stopThrows: Boolean = false,
    /** How long [stop] takes. */
    var stopMillis: Long = 0,
    /** [stop] and [newIdentity] never return: Tor's process hangs. */
    var commandsHang: Boolean = false,
    /** [start] ends in a cancellation of the engine's own, not of whoever asked. */
    var cancels: Boolean = false,
) : TorEngine {
    var lastProgress: ((Int) -> Unit)? = null
    private var onStopped: () -> Unit = {}
    private var earlierOnStopped: () -> Unit = {}
    var identities = 0
    var starts = 0
    var stops = 0
    val running: Boolean
        get() = starts > stops

    override suspend fun start(onProgress: (Int) -> Unit, onStopped: () -> Unit): SocksAddress {
        starts++
        lastProgress = onProgress
        earlierOnStopped = this.onStopped
        this.onStopped = onStopped
        for (p in progress) {
            onProgress(p)
            delay(1_000)
        }
        if (hangs) CompletableDeferred<Unit>().await()
        if (cancels) throw CancellationException("the engine gave up")
        if (throws) throw IllegalStateException("tor didn't start")
        return SocksAddress("127.0.0.1", 9050)
    }

    override suspend fun stop() {
        delay(stopMillis)
        if (commandsHang) CompletableDeferred<Unit>().await()
        stops++
        if (stopThrows) throw IllegalStateException("tor didn't stop")
    }

    override suspend fun newIdentity() {
        if (commandsHang) CompletableDeferred<Unit>().await()
        identities++
    }

    /** Tor's process ends by itself (killed, crashed): the engine says so, as a real one's listener does. */
    fun dies() {
        stops++
        onStopped()
    }

    /** A late word from the run before the last start: the engine says an earlier Tor stopped. */
    fun earlierRunSaysStopped() = earlierOnStopped()
}
