package whitewallet.app

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import whitewallet.core.designsystem.warmHostText
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.tor.TorReach
import whitewallet.core.tor.TorSwitch
import whitewallet.core.wallet.ReleaseNoteTracker
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

@HiltAndroidApp
class WalletApplication : Application() {
    @Inject lateinit var events: WalletEventHub
    @Inject lateinit var network: NetworkSimulation
    @Inject lateinit var releaseNotes: ReleaseNoteTracker
    @Inject lateinit var tor: TorLifecycle
    @Inject lateinit var torSwitch: TorSwitch
    @Inject lateinit var wallet: Wallet
    @Inject lateinit var reach: TorReach
    @Inject lateinit var client: LnurlcashClient

    @Suppress("InjectDispatcher") // Started once with the process: nothing to swap the dispatcher for.
    override fun onCreate() {
        super.onCreate()
        network.start()
        // Tor runs while the app is open and the wallet uses it: ready before the first request, and Home's Tor mark means something.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            val foreground = ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) }
            launch { tor.startWhileUsed(foreground, reach.uses, torSwitch.devProxy) }
            // Another wallet isn't seen coming over the last one's circuits or connections.
            launch { tor.newIdentityPerWallet(wallet.activeWallet.map { it?.id }, client::dropConnections) }
        }
        applyAppearance(this)
        SyncWorker.schedule(this)
        events.start()
        // Whether there was a wallet before this start, asked before onboarding can make one.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { releaseNotes.start() }
        CoroutineScope(Dispatchers.IO).launch { warmHostText(this@WalletApplication) }
    }
}
