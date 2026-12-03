package whitewallet.app

import android.content.Context
import io.matthewnelson.kmp.tor.resource.exec.tor.ResourceLoaderTorExec
import io.matthewnelson.kmp.tor.runtime.Action.Companion.startDaemonAsync
import io.matthewnelson.kmp.tor.runtime.Action.Companion.stopDaemonAsync
import io.matthewnelson.kmp.tor.runtime.RuntimeEvent
import io.matthewnelson.kmp.tor.runtime.TorRuntime
import io.matthewnelson.kmp.tor.runtime.core.OnEvent
import io.matthewnelson.kmp.tor.runtime.core.config.TorOption
import io.matthewnelson.kmp.tor.runtime.core.ctrl.TorCmd
import io.matthewnelson.kmp.tor.runtime.core.util.executeAsync
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorEngine

/**
 * Tor built into the app, through kmp-tor: Tor runs as its own process, started from the app's native library directory, with its state in
 * `noBackupFilesDir/tor` (kept between starts, so a later start reuses Tor's view of the network) and no notification: it runs only while
 * the app needs it ([whitewallet.core.tor.TorLifecycle]).
 *
 * Each host gets circuits of its own (`IsolateDestAddr`): one mint's exit relay doesn't see the others.
 */
class KmpTorEngine(context: Context) : TorEngine {
    @Volatile private var onProgress: (Int) -> Unit = {}
    @Volatile private var onStopped: () -> Unit = {}

    /** Tor's SOCKS port once it can carry requests, as Tor's own events say; null while it can't. */
    private val socks = MutableStateFlow<SocksAddress?>(null)

    private val runtime: TorRuntime by lazy {
        val environment =
            TorRuntime.Environment.Builder(
                File(context.noBackupFilesDir, "tor"),
                File(context.cacheDir, "tor"),
                ResourceLoaderTorExec::getOrCreate,
            )
        TorRuntime.Builder(environment) {
            observerStatic(RuntimeEvent.STATE, OnEvent.Executor.Immediate) { state ->
                if (state.daemon.isOn) onProgress(state.daemon.bootstrap.toInt())
                // Off without stop(), which drops the listener first: Tor's process ended by itself.
                else if (state.daemon.isOff) onStopped()
                readSocks()
            }
            // Ready is said by whichever of these comes last: bootstrapped, the network on, the SOCKS port open.
            observerStatic(RuntimeEvent.LISTENERS, OnEvent.Executor.Immediate) { readSocks() }
            observerStatic(RuntimeEvent.READY, OnEvent.Executor.Immediate) { readSocks() }
            config {
                TorOption.__SocksPort.configure {
                    // A port Tor picks: 9050 may be taken by another Tor on the phone (Orbot).
                    auto()
                    flagsIsolation { IsolateDestAddr = true }
                }
            }
        }
    }

    private fun readSocks() {
        socks.value =
            runtime.listeners().socks.firstOrNull()?.takeIf { runtime.isReady() }?.let { SocksAddress(it.address.value, it.port.value) }
    }

    override suspend fun start(onProgress: (Int) -> Unit, onStopped: () -> Unit): SocksAddress {
        this.onProgress = onProgress
        this.onStopped = onStopped
        socks.value = null
        runtime.startDaemonAsync()
        readSocks()
        return socks.filterNotNull().first()
    }

    override suspend fun newIdentity() {
        runtime.executeAsync(TorCmd.Signal.NewNym)
    }

    override suspend fun stop() {
        onProgress = {}
        onStopped = {}
        runtime.stopDaemonAsync()
        socks.value = null
    }
}
