package whitewallet.core.tor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import whitewallet.core.model.TorNote
import whitewallet.core.model.TorStatus
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.Reachability
import whitewallet.lnurl.Lnurl

/**
 * What Tor means for reaching the mints: to the wallet ([Reachability]: offline while Tor starts for every request, a silent mint not
 * counted while Tor isn't ready for it), and to the screens (the Tor line, Home's mark, whether a mint is Tor-only). The phone's own
 * [connection] comes first everywhere: offline, its line says so, and Tor can't connect without it.
 */
class TorReach(
    override val connection: StateFlow<Connection>,
    /** Where the app's Tor stands. */
    val status: StateFlow<TorStatus>,
    /** Whether every request goes through Tor ("Connect through Tor"); null until the setting is read. */
    private val forEverything: StateFlow<Boolean?>,
    /** The hosts of the mints of the wallet in use. */
    mintHosts: Flow<List<String>>,
    scope: CoroutineScope,
    /** Leaves nothing of the wallet in use for the next one: no connection kept open, new circuits from Tor. */
    private val forAnotherWallet: suspend () -> Unit = {},
) : Reachability {
    /** Whether a request to [host] goes through Tor now: an onion host always, every host while "Connect through Tor" isn't known off. */
    private fun needsTor(host: String): Boolean = forEverything.value != false || Lnurl.isOnion(host)

    /**
     * Every request goes through Tor, and Tor is starting. Not a Tor that failed (the next request starts it again) nor one not started yet
     * (the first request starts it).
     */
    override val preparing: StateFlow<Boolean> =
        combine(connection, status, forEverything) { _, _, _ -> preparingNow() }.stateIn(scope, SharingStarted.Eagerly, preparingNow())

    private fun preparingNow(): Boolean =
        connection.value != Connection.Offline && forEverything.value == true && status.value is TorStatus.Starting

    /** Every request goes through Tor, and Tor didn't start: asking again now would start it again, as only the user's own try does. */
    override fun preparationFailed(): Boolean = forEverything.value == true && status.value == TorStatus.Failed

    /** A mint both wallets use doesn't see them come over one circuit or one connection. */
    override suspend fun anotherWallet() = forAnotherWallet()

    /** Only over a network known to reach the internet, and for a host reached through Tor only once Tor is ready. */
    override fun silenceCounts(host: String): Boolean =
        connection.value == Connection.Online && !(needsTor(host) && status.value != TorStatus.Ready)

    /** "Connect through Tor" is on: a mint not answering is said not to answer over Tor (it may block Tor). */
    val everything: StateFlow<Boolean> =
        forEverything.map { it == true }.stateIn(scope, SharingStarted.Eagerly, forEverything.value == true)

    /**
     * Whether [host] is reached through Tor now, as it changes: a Tor-only one, or any while "Connect through Tor" is on. What opens
     * outside the app (a browser) doesn't go that way.
     */
    fun throughTor(host: Flow<String?>): Flow<Boolean> =
        combine(host, everything) { h, everything -> everything || (h != null && torOnly(h)) }.distinctUntilChanged()

    /** Whether [host] is a Tor-only mint (an onion service): reached only through Tor, which starts by itself for it. */
    fun torOnly(host: String): Boolean = Lnurl.isOnion(host)

    /**
     * The wallet in use uses Tor: "Connect through Tor" is on, or one of its mints is Tor-only, reached through Tor whatever the switch
     * says.
     */
    val uses: StateFlow<Boolean> =
        combine(forEverything, mintHosts.map { hosts -> hosts.any(::torOnly) }.distinctUntilChanged()) { everything, torOnlyMint ->
                everything == true || torOnlyMint
            }
            .stateIn(scope, SharingStarted.Eagerly, forEverything.value == true)

    /**
     * What the screens say about Tor where they say the phone is offline, while the wallet [uses] Tor and Tor isn't ready: how far it is,
     * or that it didn't start.
     */
    val note: StateFlow<TorNote?> =
        combine(connection, status, uses) { phone, status, uses -> if (phone == Connection.Offline || !uses) null else status.note() }
            .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Tor's state for the mark Home shows while the wallet [uses] Tor, null while it doesn't: [TorStatus.Off] (not connected yet, or the
     * phone offline, when Tor can't connect), starting, ready or failed.
     */
    val mark: StateFlow<TorStatus?> =
        combine(connection, status, uses) { phone, status, uses ->
                when {
                    !uses -> null
                    phone == Connection.Offline -> TorStatus.Off
                    else -> status
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * What an action reaching [hosts] says while it waits for Tor: with "Connect through Tor" on every request waits for it (a screen's
     * that knows no host yet too), and an onion host waits for it with the switch off. Null while Tor is ready or off (the request starts
     * it), or when no host is reached through Tor.
     */
    fun noteFor(vararg hosts: String?): Flow<TorNote?> =
        combine(connection, status, forEverything) { phone, status, everything ->
                if (phone == Connection.Offline || (everything != true && hosts.filterNotNull().none(::needsTor))) null else status.note()
            }
            .distinctUntilChanged()

    /** [noteFor] the hosts a screen reaches now, as they change (what is typed, the mint picked). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun noteFollowing(hosts: Flow<List<String?>>): Flow<TorNote?> =
        hosts.distinctUntilChanged().flatMapLatest { noteFor(*it.toTypedArray()) }.distinctUntilChanged()

    private fun TorStatus.note(): TorNote? =
        when (this) {
            is TorStatus.Starting -> TorNote.Connecting(percent)
            TorStatus.Failed -> TorNote.Failed
            TorStatus.Off,
            TorStatus.Ready -> null
        }

    companion object {
        /** No Tor: for a screen shown without it (a test, a preview). */
        @Suppress("InjectDispatcher") // Nothing here ever changes: there is nothing to dispatch.
        fun none(connection: StateFlow<Connection> = MutableStateFlow(Connection.Online)): TorReach =
            TorReach(
                connection,
                MutableStateFlow(TorStatus.Off),
                MutableStateFlow(false),
                flowOf(emptyList()),
                CoroutineScope(Dispatchers.Unconfined),
            )
    }
}
