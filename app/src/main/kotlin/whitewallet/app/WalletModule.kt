package whitewallet.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import whitewallet.brand.NoteStrategy
import whitewallet.core.model.AmountUnit
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.tor.TorReach
import whitewallet.core.tor.TorRoutes
import whitewallet.core.wallet.AddressChecks
import whitewallet.core.wallet.AddressFeeChoice
import whitewallet.core.wallet.AddressPolicy
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppLockPolicy
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.BackupRequired
import whitewallet.core.wallet.CollectDefaults
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.DeveloperOptions
import whitewallet.core.wallet.HistoryFilterOption
import whitewallet.core.wallet.MaintenanceNoticeDefaults
import whitewallet.core.wallet.ManualStrategy
import whitewallet.core.wallet.MintTrustStore
import whitewallet.core.wallet.NoteAction
import whitewallet.core.wallet.NotePolicies
import whitewallet.core.wallet.NoteStrategies
import whitewallet.core.wallet.NotesView
import whitewallet.core.wallet.RegtestFaucet
import whitewallet.core.wallet.SeedStore
import whitewallet.core.wallet.SingleNoteStrategy
import whitewallet.core.wallet.Timings
import whitewallet.core.wallet.TrustedMints
import whitewallet.core.wallet.Wallet
import whitewallet.core.wallet.WalletStore
import whitewallet.core.wallet.releaseStageFromConfig
import whitewallet.feature.settings.R as SettingsR
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.client.NetworkConditions
import whitewallet.lnurlcash.client.RequestLog

@Module
@InstallIn(SingletonComponent::class)
object WalletModule {
    /** In-memory log of every request to a mint, shown under Developer options. */
    @Provides @Singleton fun requestLog(): RequestLog = RequestLog()

    /** A bad connection for developers to try the app on (Developer options); unknown until [NetworkSimulation] starts. */
    @Provides @Singleton fun networkConditions(): NetworkConditions = NetworkConditions(initial = null)

    @Provides
    @Singleton
    fun client(log: RequestLog, conditions: NetworkConditions, routes: TorRoutes): LnurlcashClient =
        // newBuilder keeps the default client's settings, including retryOnConnectionFailure(false). The log comes
        // first, so it shows a simulated delay or drop as the app saw it.
        LnurlcashClient(
            LnurlcashClient.defaultHttpClient()
                .newBuilder()
                .connectTimeout(BuildConfig.CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .readTimeout(BuildConfig.READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .addInterceptor(log.interceptor())
                .addInterceptor(conditions.interceptor())
                .build(),
            routes = routes,
        )

    /**
     * How the mints are reached: the phone's connection and the app's Tor. The wallet asks it, and it reads the wallet's mints: lazily, as
     * each is built with the other.
     */
    @Provides
    @Singleton
    @Suppress("InjectDispatcher") // Followed for as long as the process runs.
    fun torReach(
        @ApplicationContext context: Context,
        connection: ConnectionState,
        tor: TorLifecycle,
        routes: TorRoutes,
        wallet: dagger.Lazy<Wallet>,
        client: LnurlcashClient,
    ): TorReach =
        TorReach(
            context.connection(connection),
            tor.status,
            routes.forEverything,
            mintHosts = flow { emitAll(wallet.get().mints.map { all -> all.map { it.host } }) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            // Before another wallet is the one in use: the wallet waits for both, so its first request already goes out apart.
            forAnotherWallet = {
                client.dropConnections()
                tor.newIdentity()
            },
        )

    @Provides
    @Singleton
    fun wallet(
        @ApplicationContext context: Context,
        store: WalletStore,
        seeds: SeedStore,
        client: LnurlcashClient,
        policies: NotePolicies,
        strategies: NoteStrategies,
        trust: MintTrustStore,
        addressChecks: AddressChecks,
        connection: ConnectionState,
        reach: TorReach,
    ): Wallet =
        Wallet(
            store,
            seeds,
            client,
            policies = policies,
            strategies = strategies,
            trust = trust,
            addressChecks = addressChecks,
            brandTrusted = TrustedMints.parse(BuildConfig.TRUSTED_MINTS),
            maxAccounts = AppDefaults.limit(BuildConfig.MAX_ACCOUNTS),
            maxWallets = AppDefaults.limit(BuildConfig.MAX_WALLETS),
            accountName = { index -> context.getString(R.string.scanned_account_name, index + 1) },
            maxAddressFeeMsat = BuildConfig.ADDRESS_FEE_MAX_SATS.takeIf { it > 0 }?.times(1000),
            collectDefaults =
                CollectDefaults.fromConfig(
                    BuildConfig.COLLECT_AT_HOME_MINT,
                    BuildConfig.COLLECT_FEE_CAP,
                    BuildConfig.COLLECT_FEE_CAPS,
                    BuildConfig.COLLECT_RETRY_MILLIS,
                ),
            onWaitingForNetwork = { SyncWorker.scheduleOnce(context) },
            reach = reach,
            payWaitMillis = BuildConfig.SYNC_PAYMENT_WAIT_MILLIS,
            receivedGiveUpMillis = BuildConfig.RECEIVED_GIVE_UP_MILLIS,
        )

    /**
     * The phone's connection, kept up to date by the system's default network: the screens follow it as it changes. A network the system
     * blocks for this app (Data Saver, Doze, a background restriction) is offline for it: no request gets through, which says nothing about
     * a mint. (The active network, read at the start, is null while blocked.) Kept in [state], which a developer's Offline overrides.
     */
    private fun Context.connection(state: ConnectionState): StateFlow<Connection> {
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return state.connection
        state.system(connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities).connection())
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                /** The default network, and what is known of it. */
                private var network: Network? = null
                private var capabilities: NetworkCapabilities? = null
                private var blocked = false

                override fun onAvailable(network: Network) {
                    if (network == this.network) return
                    // Another network became the default: nothing of the last one carries over.
                    this.network = network
                    capabilities = null
                    blocked = false
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    onAvailable(network)
                    this.capabilities = capabilities
                    update()
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    onAvailable(network)
                    this.blocked = blocked
                    update()
                }

                override fun onLost(network: Network) {
                    // A network that is no longer the default may be reported lost after the new one came.
                    if (network != this.network) return
                    this.network = null
                    capabilities = null
                    blocked = false
                    update()
                }

                private fun update() {
                    state.system(if (blocked) Connection.Offline else capabilities.connection())
                }
            }
        )
        return state.connection
    }

    /** What the default network's capabilities (null without one) say: none that could reach the internet, one not found to, or one. */
    private fun NetworkCapabilities?.connection(): Connection =
        when {
            this == null || !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Connection.Offline
            !hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> Connection.Unverified
            else -> Connection.Online
        }

    /** dev/regtest's faucet in debug builds; without a host (release) it pays nothing. */
    @Provides
    @Singleton
    fun regtestFaucet(wallet: Wallet, preferences: AppPreferences, defaults: AppDefaults): RegtestFaucet =
        RegtestFaucet(BuildConfig.LOCAL_DEV_FAUCET.ifEmpty { null }, preferences.developerMode, wallet.homeHost, defaults.localDevMints)

    /** The built-in note strategies. A brand's code module adds its own to the same set (see docs/WHITE_LABEL.md). */
    @Provides
    @IntoSet
    fun singleNote(): NoteStrategy =
        SingleNoteStrategy(SettingsR.string.settings_strategy_single, SettingsR.string.settings_strategy_single_hint)

    @Provides
    @IntoSet
    fun manual(): NoteStrategy = ManualStrategy(SettingsR.string.settings_strategy_manual, SettingsR.string.settings_strategy_manual_hint)

    /** Every registered strategy, narrowed to the brand's `notes.strategies` and its `notes.strategy.default`. */
    @Provides
    @Singleton
    fun noteStrategies(registered: Set<@JvmSuppressWildcards NoteStrategy>): NoteStrategies =
        NoteStrategies(
            registered,
            BuildConfig.NOTE_STRATEGIES.split(',').map(String::trim).filter(String::isNotEmpty),
            BuildConfig.DEFAULT_NOTE_STRATEGY,
        )

    @Provides
    fun defaults(): AppDefaults =
        AppDefaults(
            mintSuggestions = BuildConfig.MINT_SUGGESTIONS.split(',').map(String::trim).filter(String::isNotEmpty).distinct(),
            allowMintChange = BuildConfig.ALLOW_MINT_CHANGE,
            customMints = BuildConfig.CUSTOM_MINTS,
            localDevMints = BuildConfig.LOCAL_DEV_MINTS.split(',').map(String::trim).filter(String::isNotEmpty),
            simulatedFailures = BuildConfig.DEBUG,
            defaultAmountUnit = AmountUnit.fromConfig(BuildConfig.DEFAULT_AMOUNT_UNIT),
            allowUnitChange = BuildConfig.ALLOW_UNIT_CHANGE,
            maxAccounts = AppDefaults.limit(BuildConfig.MAX_ACCOUNTS),
            maxWallets = AppDefaults.limit(BuildConfig.MAX_WALLETS),
            maxAddresses = AppDefaults.limit(BuildConfig.MAX_ADDRESSES),
            address = AddressPolicy.fromConfig(BuildConfig.LIGHTNING_ADDRESS),
            addressFee = AddressFeeChoice.fromConfig(BuildConfig.ADDRESS_FEE_ONBOARDING),
            notesView = NotesView.fromConfig(BuildConfig.NOTES_VIEW),
            historyFilter = HistoryFilterOption.fromConfig(BuildConfig.HISTORY_FILTER),
            maintenanceNotices =
                MaintenanceNoticeDefaults.fromConfig(BuildConfig.MAINTENANCE_NOTICES, BuildConfig.MAINTENANCE_NOTICES_WHEN_NOTES_HIDDEN),
            noteActions = NoteAction.fromConfig(BuildConfig.NOTE_ACTIONS),
            developerOptions = DeveloperOptions.fromConfig(BuildConfig.DEVELOPER_OPTIONS, debug = BuildConfig.DEBUG),
            releaseStage = releaseStageFromConfig(BuildConfig.RELEASE_STAGE, BuildConfig.VERSION_NAME),
            timings =
                Timings(
                    receivePollMillis = BuildConfig.SYNC_RECEIVE_MILLIS,
                    invoicePollMillis = BuildConfig.SYNC_INVOICE_MILLIS,
                    sharedNotePollMillis = BuildConfig.SYNC_SHARED_NOTE_MILLIS,
                    clipboardClearMillis = BuildConfig.CLIPBOARD_CLEAR_MILLIS,
                    relockAfterMillis = BuildConfig.RELOCK_AFTER_MILLIS,
                ),
            appLock = AppLockPolicy.fromConfig(BuildConfig.APP_LOCK),
            backupRequired = BackupRequired.fromConfig(BuildConfig.BACKUP_REQUIRED),
            backupReminderAboveMsat = BuildConfig.BACKUP_REMINDER_ABOVE_SAT * 1_000,
            connectThroughTor = BuildConfig.TOR_DEFAULT == "on",
        )
}
