package whitewallet.core.tor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/**
 * Tor as the tests have it: reports each of [progress] for a second, then listens at 127.0.0.1:9050, or never ([hangs]), or fails
 * ([throws]). Keeps the progress callback ([lastProgress]), as a real engine's listener outlives the start.
 */
class FakeTorEngine(private val progress: List<Int> = listOf(10, 60), var hangs: Boolean = false, var throws: Boolean = false) : TorEngine {
    var lastProgress: ((Int) -> Unit)? = null
    var starts = 0
    var stops = 0
    val running: Boolean
        get() = starts > stops

    override suspend fun start(onProgress: (Int) -> Unit): SocksAddress {
        starts++
        lastProgress = onProgress
        for (p in progress) {
            onProgress(p)
            delay(1_000)
        }
        if (hangs) CompletableDeferred<Unit>().await()
        if (throws) throw IllegalStateException("tor didn't start")
        return SocksAddress("127.0.0.1", 9050)
    }

    override suspend fun stop() {
        stops++
    }
}
