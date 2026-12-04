package whitewallet.app

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.tor.TorRoutes
import whitewallet.core.tor.TorSwitch
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.WalletSettings
import whitewallet.lnurlcash.client.LnurlcashClient

@Module
@InstallIn(SingletonComponent::class)
object TorModule {
    private val settings = WalletSettings()

    /** One scope for the process: Tor and its switch run as long as it does. */
    @Suppress("InjectDispatcher") private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun torLifecycle(@ApplicationContext context: Context): TorLifecycle =
        TorLifecycle(
            KmpTorEngine(context),
            scope,
            startWaitMillis = settings.torStartWaitMillis,
            stopAfterMillis = settings.torStopAfterBackgroundMillis,
            answerWaitMillis = settings.torAnswerWaitMillis,
            startAgainAfterMillis = settings.torStartAgainAfterMillis,
        )

    @Provides
    @Singleton
    fun torSwitch(tor: TorLifecycle, preferences: AppPreferences, client: dagger.Lazy<LnurlcashClient>): TorSwitch =
        TorSwitch(
            preferences.connectThroughTor,
            preferences::setConnectThroughTor,
            tor,
            // A developer's SOCKS proxy, only in a debug build with developer mode on.
            devProxy =
                combine(preferences.developerMode, preferences.torProxy) { developer, proxy ->
                    proxy?.takeIf { developer && BuildConfig.DEBUG }?.let(SocksAddress::parse)
                },
            scope = scope,
            // Lazy: the client is built on these routes.
            dropConnections = { client.get().dropConnections() },
        )

    @Provides
    @Singleton
    fun torRoutes(tor: TorLifecycle, switch: TorSwitch, connection: ConnectionState): TorRoutes =
        TorRoutes(
            tor,
            // Null until read: a request waits for it rather than going direct on a guess.
            forEverything = switch.on,
            devProxy = switch.devProxy,
            connectTimeoutMillis = settings.torTimeoutConnectMillis,
            readTimeoutMillis = settings.torTimeoutReadMillis,
            offline = { connection.connection.value == Connection.Offline },
        )
}
