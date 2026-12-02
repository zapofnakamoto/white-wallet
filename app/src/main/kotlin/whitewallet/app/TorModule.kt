package whitewallet.app

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.tor.TorRoutes
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.WalletSettings

@Module
@InstallIn(SingletonComponent::class)
object TorModule {
    private val settings = WalletSettings()

    @Provides
    @Singleton
    @Suppress("InjectDispatcher") // One scope for the process: Tor runs as long as it does.
    fun torLifecycle(@ApplicationContext context: Context): TorLifecycle =
        TorLifecycle(
            KmpTorEngine(context),
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            startWaitMillis = settings.torStartWaitMillis,
            stopAfterMillis = settings.torStopAfterBackgroundMillis,
        )

    @Provides
    @Singleton
    @Suppress("InjectDispatcher") // The settings are followed for as long as the process runs.
    fun torRoutes(tor: TorLifecycle, preferences: AppPreferences): TorRoutes {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        return TorRoutes(
            tor,
            // Null until read: a request waits for it rather than going direct on a guess.
            forEverything = preferences.connectThroughTor.map<Boolean, Boolean?> { it }.stateIn(scope, SharingStarted.Eagerly, null),
            // A developer's SOCKS proxy, only in a debug build with developer mode on.
            devProxy =
                combine(preferences.developerMode, preferences.torProxy) { developer, proxy ->
                        proxy?.takeIf { developer && BuildConfig.DEBUG }?.let(SocksAddress::parse)
                    }
                    .stateIn(scope, SharingStarted.Eagerly, null),
            connectTimeoutMillis = settings.torTimeoutConnectMillis,
            readTimeoutMillis = settings.torTimeoutReadMillis,
        )
    }
}

/** Keeps Tor running while the app is in the foreground; it starts only when a request needs it. */
fun holdTorInForeground(tor: TorLifecycle) {
    ProcessLifecycleOwner.get()
        .lifecycle
        .addObserver(
            object : DefaultLifecycleObserver {
                private var hold: AutoCloseable? = null

                override fun onStart(owner: LifecycleOwner) {
                    hold = hold ?: tor.hold()
                }

                override fun onStop(owner: LifecycleOwner) {
                    hold?.close()
                    hold = null
                }
            }
        )
}
