package whitewallet.core.wallet

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.MnemonicCode
import fr.acinq.bitcoin.PublicKey
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import whitewallet.brand.NoteStrategy
import whitewallet.brand.WalletTask
import whitewallet.core.model.Account
import whitewallet.core.model.AccountChoice
import whitewallet.core.model.AccountSummary
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Mint
import whitewallet.core.model.MintScan
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.RegisteredAddress
import whitewallet.core.model.SetupStep
import whitewallet.core.model.TorNote
import whitewallet.core.model.WalletGroup
import whitewallet.core.model.WalletRecord
import whitewallet.core.model.isShared
import whitewallet.core.tor.TorStatus
import whitewallet.lnurl.Lnurl
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.ServiceRoot
import whitewallet.lnurlcash.Spend
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.protocol.NoteLink
import whitewallet.lnurlcash.protocol.ProtocolViolation
import whitewallet.lnurlcash.spendDomain

/**
 * The wallet's entry point. It holds several accounts, each with its own recovery phrase; everything except account management acts on the
 * *active* account. Operations that touch notes run under one lock, so counters, the journal and the note table are never written
 * concurrently, and the active account cannot change mid-operation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Wallet(
    internal val store: WalletStore,
    internal val seeds: SeedStore,
    internal val client: LnurlcashClient,
    internal val random: SecureRandom = SecureRandom(),
    internal val now: () -> Long = System::currentTimeMillis,
    private val policies: NotePolicies = NotePolicies.InMemory(),
    /** The note strategies this build offers (the brand's configuration and code). */
    private val strategies: NoteStrategies = NoteStrategies.builtIn(),
    /** Whether "collect at home mint" is offered, on by default, and its default fee cap (brand configuration). */
    val collectDefaults: CollectDefaults = CollectDefaults(),
    /** How many accounts one recovery phrase may hold (brand `accounts.max`); [AppDefaults.UNLIMITED] for no limit. */
    val maxAccounts: Int = AppDefaults.UNLIMITED,
    /** How many recovery phrases the app may hold (brand `wallets.max`); [AppDefaults.UNLIMITED] for no limit. */
    val maxWallets: Int = AppDefaults.UNLIMITED,
    /**
     * The name of an account a scan finds on a mint ([addMint], [scan]), by its index: the app's own words for it, in the user's language.
     */
    internal val accountName: (index: Long) -> String = { "${it + 1}" },
    /** The most an address fee may be (brand `addresses.fee.max`), or null for whatever the mint advertises. */
    internal val maxAddressFeeMsat: Long? = null,
    /** The user's trust choices for mints (see [mints]). */
    private val trust: MintTrustStore = MintTrustStore.InMemory(),
    /** When each address was last checked with its mint, and its answer (see [checkShownAddress]). */
    private val addressChecks: AddressChecks = AddressChecks.InMemory(),
    /** Mints the brand ships as trusted, each with its key (brand `mints.trusted`). */
    private val brandTrusted: List<MintKey> = emptyList(),
    /**
     * Asks for a refresh as soon as the device is online again: a received note is kept waiting for its mint (the app schedules a sync that
     * needs a network).
     */
    private val onWaitingForNetwork: () -> Unit = {},
    /** The phone's network connection, kept up to date: offline, a mint that doesn't answer says nothing about the mint. */
    val connection: StateFlow<Connection> = MutableStateFlow(Connection.Online),
    /** Where the app's Tor stands (see [offlineReason], [silenceCounts]); Off for a wallet without Tor. */
    val torStatus: StateFlow<TorStatus> = MutableStateFlow(TorStatus.Off),
    /** Whether every request goes through Tor ("Connect through Tor"); null until the setting is read. */
    private val torForEverything: StateFlow<Boolean?> = MutableStateFlow(false),
    /** Whether a request to a host goes through Tor now: an onion host always, every host while [torForEverything]. */
    private val needsTor: (host: String) -> Boolean = { false },
    /** How long [pay] waits for a melt's payment to settle before reporting it as pending (brand `sync.paymentWait`). */
    payWaitMillis: Long = 30_000L,
    /** How long a received note its mint refuses is tried again before it counts as refused (brand `notes.received.giveUpAfter`). */
    internal val receivedGiveUpMillis: Long = 7 * 24 * 60 * 60_000L,
    /** How the wallet behaves: wallet.properties, not the brand. */
    internal val settings: WalletSettings = WalletSettings(),
    /** Where the wallet keeps state of its own up to date, for as long as it lives ([offline]); tests pass theirs. */
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Where the entry points run ([locked], [offMain]) and keys are worked out, off the caller's thread; tests pass theirs. */
    internal val compute: CoroutineDispatcher = Dispatchers.Default,
) {
    private val lock = Mutex()

    /** See the constructor; tests shorten it. */
    internal var payWaitMillis = payWaitMillis
    /** Each account's keys by (account id, mint domain): mints on one hostname share them. */
    private val keySets = ConcurrentHashMap<Pair<String, String>, AccountKeys>()
    /** The last check of each address, by (account id, address), failed ones too; answers are also saved in [addressChecks]. */
    private val addressStatuses = MutableStateFlow<Map<Pair<String, String>, AddressStatus>>(emptyMap())

    private val onboarding = Onboarding(this)
    private val scanner = AddressScanner(this)
    private val claimer = NoteClaimer(this)
    private val received = ReceivedNotes(this)
    private val reconciler = Reconciler(this)
    private val addressCheck = AddressCheck(this)
    private val mover = FundsMover(this)
    private val inspector = KeyInspector(this)
    private val rotator = NoteRotator(this)
    private val discovery = IndexDiscovery(this)
    private val indexVerifiedAt = MutableStateFlow<Map<Triple<String, String, KeySet>, Long>>(emptyMap())
    private val policyEngine = NotePolicyEngine(this)
    private val restorer = Restore(this)
    private val payer = Payer(this)
    private val sender = NoteSender(this)
    private val noteManager = NoteManager(this)
    private val moneyMove = MoneyMove(this)
    private val invoices = InvoiceReceiver(this)
    private val mintInspector = MintInspector(this)
    private val _lastPolicyRun = MutableStateFlow<Map<String, PolicyRun>>(emptyMap())
    private val unknownNotes = UnknownNotes(this)

    /** When each unknown note was last asked about, since the app started (see [UnknownNotes.recheckDue]). */
    internal val unknownCheckedAt = mutableMapOf<String, Long>()

    /** When a mint last answered that it doesn't know a note, since the app started; before that, when the note was set aside says it. */
    internal val unknownAnsweredAt = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * Lookups that got no answer this session. Not saved: they say nothing about the key, so the last real answer stays in the store and
     * shows again after a restart.
     */
    private val failedProbes = MutableStateFlow<Map<KeyId, KeyProbe.Failed>>(emptyMap())

    /** Whether each mint answered the last time the wallet asked it, and when, by host, since the app started. */
    private val mintAnswers = MutableStateFlow<Map<String, MintAnswer>>(emptyMap())

    private data class MintAnswer(val answered: Boolean, val atMillis: Long)

    /**
     * The mints that didn't answer the last time the wallet asked them (since the app started), by host: until one answers again, money
     * there can't be spent, and none comes in there.
     */
    val mintsNotAnswering: Flow<Set<String>> =
        mintAnswers.map { answers -> answers.filterValues { !it.answered }.keys }.distinctUntilChanged()

    /** By wallet, the mints whose signing key was compared with the pinned one since the app started: [checkMintKey] asks each once. */
    private val keysCompared = MutableStateFlow<Set<Pair<String, String>>>(emptySet())

    /** [walletId] compared [host]'s signing key with its pinned one: saved for [mintsWithChangedKey] when that differs from before. */
    internal suspend fun sawKey(walletId: String, host: String, changed: Boolean) {
        keysCompared.update { it + (walletId to host) }
        if ((host in trust.changedKeys(walletId).first()) != changed) trust.setKeyChanged(walletId, host, changed)
    }

    /**
     * Whether [host]'s signing key was compared with the active wallet's pinned one since the app started: [checkMintKey] won't ask then.
     */
    suspend fun mintKeyCompared(host: String): Boolean = (walletOf(activeId()) to host) in keysCompared.value

    /**
     * Compares [host]'s signing key with the one the active wallet pinned, for [mintsWithChangedKey], once per app session: a screen that
     * says what can be done with a mint asks before the user tries. Nothing is recorded if the mint can't be asked; the next call asks
     * again.
     */
    suspend fun checkMintKey(host: String): Unit = offMain {
        val walletId = walletOf(activeId())
        val pinned = store.mint(walletId, host)?.mintPubkey ?: return@offMain
        if ((walletId to host) in keysCompared.value) return@offMain
        compareMintKey(walletId, host, pinned)
    }

    /**
     * Whether [host]'s signing key matches the one [walletId] pinned: an answer that carries no key, such as a note in use, is only taken
     * from a mint whose key matches. Asked (its payRequest, else its discovery) unless it matched earlier this app session; without an
     * answer, as last compared.
     */
    internal suspend fun keyMatches(walletId: String, host: String): Boolean {
        val pinned = store.mint(walletId, host)?.mintPubkey ?: return true
        val changed = host in trust.changedKeys(walletId).first()
        if (!changed && (walletId to host) in keysCompared.value) return true
        return compareMintKey(walletId, host, pinned)?.not() ?: !changed
    }

    /**
     * Asks [host] for its signing key and compares it with [pinned], the one [walletId] pinned, as [Onboarding.connectMint] does: none
     * counts as another. Kept for [mintsWithChangedKey]; null, and nothing kept, if the mint can't be asked.
     */
    internal suspend fun compareMintKey(walletId: String, host: String, pinned: String): Boolean? {
        val presented =
            try {
                client.mintKey(host).mintPubkey
            } catch (e: IOException) {
                return null
            } catch (e: ProtocolViolation) {
                return null
            }
        return (presented?.toHex() != pinned).also { sawKey(walletId, host, it) }
    }

    /**
     * Whether the phone is offline, one state for every screen: they say so before the user tries what needs a connection, and ask again
     * what couldn't be asked when it turns false. Back on a network, it stays true until the network is found to reach the internet
     * ([Connection.Online]), at most `back.online.verified.wait.millis` (a network that blocks the system's check never is): asked sooner,
     * the first requests could go out before the network carries them, and a screen would take back "offline" only to say a mint doesn't
     * answer.
     */
    val offline: StateFlow<Boolean> =
        // Read once: the state starts from it, and the wait applies if the network comes before the state is first followed.
        reasonNow().blocks().let { atStart ->
            channelFlow {
                    var wasOffline = atStart
                    combine(connection, torStatus, torForEverything) { _, _, _ -> reasonNow().blocks() }
                        .distinctUntilChanged()
                        .collectLatest { nowOffline ->
                            val back = wasOffline && !nowOffline
                            wasOffline = nowOffline
                            if (back)
                                withTimeoutOrNull(settings.backOnlineVerifiedWaitMillis) { connection.first { it == Connection.Online } }
                            send(nowOffline)
                        }
                }
                .stateIn(scope, SharingStarted.Eagerly, atStart)
        }

    /**
     * Follows [offline] for a screen: [onChange] gets each value, and whether the phone just came back (`back`), when what couldn't be
     * asked is asked again and what failed for being offline is no longer said. One collector for both, so the screen has taken back
     * "offline" before it acts on the return.
     */
    suspend fun followOffline(onChange: suspend (offline: Boolean, back: Boolean) -> Unit) {
        var wasOffline: Boolean? = null
        offline.collect { nowOffline ->
            onChange(nowOffline, wasOffline == true && !nowOffline)
            wasOffline = nowOffline
        }
    }

    /**
     * Why the wallet can't reach its mints now, for the screens to say, or null when it can: the phone's connection first, then Tor while
     * every request goes through it. Only [OfflineReason.Phone] and [OfflineReason.TorStarting] make the wallet [offline]: a failed Tor is
     * tried again by the next request, and a Tor not started yet is started by it.
     */
    val offlineReason: StateFlow<OfflineReason?> =
        combine(connection, torStatus, torForEverything) { _, _, _ -> reasonNow() }.stateIn(scope, SharingStarted.Eagerly, reasonNow())

    private fun reasonNow(): OfflineReason? =
        when {
            connection.value == Connection.Offline -> OfflineReason.Phone
            torForEverything.value != true -> null
            else ->
                when (val tor = torStatus.value) {
                    is TorStatus.Starting -> OfflineReason.TorStarting(tor.percent)
                    TorStatus.Failed -> OfflineReason.TorFailed
                    TorStatus.Off,
                    TorStatus.Ready -> null
                }
        }

    /**
     * What an action reaching [hosts] says while it waits for Tor: [torNote] while every request goes through Tor, and an onion host waits
     * for Tor with the switch off too. Null while Tor is ready or off (the request starts it), while the phone is offline (its own line
     * says so), or, with the switch off, when no host is reached through Tor.
     */
    fun torNoteFor(vararg hosts: String?): Flow<TorNote?> =
        combine(connection, torStatus, torForEverything) { phone, status, everything ->
                // With the switch on every request waits for Tor, a screen's that knows no host yet too.
                if (phone == Connection.Offline || (everything != true && hosts.filterNotNull().none(needsTor))) null
                else
                    when (status) {
                        is TorStatus.Starting -> TorNote.Connecting(status.percent)
                        TorStatus.Failed -> TorNote.Failed
                        TorStatus.Off,
                        TorStatus.Ready -> null
                    }
            }
            .distinctUntilChanged()

    /** [torNoteFor] the hosts a screen reaches now, as they change (what is typed, the mint picked). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun torNoteFollowing(hosts: Flow<List<String?>>): Flow<TorNote?> =
        hosts.distinctUntilChanged().flatMapLatest { torNoteFor(*it.toTypedArray()) }.distinctUntilChanged()

    /** The host a payment link, Lightning address or note link reaches, or null for what isn't one (an invoice). */
    fun linkHost(link: String): String? = Lnurl.resolve(link)?.let(Lnurl::host)

    /** "Connect through Tor" is on: a mint not answering is said not to answer over Tor (it may block Tor). */
    val everythingThroughTor: StateFlow<Boolean> =
        torForEverything.map { it == true }.stateIn(scope, SharingStarted.Eagerly, torForEverything.value == true)

    /** Whether [host] is a Tor-only mint (an onion service): reached only through Tor, which starts by itself for it. */
    fun torOnly(host: String): Boolean = Lnurl.isOnion(host)

    private fun OfflineReason?.blocks(): Boolean = this == OfflineReason.Phone || this is OfflineReason.TorStarting

    /**
     * Whether [host] not answering now is told as such: only over a network known to reach the internet ([Connection.Online]), and for a
     * host reached through Tor only once Tor is ready.
     */
    internal fun silenceCounts(host: String): Boolean =
        connection.value == Connection.Online && !(needsTor(host) && torStatus.value != TorStatus.Ready)

    /**
     * [host] answered, or ([answered] false) didn't: kept for [mintsNotAnswering]. No answer is only counted over a network known to reach
     * the internet: offline, or behind a hotel's login page, it says nothing about the mint.
     */
    internal fun heardFrom(host: String, answered: Boolean = true) {
        if (!answered && !silenceCounts(host)) return
        mintAnswers.update { it + (host to MintAnswer(answered, now())) }
    }

    /**
     * The last answer of the mint at [host] for each of the active account's keys looked up there (scans, rechecks, rotates), for the
     * developer key page. Saved, so it survives restarts.
     */
    fun keyProbes(host: String): Flow<Map<KeyId, KeyProbe>> = ofActive(emptyMap()) { id -> store.keyChecks(id, host) }

    val accounts: Flow<List<AccountSummary>>
        get() = store.accounts

    val activeAccount: Flow<AccountSummary?> =
        combine(store.accounts, store.activeAccountId) { list, id -> list.firstOrNull { it.account.id == id } }.distinctUntilChanged()

    /** The active account's primary address (Receive offers it first); null if it has none. */
    val primaryAddress: Flow<RegisteredAddress?> = ofActive(null, store::primaryAddress)

    /** The active account's wallet; null before there is an account. */
    val activeWallet: Flow<WalletRecord?> =
        combine(store.wallets, activeAccount) { wallets, active -> wallets.firstOrNull { it.id == active?.account?.walletId } }

    /**
     * The active wallet's mints whose signing key didn't match the pinned one the last time the wallet compared them, by host; saved, so
     * known from the first screen after a restart. Until it matches again, or the user accepts the new key, nothing is sent there, nothing
     * is received there and nothing open there is settled, and money there isn't counted as spendable. A refresh compares the mints it asks
     * once per app session, and those whose key didn't match on each refresh ([refresh]).
     */
    val mintsWithChangedKey: Flow<Set<String>> =
        activeWallet
            .map { it?.id }
            .distinctUntilChanged()
            .flatMapLatest { id -> id?.let(trust::changedKeys) ?: flowOf(emptySet()) }
            .distinctUntilChanged()

    /** Every wallet on the phone, oldest first, with its accounts. Only the active one is ever used; the others are listed. */
    val walletGroups: Flow<List<WalletGroup>> =
        combine(store.wallets, store.accounts) { wallets, accounts ->
                wallets
                    .sortedBy { it.createdAtMillis }
                    .mapIndexed { i, w -> WalletGroup(w, i + 1, accounts.filter { it.account.walletId == w.id }) }
            }
            .distinctUntilChanged()

    /**
     * The accounts the switcher offers and the one in use, with the names the user gave wallets. Its mark shows wherever one account's
     * things are shown when there is a choice: the brand allows several accounts or wallets, or there are several.
     */
    val accountChoice: Flow<AccountChoice> =
        combine(store.accounts, store.activeAccountId, walletGroups) { accounts, active, groups ->
                AccountChoice(
                    accounts,
                    accounts.firstOrNull { it.account.id == active }?.account?.id,
                    groups.mapNotNull { g -> g.wallet.name?.let { g.wallet.id to it } }.toMap(),
                    shown = maxAccounts > 1 || maxWallets > 1 || accounts.size > 1,
                )
            }
            .distinctUntilChanged()

    /** The active account's home mint, the one the user trusts most for its money; null while it has none. */
    val homeHost: Flow<String?> = activeAccount.map { it?.account?.homeHost }.distinctUntilChanged()
    /** The active account's notes that aren't spent: spent ones are kept for good, and no screen shows them. */
    val notes: Flow<List<Note>> = ofActive(emptyList()) { store.notes(it, NoteState.UNSPENT) }
    val balanceMsat: Flow<Long> =
        notes.map { notes -> notes.filter { it.state == NoteState.Outstanding }.sumOf { it.amountMsat } }.distinctUntilChanged()

    /**
     * The active account's received notes (see [ReceivedNote]) not claimed, newest first: kept, or no longer claimable. Claimed ones are
     * kept for good, and are the wallet's own notes now.
     */
    val receivedNotes: Flow<List<ReceivedNote>> = ofActive(emptyList()) { id -> store.receivedNotes(id, ReceivedState.UNCLAIMED) }

    /**
     * What the active account's received notes not claimed yet are worth: not in [balanceMsat] until claimed. A note whose mint hasn't said
     * yet counts what its link says.
     */
    val incomingMsat: Flow<Long> = receivedNotes.map { notes ->
        notes.filter { it.isPending }.sumOf { it.amountMsat ?: it.declaredMsat ?: 0 }
    }
    val backupVerified: Flow<Boolean> = ofActive(false, ::backupVerifiedOf)

    /** Whether the phrase of [accountId]'s wallet was written down and checked. */
    internal fun backupVerifiedOf(accountId: String): Flow<Boolean> = flow { emitAll(seeds.backupVerified(walletOf(accountId))) }

    /**
     * The last known status of the active account's primary address; null until checked. A refresh never checks it: it is checked where the
     * user shows it ([checkShownAddress]) or looks at the addresses ([checkAddresses]).
     */
    val addressStatus: Flow<AddressStatus?> =
        ofActive(null) { id ->
            combine(store.primaryAddress(id), addressStatusesOf(id)) { primary, statuses -> primary?.let { statuses[it.address] } }
        }

    /** Every Lightning address of the active account, oldest first, with its last check. */
    val addresses: Flow<List<AddressEntry>> =
        ofActive(emptyList()) { id ->
            combine(store.addresses(id), store.primaryAddress(id), addressStatusesOf(id)) { list, primary, statuses ->
                list.map { AddressEntry(it, primary?.username == it.username && primary.host == it.host, statuses[it.address]) }
            }
        }

    /** [accountId]'s addresses' last answers by address; a failed check only where nothing was ever answered (it says nothing). */
    private fun addressStatusesOf(accountId: String): Flow<Map<String, AddressStatus>> =
        combine(addressChecks.checks(accountId), addressStatuses) { saved, latest ->
            latest.filterKeys { it.first == accountId }.mapKeys { it.key.second } + saved.mapValues { it.value.status }
        }

    /** The active account's history, newest first (see [Activity]). */
    val activity: Flow<List<Activity>> = ofActive(emptyList(), ::activityOf)

    /** The user's comments on the active account's sent notes, by note id ([SharedNote.comment]): for lists of handed-out notes. */
    val sharedNoteComments: Flow<Map<String, String>> =
        ofActive(emptyMap()) { id -> store.activityComments(id).map(::sentNoteComments).distinctUntilChanged() }

    /** Account [accountId]'s history, newest first: for a screen that has to know whose history it shows. */
    fun activityOf(accountId: String): Flow<List<Activity>> = store.activities(accountId).distinctUntilChanged()

    /** The accounts of the active wallet (one recovery phrase), the active one included. */
    val activeWalletAccounts: Flow<List<AccountSummary>> =
        combine(store.accounts, activeAccount) { all, active -> all.filter { it.account.walletId == active?.account?.walletId } }
            .distinctUntilChanged()

    /** Whether the active wallet may hold another account ([maxAccounts]). */
    val canAddAccount: Flow<Boolean> = activeWalletAccounts.map { it.isEmpty() || it.size < maxAccounts }

    /**
     * The account of the active wallet to receive money into before another account can be added ([UnusedAccount], BIP-44's rule), or null
     * while one can be. [createAccount] refuses the same way.
     */
    val accountToUseFirst: Flow<UnusedAccount?> =
        activeWalletAccounts.map { accountToUseFirst(it, settings.scanStopAfterUnusedAccounts) }.distinctUntilChanged()

    /** Whether another recovery phrase may be created or restored ([maxWallets]). */
    val canAddWallet: Flow<Boolean> =
        store.accounts.map { all -> all.map { it.account.walletId }.distinct().size < maxWallets }.distinctUntilChanged()

    /** The active account's note strategy: its choice, or the brand's default. */
    val noteStrategy: Flow<NoteStrategy> = ofActive(strategies.default) { id -> policies.strategy(id).map(strategies::resolve) }

    /** The note strategies a user can choose from, in the brand's order. */
    val noteStrategies: List<NoteStrategy>
        get() = strategies.offered

    /** Whether the active account's notes on other mints are moved to its home mint (see [CollectDefaults.active]). */
    val collectAtHome: Flow<Boolean> = ofActive(false) { id -> policies.collect(id).map(collectDefaults::active) }

    /** The active account's fee cap for those moves, in percent. */
    val collectFeeCap: Flow<Int> = ofActive(collectDefaults.feeCapPercent, ::collectFeeCap)

    /** [accountId]'s fee cap for collecting, in percent: its own setting, or the brand's default. */
    private fun collectFeeCap(accountId: String): Flow<Int> = policies.collectFeeCap(accountId).map { it ?: collectDefaults.feeCapPercent }

    /** Whether the active account pays from notes on other mints before its home mint's; off: the home mint's first. */
    val payFromOtherMintsFirst: Flow<Boolean> = ofActive(false, policies::payFromOtherMintsFirst)

    /** Sets which mint the active account's payments use first: other mints ([enabled]) or the home mint. */
    suspend fun setPayFromOtherMintsFirst(enabled: Boolean) = policies.setPayFromOtherMintsFirst(activeId(), enabled)

    /**
     * Whether the active account's user wants to be told what the note policies did by themselves; null until they choose (then
     * [MaintenanceNoticeDefaults.active] decides).
     */
    val maintenanceNoticesChoice: Flow<Boolean?> = ofActive(null, policies::maintenanceNotices)

    suspend fun setMaintenanceNotices(enabled: Boolean) = policies.setMaintenanceNotices(activeId(), enabled)

    /** Names the active wallet; a blank [name] takes its name away, and it shows its number again. A name is only on this phone. */
    suspend fun renameWallet(name: String) = locked {
        store.wallet(walletOf(activeId()))?.let { store.saveWallet(it.copy(name = name.trim().ifEmpty { null })) }
    }

    /** Names the active account; [name] must not be blank. A name is only on this phone. */
    suspend fun renameAccount(name: String) = locked {
        require(name.isNotBlank()) { "an account needs a name" }
        accountOf(activeId())?.let { store.saveAccount(it.copy(name = name.trim())) }
    }

    /** Switches collecting at its home mint on or off for the active account and applies it right away. */
    suspend fun setCollectAtHome(enabled: Boolean) = locked {
        check(collectDefaults.offered) { "collecting at the home mint is not offered" }
        val id = activeId()
        policies.setCollect(id, enabled)
        applyPolicies(id)
    }

    /** Sets the active account's fee cap for collecting, in percent, and applies it right away. */
    suspend fun setCollectFeeCap(percent: Int) = locked {
        require(percent in 0..100) { "fee cap must be 0 to 100 percent" }
        val id = activeId()
        policies.setCollectFeeCap(id, percent)
        applyPolicies(id)
    }

    /** Until when collecting leaves the account's mint at [host] alone after a failed move; 0 if it doesn't. Kept across restarts. */
    internal suspend fun collectBlockedUntil(accountId: String, host: String): Long = policies.collectWaits(accountId).first()[host] ?: 0

    internal suspend fun blockCollect(accountId: String, host: String, untilMillis: Long) =
        policies.setCollectWait(accountId, host, untilMillis)

    /** Until when renewing the account's notes at each mint waits after the mint refused a renewal, by host. Kept across restarts. */
    internal suspend fun renewalWaits(accountId: String): Map<String, Long> = policies.renewalWaits(accountId).first()

    internal suspend fun waitToRenew(accountId: String, host: String, untilMillis: Long) =
        policies.setRenewalWait(accountId, host, untilMillis)

    private val _task = MutableStateFlow<WalletTask?>(null)

    /**
     * What the wallet works on right now that changes what the user sees (see [WalletTask]); null while it works on nothing that takes a
     * mint's answer. Set by [refresh], [recheckNotes] and the note policies.
     */
    val task: StateFlow<WalletTask?> = _task.asStateFlow()

    /** Runs [block] under the wallet's lock if nothing holds it now: a write that may wait for the next time ([MintInspector.details]). */
    internal suspend fun ifFree(block: suspend () -> Unit) {
        if (!lock.tryLock()) return
        try {
            block()
        } finally {
            lock.unlock()
        }
    }

    /**
     * Runs [block] as [task], then goes back to what the wallet worked on before (a refresh around maintenance). Only under the lock, so
     * tasks nest and never interleave.
     */
    internal suspend fun <T> working(task: WalletTask, block: suspend () -> T): T {
        val before = _task.value
        _task.value = task
        try {
            return block()
        } finally {
            _task.value = before
        }
    }

    /** The last time the active account's note policies changed something, if they have this session. */
    val lastPolicyRun: Flow<PolicyRun?> = combine(store.activeAccountId, _lastPolicyRun) { id, runs -> runs[id] }

    /** Saves the active account's note strategy (one of [noteStrategies], by id) and applies it right away. */
    suspend fun setNoteStrategy(strategyId: String) = locked {
        require(strategies.isOffered(strategyId)) { "note strategy '$strategyId' is not offered" }
        val id = activeId()
        policies.setStrategy(id, strategyId)
        applyPolicies(id)
    }

    /** Whether there is an active account whose wallet is set up (no [setupStep] left). */
    suspend fun isSetUp(): Boolean = store.currentAccountId()?.let { store.wallet(walletOf(it))?.setupStep == null } ?: false

    /** Where the active wallet's setup is ([SetupStep]); null once it is set up, or without a wallet. Survives a restart. */
    val setupStep: Flow<SetupStep?> = activeWallet.map { it?.setupStep }.distinctUntilChanged()

    /** Moves the active wallet's setup on to [step], or ends it (null): from then on it opens as any wallet. */
    suspend fun setSetupStep(step: SetupStep?) = locked {
        val walletId = walletOf(activeId())
        store.wallet(walletId)?.let {
            store.saveWallet(it.copy(setupStep = step, activeBeforeSetup = it.activeBeforeSetup.takeIf { step != null }))
        }
    }

    /**
     * Creates a wallet: a fresh recovery phrase and its first account, named [name], with no mint and no address. It becomes active, at the
     * start of its setup ([SetupStep.Mint]); the account active before comes back if the setup is abandoned ([abandonSetup]).
     */
    suspend fun createWallet(name: String): CreateAccountResult = locked { onboarding.createWallet(name) }

    /**
     * Adds the active wallet's next account, named [name], at its lowest free index, and makes it active. It exists on each of the wallet's
     * mints at once, and its index may have been used before (on another phone, or by an account removed from this one): what it already
     * holds there is looked for first, as a restore does ([onProgress] follows that scan). A scan that stops before it is through leaves no
     * account ([CreateAccountResult.ScanFailed]): try again once every mint of the wallet answers. An address derived from the phrase that
     * is still registered to the account is listed again. Runs to its end if the screen that asked is left.
     */
    suspend fun createAccount(name: String, onProgress: (ScanProgress) -> Unit = {}): CreateAccountResult =
        withContext(NonCancellable) {
            locked {
                onboarding
                    .createAccount(name) { restorer.scanAccount(it, onProgress) }
                    .also { if (it is CreateAccountResult.Created) takeBackAddresses() }
            }
        }

    /**
     * The active account's seed-derived address on each of its wallet's mints, if still registered to it (an account added again after it
     * was removed): listed again, the first as its primary one. Only lookups are sent; an address not found here still receives.
     */
    private suspend fun takeBackAddresses() {
        val id = activeId()
        for (mint in store.mints(walletOf(id)).first()) {
            val name = recoverableUsername(mint.host) ?: continue
            if (store.addresses(id).first().isEmpty()) onboarding.claimAddress(name, mint.host)
            else onboarding.addAddress(name, Int.MAX_VALUE, mint.host)
        }
    }

    /**
     * What removing the active account would meet: what stands against it, the money it holds and the addresses it would leave. Only read,
     * so it doesn't wait for an operation under way (a refresh); [removeAccount] checks again.
     */
    suspend fun accountRemoval(): AccountRemoval = removal(activeId())

    private suspend fun removal(id: String): AccountRemoval {
        val notes = store.notes(id, NoteState.UNSPENT).first()
        // Claimed ones are kept for good and stand against nothing: only those still coming in, and archived ones.
        val received = store.receivedNotes(id, ReceivedState.PENDING + ReceivedState.Archived).first()
        val incoming = received.filter { it.isPending }
        val blocked =
            when {
                siblings(id).size <= 1 -> RemoveAccountResult.LastAccount
                notes.isNotEmpty() || incoming.isNotEmpty() -> RemoveAccountResult.InUse(AccountUse.Money)
                store.journal(UNSETTLED).any { it.accountId == id } -> RemoveAccountResult.InUse(AccountUse.OpenOperation)
                // Not money the wallet counts, but its spend is the only copy: the user tries it again or removes it first.
                received.any { it.state == ReceivedState.Archived } -> RemoveAccountResult.InUse(AccountUse.ArchivedNotes)
                else -> null
            }
        val held =
            notes.filter { it.state == NoteState.Outstanding }.sumOf { it.amountMsat } +
                incoming.sumOf { it.amountMsat ?: it.declaredMsat ?: 0 }
        return AccountRemoval(blocked, held, store.addresses(id).first().map { it.address })
    }

    /**
     * Removes the active account from this phone, if it holds nothing and isn't its wallet's last ([accountRemoval]): its history, its
     * addresses as this phone knows them and its settings go. Nothing changes at a mint: its addresses stay registered, and whatever is
     * paid to its keys later is found when an account is added again, which takes the lowest free index ([createAccount]). Another account
     * of the wallet becomes active. Runs to its end if the screen that asked is left.
     */
    suspend fun removeAccount(): RemoveAccountResult =
        withContext(NonCancellable) {
            locked {
                val id = activeId()
                removal(id).blocked?.let {
                    return@locked it
                }
                val next = siblings(id).filter { it.id != id }.minBy { it.index }.id
                deleteActive(prefer = next, wholeWallet = false)
                RemoveAccountResult.Removed(next)
            }
        }

    /**
     * Gives up the active wallet's setup: the wallet goes from this device, and the account active before it is active again. Refused for a
     * wallet created here and never backed up once it holds something (a note, a received note, an open operation, an address, registered
     * or held): its phrase would be gone with it.
     */
    suspend fun abandonSetup(): AbandonResult = locked {
        val id = activeId()
        val walletId = walletOf(id)
        val record = checkNotNull(store.wallet(walletId)?.takeIf { it.setupStep != null }) { "no setup in progress" }
        if (!seeds.backupVerified(walletId).first() && holdsAnything(siblings(id).map { it.id }.toSet()))
            return@locked AbandonResult.Refused
        AbandonResult.Abandoned(deleteActive(prefer = record.activeBeforeSetup, wholeWallet = true))
    }

    private suspend fun holdsAnything(ids: Set<String>): Boolean =
        store.journal(UNSETTLED).any { it.accountId in ids } ||
            ids.any { id ->
                store.hasNotes(id) || store.hasReceivedNotes(id) || store.addresses(id).first().isNotEmpty()
            }

    /**
     * Brings a wallet back from its recovery phrase and makes its first account active, at the start of its setup ([SetupStep.Mint]): only
     * the phrase comes in, and no mint is asked. Adding a mint ([addMint]) finds what it holds there (see [Restore]). No address comes back
     * by itself: [claimAddress] accepts one it already owns.
     */
    suspend fun restore(phrase: String, accountName: String): RestoreResult = locked { restorer.restore(phrase, accountName) }

    /** The active account's BIP-39 recovery phrase. Only for the backup screen; never log or persist it elsewhere. */
    suspend fun recoveryPhrase(): List<String> = checkNotNull(seeds.load(walletOf(activeId()))) { "account has no seed" }

    suspend fun markBackupVerified() = seeds.setBackupVerified(walletOf(activeId()))

    /** Claims [username] on [host] as the active account's primary address and confirms the claim (or takes back one it owns). */
    suspend fun claimAddress(username: String, host: String): OnboardResult = locked { onboarding.claimAddress(username, host) }

    /** Validates and stores a mint (and pins its key) without registering a username. */
    suspend fun connectMint(host: String): ConnectResult = locked {
        val id = store.currentAccountId() ?: return@locked ConnectResult.Failed(OnboardResult.MintInvalid(MintRefusal.NoAccount))
        onboarding.connectMint(walletOf(id), host).also {
            if (it is ConnectResult.Connected) onboarding.homeIfNone(walletOf(id), it.mint.host)
        }
    }

    /**
     * Checks whether [username]@[host] is free, taken, or already the active account's. Pass [forNewAccount] when choosing a name for an
     * account that does not exist yet, so nothing counts as ours. Read-only.
     */
    suspend fun checkAddress(username: String, host: String, forNewAccount: Boolean = false): AddressStatus = offMain {
        // A name to choose: held to the rule for registering one.
        val name = Onboarding.normalizeUsername(username) ?: return@offMain AddressStatus.Invalid(AddressProblem.Name)
        addressCheck.check(name, host, if (forNewAccount) null else store.currentAccountId())
    }

    /**
     * Registers another address for the active account: on its home mint, or on [host] (same recovery phrase, that mint's own keys; never
     * the primary address). Refused with [OnboardResult.LimitReached] once the account holds [limit] addresses there.
     */
    suspend fun addAddress(username: String, limit: Int, host: String? = null): OnboardResult = locked {
        onboarding.addAddress(username, limit, host)
    }

    /** The fee [host] asks to register an address (LUD-26), or null for none. Throws IOException when the mint can't be reached. */
    suspend fun addressFeeMsat(host: String): Long? = offMain { client.servicePayRequest(host).fee?.addressMsat?.takeIf { it > 0 } }

    /** Pays held [address]'s fee from the account's notes on its mint, which registers it there and then. */
    suspend fun payAddressFee(address: RegisteredAddress): PayResult? {
        val preview = previewPayment(address.feeInvoice ?: return null) as? PayPreview.Ready ?: return null
        val paid = pay(preview, preview.fixedAmountMsat ?: return null)
        locked { onboarding.settleHeld(activeId(), address) }
        return paid
    }

    /** Asks the mint about held [address] of the active account: the address as it is now, or null once its hold is over. */
    suspend fun checkHeldAddress(address: RegisteredAddress): RegisteredAddress? = locked {
        val id = activeId()
        onboarding.settleHeld(id, address)
        store.addresses(id).first().firstOrNull { it.username == address.username && it.host == address.host }
    }

    /**
     * Checks [shown], an address of the active account, with its mint as it is shown to be handed out (Receive), unless its last answer is
     * younger than `address.check.interval.millis`: each check tells the mint, signed, that this phone holds the name.
     */
    suspend fun checkShownAddress(shown: String): Unit = offMain {
        val id = activeId()
        val address = store.addresses(id).first().firstOrNull { it.address == shown && it.feeInvoice == null } ?: return@offMain
        val last = addressChecks.checks(id).first()[address.address]
        if (last != null && now() - last.atMillis < settings.addressCheckIntervalMillis) return@offMain
        setAddressStatus(id, address.address, addressCheck.check(address.username, address.host, id))
    }

    /** Checks every address of the active account, or only [address], against its mint. */
    suspend fun checkAddresses(address: RegisteredAddress? = null): Unit = offMain {
        val id = activeId()
        for (a in address?.let(::listOf) ?: store.addresses(id).first()) {
            setAddressStatus(id, a.address, addressCheck.check(a.username, a.host, id))
        }
    }

    /** Makes one of the active account's addresses the primary one (Receive offers it first), on whichever mint it is. */
    suspend fun setPrimaryAddress(address: RegisteredAddress) = locked {
        val id = activeId()
        check(store.addresses(id).first().any { it.username == address.username && it.host == address.host }) {
            "not an address of this account"
        }
        store.setPrimaryAddress(id, address.username, address.host)
    }

    /**
     * Makes the mint at [host] the active account's home mint, the one the user trusts most for its money: its invoices are made there, and
     * collecting moves its notes there. Connects to it first (pinning its key) if the wallet doesn't have it yet. Then [moveMoney] of
     * [lines] (as the user confirmed them) to it, with nothing in between: a refresh slipping in would collect the money itself (when the
     * account collects) and leave the move nothing to do. Nothing moves unless the change succeeds. Addresses stay where they are, and the
     * old home stays trusted if it was.
     */
    suspend fun setHomeMint(host: String, lines: List<MovePreview.Line> = emptyList()): HomeChanged<ConnectResult> = locked {
        val (id, keepTrusted) =
            leavingHome(host) ?: return@locked HomeChanged(ConnectResult.Failed(OnboardResult.MintInvalid(MintRefusal.AlreadyHome)))
        val walletId = walletOf(id)
        val result = onboarding.connectMint(walletId, host)
        if (result !is ConnectResult.Connected) return@locked HomeChanged(result)
        accountOf(id)?.let { store.saveAccount(it.copy(homeHost = result.mint.host)) }
        onboarding.homeIfNone(walletId, result.mint.host)
        keepTrusted?.let { trust.setTrusted(walletId, it, true) }
        HomeChanged(result, moneyMove.move(id, result.mint.host, lines))
    }

    /**
     * Developer: the active account has no home mint any more, as when its home mint was removed, so what depends on one (a link received
     * over Lightning picks its mint, Receive asks for one) can be tried. Its mints, notes and addresses stay, and the old home stays
     * trusted if it was, as with [setHomeMint], which gives it one again.
     */
    suspend fun forgetHomeMint(): Unit = locked {
        val id = activeId()
        val home = homeOf(id) ?: return@locked
        val walletId = walletOf(id)
        val trusted = store.mint(walletId, home)?.mintPubkey?.let { MintKey(home, it) }?.takeIf { isTrusted(walletId, it) }
        accountOf(id)?.let { store.saveAccount(it.copy(homeHost = null)) }
        trusted?.let { trust.setTrusted(walletId, it, true) }
    }

    /**
     * What moving the active account's money to [toHost] would do: per mint holding it (only [fromHost], if given), what arrives and the
     * fee, or why it can't move. Null if [toHost] is not a valid host. Connects to [toHost] (pinning its key) to ask for the quotes;
     * nothing is paid.
     */
    suspend fun previewMove(toHost: String, fromHost: String? = null): MovePreview? = offMain {
        val id = activeId()
        val h = Onboarding.normalizeHost(toHost) ?: return@offMain null
        moneyMove.preview(id, h, fromHost, collectFeeCap(id).first())
    }

    /**
     * Moves the money of [lines] (from [previewMove], as the user confirmed them) to [toHost]: per mint, its notes combined into one and
     * paid over Lightning, only at the confirmed fee or less. Says per mint what happened.
     */
    suspend fun moveMoney(toHost: String, lines: List<MovePreview.Line>): List<MoneyMoved> = locked {
        val h = requireNotNull(Onboarding.normalizeHost(toHost)) { "not a valid host" }
        moneyMove.move(activeId(), h, lines)
    }

    /**
     * The active account and its home mint's trusted key, about to be left for [host]; null if [host] already is the home. Its trust is
     * read now: once the account has moved, the home default may no longer cover it.
     */
    private suspend fun leavingHome(host: String): Pair<String, MintKey?>? {
        val id = activeId()
        val home = homeOf(id) ?: return id to null
        if (Onboarding.normalizeHost(host) == home) return null
        val walletId = walletOf(id)
        return id to store.mint(walletId, home)?.mintPubkey?.let { MintKey(home, it) }?.takeIf { isTrusted(walletId, it) }
    }

    /** Frees one of the active account's addresses at its mint. Freeing the primary one leaves the account without one. */
    suspend fun unregisterAddress(address: RegisteredAddress): UnregisterResult = locked {
        onboarding.unregister(activeId(), address)
    }

    /** Registers [address] again, once its mint says the name is free: it is one of the account's, so the limit doesn't apply. */
    suspend fun registerAgain(address: RegisteredAddress): OnboardResult = locked {
        onboarding.addAddress(address.username, limit = Int.MAX_VALUE, address.host)
    }

    /**
     * Removes [address] from the account if its mint says, checked now, that it is someone else's or no one's: payments to it never reach
     * this wallet again, and there is nothing to free. Whether it was removed.
     */
    suspend fun removeLostAddress(address: RegisteredAddress): Boolean = locked {
        val id = activeId()
        val status = addressCheck.check(address.username, address.host, id)
        if (status != AddressStatus.Taken && status != AddressStatus.Available) {
            setAddressStatus(id, address.address, status)
            return@locked false
        }
        store.deleteAddress(id, address.username, address.host)
        setAddressStatus(id, address.address, null)
        true
    }

    suspend fun switchAccount(accountId: String) = locked {
        checkNotNull(store.account(accountId)) { "unknown account" }
        store.setActiveAccount(accountId)
    }

    /**
     * Reads what the user entered or scanned: an invoice, a Lightning address or a pay link (see [Payer]). With [from], the payment is made
     * from that mint's notes only; else the wallet chooses as [payOrder] says.
     */
    suspend fun previewPayment(input: String, from: String? = null): PayPreview = offMain { payer.preview(input, from) }

    /** The most one payment or note can be from each of the active account's mints, by host; mints it can't pay from aren't in it. */
    suspend fun sendableByMint(): Map<String, Long> = offMain { payer.availableByMint() }

    /** What the active account holds on each mint whose signing key doesn't match, by host: not sendable until it matches again. */
    suspend fun heldWhereKeyChanged(): Map<String, Long> {
        val changed = mintsWithChangedKey.first()
        return notes
            .first()
            .filter { it.state == NoteState.Outstanding && it.host in changed }
            .groupBy { it.host }
            .mapValues { (_, n) -> n.sumOf { it.amountMsat } }
    }

    /** Whether [amountMsat] can be paid to [preview]'s destination right now, and the fee. */
    suspend fun quotePayment(preview: PayPreview.Ready, amountMsat: Long): PayQuote = offMain { payer.quote(preview, amountMsat) }

    /** Pays [amountMsat] to [preview]'s destination from the active account. [comment] goes to pay links that accept one. */
    suspend fun pay(preview: PayPreview.Ready, amountMsat: Long, comment: String? = null): PayResult = locked {
        payer.pay(preview, amountMsat, comment)
    }

    /**
     * The name the active account suggests first on [host]: derived from its recovery phrase, so a restore finds the address again. Null
     * for an invalid host, or without a phrase on this device.
     */
    suspend fun defaultUsername(host: String): String? {
        val h = Onboarding.normalizeHost(host) ?: return null
        val keys = keysIfSeeded(store.currentAccountId(), h) ?: return null
        return withContext(compute) { DefaultAddress.names(keys).first() }
    }

    /**
     * After a restore: the seed-derived address on [host] that is still registered to the active account, if any. Null if none is (it was
     * never taken, or was unregistered) or the mint can't be reached.
     */
    suspend fun recoverableUsername(host: String): String? = offMain {
        val accountId = activeId()
        val h = Onboarding.normalizeHost(host) ?: return@offMain null
        val keys = keysIfSeeded(accountId, h) ?: return@offMain null
        DefaultAddress.names(keys).firstOrNull { addressCheck.check(it, h, accountId) == AddressStatus.Ours }
    }

    /** The active account's addresses a restore can't find by itself (not seed-derived): to be written down. */
    suspend fun addressesToWriteDown(): List<String> {
        val accountId = activeId()
        return store
            .addresses(accountId)
            .first()
            .filter { address ->
                val keys = keysIfSeeded(accountId, address.host) ?: return@filter true
                address.username !in DefaultAddress.names(keys)
            }
            .map { it.address }
    }

    /** A mint as the details page shows it, checked live (this also refreshes its stored fees and limits). */
    suspend fun mintDetails(host: String): MintDetails = offMain { mintInspector.details(host) }

    /**
     * The watch-only key (`cx1`) of the active account's [address]: it lets someone see the notes paid to that address, never spend them.
     * Null if there is no recovery phrase on this device.
     */
    suspend fun watchOnlyKey(address: RegisteredAddress): String? {
        val accountId = activeId()
        return keysIfSeeded(accountId, address.host)?.share(address.share)?.cx1()
    }

    /** The most one note can be sent as, or one payment be, from the active account's notes: all it has on one mint ([from], if given). */
    suspend fun sendableNoteMsat(from: String? = null): Long = offMain { sender.availableMsat(from) }

    /** What sending [amountMsat] as a note would cost, or why it can't be made; with [from], made from that mint's notes. */
    suspend fun quoteNote(amountMsat: Long, from: String? = null): PayQuote = offMain { sender.quote(amountMsat, from) }

    /**
     * Makes a note worth exactly [amountMsat] and hands it out as a link (out of the balance until taken back). With [from], it is made
     * from that mint's notes; else the wallet chooses as for a payment.
     */
    suspend fun createNote(amountMsat: Long, from: String? = null): CreateNoteResult = locked { sender.create(amountMsat, from) }

    /** A sent note of the active account, with its link while nobody has claimed it. */
    suspend fun sharedNote(id: String): SharedNote? = sender.sharedNote(id)

    /**
     * Sets the user's own comment on the active account's sent note [id] (who it's for): one line, at most
     * [whitewallet.core.model.ACTIVITY_COMMENT_MAX] characters, blank removes it. Kept on the phone only, never in the link, and not
     * restored from the recovery phrase. Not [locked]: it touches no money, so typing never waits for a refresh. False if there is no such
     * note in the active account.
     */
    suspend fun setSharedNoteComment(id: String, text: String): Boolean = sender.setComment(id, text)

    /** Takes back a sent note nobody has claimed yet. */
    suspend fun reclaimNote(id: String): ReclaimResult = locked {
        val accountId = activeId()
        sender.reclaim(id).also { applyPolicies(accountId) }
    }

    /** The active wallet's notes that aren't spent, every account's, for what concerns the whole wallet. */
    private val walletNotes: Flow<List<Note>> = ofActiveWalletAccounts { store.notes(it, NoteState.UNSPENT) }

    /** The active wallet's Lightning addresses, every account's. */
    private val walletAddresses: Flow<List<RegisteredAddress>> = ofActiveWalletAccounts(store::addresses)

    /** The active account's home mint, and the homes of every account of its wallet: each is trusted by default. */
    private val walletHomes: Flow<Pair<String?, Set<String>>> =
        combine(homeHost, activeWalletAccounts) { home, accounts -> home to accounts.mapNotNull { it.account.homeHost }.toSet() }

    /** The active wallet's trust choices: trusted and untrusted mints. */
    private val walletTrust: Flow<Pair<Set<MintKey>, Set<MintKey>>> =
        ofActiveWallet(emptySet<MintKey>() to emptySet()) { combine(trust.trusted(it), trust.untrusted(it), ::Pair) }

    /**
     * Every mint the active wallet has used (connected to, or holding any of its accounts' notes), until removed ([removeMint]): its key,
     * whether it's trusted and why, whether it is the active account's home mint, and whether it can be removed. That home first, then by
     * host. Trust follows [isTrusted]. Nothing about one account's money: see [accountMints]. Another wallet's mints, keys and trust are
     * its own.
     */
    val mints: Flow<List<MintInfo>> =
        combine(ofActiveWallet(emptyList(), store::mints), walletHomes, walletNotes, walletAddresses, walletTrust) {
                mints,
                (home, homes),
                held,
                addresses,
                (trusted, untrusted) ->
                val keys = mints.associate { it.host to it.mintPubkey }
                val known = mints.associateBy { it.host }
                (keys.keys + held.map { it.host })
                    .distinct()
                    .map { host ->
                        val key = keys[host]
                        val default = key?.let { trustDefault(MintKey(host, it), pinned = it, homes) }
                        MintInfo(
                            host,
                            pubkey = key,
                            trusted = key != null && isTrusted(MintKey(host, key), default, trusted, untrusted),
                            trustedByDefault = default,
                            isHome = host == home,
                            removable = held.none { it.host == host } && addresses.none { it.host == host },
                            scan = known[host]?.scan,
                            scannedAtMillis = known[host]?.scanFinishedAtMillis,
                        )
                    }
                    .sortedWith(compareBy({ !it.isHome }, { it.host }))
            }
            .distinctUntilChanged()

    /**
     * The active wallet uses Tor: "Connect through Tor" is on, or one of its mints is Tor-only ([torOnly]), reached through Tor whatever
     * the switch says.
     */
    val usesTor: StateFlow<Boolean> =
        combine(torForEverything, mints.map { all -> all.any { torOnly(it.host) } }.distinctUntilChanged()) { everything, torOnlyMint ->
                everything == true || torOnlyMint
            }
            .stateIn(scope, SharingStarted.Eagerly, torForEverything.value == true)

    /**
     * What the screens say about Tor where they say the phone is offline, while the wallet [usesTor] and Tor isn't ready: how far it is, or
     * that it didn't start. Nothing while the phone is offline: its own line says so, and Tor can't connect without it.
     */
    val torNote: StateFlow<TorNote?> =
        combine(connection, torStatus, usesTor) { phone, status, uses ->
                if (phone == Connection.Offline || !uses) null
                else
                    when (status) {
                        is TorStatus.Starting -> TorNote.Connecting(status.percent)
                        TorStatus.Failed -> TorNote.Failed
                        TorStatus.Off,
                        TorStatus.Ready -> null
                    }
            }
            .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Tor's state for the mark Home shows while the wallet [usesTor], null while it doesn't: [TorStatus.Off] (not connected yet, or the
     * phone offline, when Tor can't connect), starting, ready or failed.
     */
    val torMark: StateFlow<TorStatus?> =
        combine(connection, torStatus, usesTor) { phone, status, uses ->
                when {
                    !uses -> null
                    phone == Connection.Offline -> TorStatus.Off
                    else -> status
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, null)

    /** [accountMints], without whether each answers. */
    private val mintsHeld: Flow<List<AccountMint>> =
        combine(homeHost, notes, ofActive(emptyList(), store::addresses), trustedHosts(), unknownAnsweredAt) {
                home,
                notes,
                addresses,
                trusted,
                answeredAt ->
                val live = notes.filter { it.state == NoteState.Outstanding }
                val setAside = notes.filter { it.state == NoteState.Unknown }
                // Archived ones keep their mint listed (they hold it, see removeMint), without a warning. Home's warning is about the
                // balance:
                // a note handed out as a link was out of it already, and its own page and the notes view tell of it.
                val unknown = setAside.filter { !it.isArchived && it.handedOut == null }
                (listOfNotNull(home) + live.map { it.host } + setAside.map { it.host } + addresses.map { it.host })
                    .distinct()
                    .map { host ->
                        AccountMint(
                            host,
                            isHome = host == home,
                            balanceMsat = live.filter { it.host == host }.sumOf { it.amountMsat },
                            noteCount = live.count { it.host == host },
                            addresses = addresses.count { it.host == host },
                            trusted = host in trusted,
                            unknownCount = unknown.count { it.host == host },
                            unknownMsat = unknown.filter { it.host == host }.sumOf { it.amountMsat },
                            unknownAskedAtMillis =
                                unknown.filter { it.host == host }.maxOfOrNull { maxOf(it.updatedAtMillis, answeredAt[it.id] ?: 0) } ?: 0,
                            // Set aside when last changed: answers that it still doesn't know it change nothing.
                            unknownGraceEndsAtMillis =
                                unknown
                                    .filter { it.host == host }
                                    .minOfOrNull { it.updatedAtMillis }
                                    ?.plus(settings.unknownNoteGracePeriodMillis) ?: 0,
                        )
                    }
                    .sortedWith(compareBy({ !it.isHome }, { it.host }))
            }
            .distinctUntilChanged()

    /**
     * The active account's mints: its home, then every mint where it has money (or notes it doesn't know) or a Lightning address, by host;
     * with its money there. What the account can do there (change home, move money) starts from here. Declared after [mintsHeld], which it
     * is built from.
     */
    val accountMints: Flow<List<AccountMint>> =
        mintsHeld
            .combine(mintsNotAnswering) { mints, silent -> mints.map { it.copy(answering = it.host !in silent) } }
            .distinctUntilChanged()

    /**
     * Forgets the active wallet's mint at [host]: its pinned signing key and the user's trust choice for it, so adding it again is a first
     * contact (as after a restore). Only if no account of the wallet has a note that isn't spent, an address or an unsettled operation
     * there ([RemoveMintResult.InUse] says which); notes and history are never touched. An account that had it as its home mint has none
     * afterwards, until the user picks one. Another wallet's mint stays. Runs to its end if the screen that asked is left.
     */
    suspend fun removeMint(host: String): RemoveMintResult =
        withContext(NonCancellable) {
            locked {
                val h = Onboarding.normalizeHost(host) ?: host
                val id = activeId()
                val walletId = walletOf(id)
                val accounts = siblings(id)
                val ids = accounts.map { it.id }.toSet()
                val use =
                    when {
                        accounts.any { a -> store.notes(a.id, NoteState.UNSPENT).first().any { it.host == h } } -> MintUse.Notes
                        accounts.any { a -> store.addresses(a.id).first().any { it.host == h } } -> MintUse.Address
                        store.journal(UNSETTLED).any { it.host == h && it.accountId in ids } -> MintUse.OpenOperation
                        else -> null
                    }
                if (use != null) return@locked RemoveMintResult.InUse(use)
                store.mint(walletId, h)?.mintPubkey?.let { trust.forget(walletId, MintKey(h, it)) }
                store.removeMint(walletId, h)
                // Added again, it pins the key it presents then: what was compared with the old one says nothing.
                keysCompared.update { it - (walletId to h) }
                trust.setKeyChanged(walletId, h, changed = false)
                // Nothing of any account is left there: the ones that had it as home have none now.
                accounts.filter { it.homeHost == h }.forEach { store.saveAccount(it.copy(homeHost = null)) }
                RemoveMintResult.Removed
            }
        }

    /** Whether the active wallet has a mint at all; without one, it can't receive until one is added ([addMint]). */
    val hasMint: Flow<Boolean> = ofActiveWallet(true) { id -> store.mints(id).map { it.isNotEmpty() } }.distinctUntilChanged()

    /** Hosts of the active wallet's trusted mints, for highlighting notes. */
    val trustedHosts: Flow<Set<String>>
        get() = trustedHosts()

    private fun trustedHosts(): Flow<Set<String>> =
        mints.map { list -> list.filter { it.trusted }.map { it.host }.toSet() }.distinctUntilChanged()

    /** Trusts or untrusts [host] in the active wallet, with the key it pinned for it. A mint without a pinned key can't be trusted. */
    suspend fun setMintTrusted(host: String, trusted: Boolean) {
        val walletId = walletOf(activeId())
        val key = checkNotNull(store.mint(walletId, host)?.mintPubkey) { "no signing key known for $host" }
        trust.setTrusted(walletId, MintKey(host, key), trusted)
    }

    /**
     * Keeps using [host] in the active wallet with the signing key [key] it now presents in place of the pinned one, once the user has seen
     * the change. Only that key: if the mint presents yet another one (or none), nothing changes and false is returned. A mint the user
     * trusted stays trusted with the new key, and the wallet's notes held there get the mint's certificates under the new key (see
     * [recertify]). Another wallet keeps the old key until it accepts the new one itself.
     */
    suspend fun acceptMintKey(host: String, key: String): Boolean = locked {
        val walletId = walletOf(activeId())
        val mint = store.mint(walletId, host) ?: return@locked false
        @Suppress("TooGenericExceptionCaught") // Not asked, not accepted: whatever stopped it.
        val presented =
            try {
                client.mintKey(host).mintPubkey
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@locked false
            }
        if (presented == null || presented.toHex() != key) return@locked false
        val old = mint.mintPubkey
        store.saveMint(mint.copy(mintPubkey = key))
        sawKey(walletId, host, changed = false)
        if (old != null && MintKey(host, old) in trust.trusted(walletId).first()) trust.setTrusted(walletId, MintKey(host, key), true)
        recertify(mint, presented)
        true
    }

    /**
     * Replaces the certificates of the notes on [mint] of every account of its wallet, signed with its old key, by the mint's current ones
     * under [key]: a note shared later carries a certificate its recipient can verify. A note whose certificate doesn't verify is left
     * without one; one the mint doesn't answer for (spent, or no answer) keeps its old one.
     */
    private suspend fun recertify(mint: Mint, key: PublicKey) {
        val held =
            store.accounts
                .first()
                .filter { it.account.walletId == mint.walletId }
                .flatMap { store.notes(it.account.id, NoteState.UNSPENT).first() }
                .filter { it.host == mint.host && it.kind == NoteKind.KeyPath }
        // Just accepted, so its key matches: no request.
        val checked = KeyCheckedMint.of(this, mint.copy(mintPubkey = key.toHex())) ?: return
        val updated = held.mapNotNull { note ->
            val q = ByteVector32(note.id)
            val info = runSuspendCatching { Pinning.lookup(this, checked, q) }.getOrNull() ?: return@mapNotNull null
            val certificate = info.certificate?.takeIf { certifies(it, mint.host, q, key) && it.amountMsat == info.maxWithdrawableMsat }
            note.copy(certificate = certificate?.encode(), updatedAtMillis = now())
        }
        if (updated.isNotEmpty()) store.upsertNotes(updated)
    }

    /** What the mint at [host] is, as asked now: for the user to look at before adding it. Writes nothing, pins nothing. */
    suspend fun previewMint(host: String): MintPreview = offMain { mintInspector.preview(host) }

    /**
     * Connects to a mint the user names (pinning its key; with [expectedKey], only that one, as [previewMint] showed it), so it can be
     * trusted before any note from it arrives, and finds what every account of the active wallet already holds there, as a restore does;
     * accounts the phone didn't have are created, and looked for on the wallet's other mints too, with the accounts after them
     * ([Restore.scanMints]). [onProgress] follows the scan of this mint, and says when any of them asks it to wait. A wallet created on
     * this phone and still in its setup has nothing there yet, so its scan counts as done. A scan that stops is [ConnectResult.Failed]: the
     * mint stays with what was found and says its scan isn't finished ([unscannedMints]), until [scan] gets through. Runs to its end if the
     * screen that asked is left.
     */
    suspend fun addMint(host: String, expectedKey: String? = null, onProgress: (ScanProgress) -> Unit = {}): ConnectResult =
        withContext(NonCancellable) {
            locked {
                val id = store.currentAccountId() ?: return@locked ConnectResult.Failed(OnboardResult.MintInvalid(MintRefusal.NoAccount))
                val walletId = walletOf(id)
                val connected = onboarding.connectMint(walletId, host, expectedKey)
                if (connected !is ConnectResult.Connected) return@locked connected
                val h = connected.mint.host
                onboarding.homeIfNone(walletId, h)
                val created = store.wallet(walletId)?.setupStep != null && !seeds.backupVerified(walletId).first()
                if (created) {
                    restorer.markScanned(walletId, h)
                    return@locked connected
                }
                // The other mints are looked at again for the accounts found here; how that goes shows on each of them, not here.
                // But for one that asks to wait: the user is waiting here.
                var shown = ScanProgress(emptyList())
                val failed =
                    restorer
                        .scanMints(
                            walletId,
                            listOf(h),
                            ScanReport(settings) { host, progress ->
                                if (host == h) shown = progress
                                onProgress(shown.copy(mintAskedToWait = progress.mintAskedToWait))
                            },
                        )[h]
                if (failed == null) connected else ConnectResult.Failed(failed)
            }
        }

    /**
     * The active wallet's mints whose keys weren't looked through to the end ([Mint.scan]): one a scan stopped at, or one the wallet met
     * without a scan (a note claimed from it, money moved there). The wallet may hold more there than it shows, until [scan] is through.
     */
    val unscannedMints: Flow<List<Mint>> =
        ofActiveWallet(emptyList(), store::mints).map { mints -> mints.filter { it.scan != MintScan.Finished } }.distinctUntilChanged()

    /**
     * Looks through the active wallet's keys at each of its mints, as a restore does: every account from its first key, and further
     * accounts until one was never used, on any of them ([Restore.scanMints]). Only lookups are sent, so it can be repeated at any time;
     * what it finds is added. [onProgress] follows it mint by mint. A mint that doesn't answer is passed over and named in the result; the
     * others are still scanned. Runs to its end if the screen that asked is left.
     */
    suspend fun scan(onProgress: (host: String, ScanProgress) -> Unit = { _, _ -> }): ScanResult =
        withContext(NonCancellable) {
            locked {
                val walletId = walletOf(activeId())
                val held = suspend {
                    siblings(activeId()).sumOf { a ->
                        store.notes(a.id, setOf(NoteState.Outstanding)).first().sumOf { it.amountMsat }
                    }
                }
                val before = held()
                // Those never finished first: they are what the user is waiting for.
                val mints = store.mints(walletId).first().sortedBy { it.scan == MintScan.Finished }
                val report = ScanReport(settings, onProgress)
                val failed = restorer.scanMints(walletId, mints.map { it.host }, report)
                val found = held() - before
                // Then the notes it holds, which another phone with the phrase may have spent: the balance is right afterwards. A note in
                // use is told without the mint's key, so the key is compared first: a mint whose key doesn't match changes nothing held.
                val unchecked =
                    mints
                        .filter { it.host !in failed }
                        .filterNot { mint ->
                            val host = mint.host
                            val pinned = mint.mintPubkey
                            pinned != null &&
                                compareMintKey(walletId, host, pinned) == false &&
                                restorer.recheckHeld(walletId, host, report.run) { checked, total ->
                                    report.report(host, ScanProgress(report.last(host).accounts, checked, total))
                                }
                        }
                        .map { it.host }
                ScanResult(foundMsat = found, stoppedAt = mints.map { it.host }.filter { it in failed || it in unchecked })
            }
        }

    /** What the active wallet's accounts hold at [host], by account, those holding something only: what adding it found. */
    suspend fun heldAt(host: String): List<Pair<Account, Long>> {
        val h = Onboarding.normalizeHost(host) ?: return emptyList()
        return siblings(activeId())
            .sortedBy { it.index }
            .mapNotNull { account ->
                store
                    .notes(account.id, setOf(NoteState.Outstanding))
                    .first()
                    .filter { it.host == h }
                    .sumOf { it.amountMsat }
                    .takeIf { it > 0 }
                    ?.let { account to it }
            }
    }

    /** Whether [mint] (this host with this key) is trusted in the wallet [walletId]. */
    internal suspend fun isTrusted(walletId: String, mint: MintKey): Boolean {
        val homes = store.accountsOf(walletId).mapNotNull { it.homeHost }.toSet()
        val default = trustDefault(mint, store.mint(walletId, mint.host)?.mintPubkey, homes)
        return isTrusted(mint, default, trust.trusted(walletId).first(), trust.untrusted(walletId).first())
    }

    /**
     * A home mint of the wallet's accounts ([homes]) is trusted by default with the key it [pinned] for it; a brand's mint only with the
     * key it ships.
     */
    private fun trustDefault(mint: MintKey, pinned: String?, homes: Set<String>): TrustDefault? =
        when {
            mint.host in homes && pinned == mint.pubkey -> TrustDefault.Home
            mint in brandTrusted -> TrustDefault.Brand
            else -> null
        }

    /** Hands out the active account's note [id] whole, as a link (see [NoteSender.share]). */
    suspend fun shareNote(id: String): ShareNoteResult = locked { sender.share(id) }

    /** Asks the mint about the active account's outstanding note [id] and follows its answer (see [NoteCheck]). */
    suspend fun recheckNote(id: String): NoteCheck = locked { recheck(id) }

    /**
     * Refreshes (as on Home), then asks the mints about every outstanding note of the active account. A mint that doesn't answer is skipped
     * for the rest of the run. As [WalletTask.Updating] throughout, so the work never seems done between the two.
     *
     * The active account's notes handed out as links are told apart, whether the refresh or the asking changed them: those their mint no
     * longer knows ([NotesCheck.handedOutUnknown]), those it knows again ([NotesCheck.handedOutAgain]), and those the user asked to take
     * back that were ([NotesCheck.takenBack]) or that the mint refused ([NotesCheck.takeBackRefused]); none of them in [NotesCheck.checked]
     * or [NotesCheck.unknown].
     */
    suspend fun recheckNotes(): NotesCheck = locked {
        working(WalletTask.Updating) {
            val accountId = activeId()
            val handedOutBefore = store.notes(accountId, NoteState.UNSPENT).first().filter { it.isHandedOut() }
            val takenBackBefore = takenBack(accountId)
            refreshUnderLock()
            var checked = 0
            var gone = 0
            var unknown = 0
            var takeBackRefused = 0
            val unreachable = mutableListOf<String>()
            val notes =
                store.notes(activeId(), setOf(NoteState.Outstanding, NoteState.Unknown)).first().filter {
                    it.isRecheckable() || it.isUnknown()
                }
            if (notes.isNotEmpty())
                working(WalletTask.CheckingNotes(0, notes.size)) {
                    for ((i, note) in notes.withIndex()) {
                        _task.value = WalletTask.CheckingNotes(i, notes.size)
                        if (note.host in unreachable) continue
                        when (recheck(note.id)) {
                            is NoteCheck.Ok -> checked++
                            NoteCheck.Spent ->
                                // One handed out as a link was claimed by its recipient: it was out of the balance already.
                                if (note.handedOut == null) {
                                    checked++
                                    gone++
                                }
                            // One set aside before is as it was: nothing to tell.
                            NoteCheck.Unknown ->
                                if (!note.isUnknown()) {
                                    checked++
                                    unknown++
                                }
                            is NoteCheck.TakeBackRefused -> takeBackRefused++
                            NoteCheck.Unreachable,
                            is NoteCheck.KeyChanged -> unreachable += note.host
                            // Told by how the notes handed out changed, below, the refresh's changes among them.
                            NoteCheck.HandedOutAgain,
                            is NoteCheck.TakenBack,
                            // Only outstanding notes are checked here; the refresh above settled the confirming ones.
                            NoteCheck.NotFound,
                            NoteCheck.Landed,
                            NoteCheck.NotLanded -> Unit
                        }
                    }
                }
            val now = store.notes(accountId, NoteState.UNSPENT).first().associateBy { it.id }
            NotesCheck(
                checked,
                gone,
                unreachable,
                unknown,
                handedOutAgain = handedOutBefore.count { it.state == NoteState.Unknown && now[it.id]?.state?.isShared == true },
                handedOutUnknown = handedOutBefore.count { it.state.isShared && now[it.id]?.state == NoteState.Unknown },
                takenBack = takenBack(accountId).let { after -> handedOutBefore.count { it.id in after && it.id !in takenBackBefore } },
                takeBackRefused = takeBackRefused,
            )
        }
    }

    private suspend fun recheck(id: String): NoteCheck {
        val note =
            store.note(id)?.takeIf { it.accountId == activeId() && (it.isRecheckable() || it.isUnknown() || it.isConfirming()) }
                ?: return NoteCheck.NotFound
        if (mintOf(note.accountId, note.host) == null) return NoteCheck.Unreachable
        // A recheck only asks: whatever failure a developer armed, it goes unanswered.
        if (SimulatedFailure.takeAny()) return NoteCheck.Unreachable
        // A note in use is told without the mint's key, and so is the outcome of a change: a mint whose key doesn't match isn't asked.
        if (!keyMatches(walletOf(note.accountId), note.host)) return NoteCheck.KeyChanged(note.host)
        if (note.isConfirming()) return settle(note)
        val probe =
            try {
                inspector.recheck(KeySet.of(note).key(note.accountId, note.host, note.indexInSet))
            } catch (e: MintKeyChangedException) {
                return NoteCheck.KeyChanged(note.host)
            }
        return when (probe) {
            is KeyProbe.Outstanding -> if (note.handedOut == null) NoteCheck.Ok(probe.amountMsat, probe.certified) else knownAgain(note)
            is KeyProbe.Spent -> NoteCheck.Spent
            is KeyProbe.Unused -> NoteCheck.Unknown
            is KeyProbe.Refused,
            is KeyProbe.Failed -> NoteCheck.Unreachable
        }
    }

    /** The notes of [accountId] handed out as links that were taken back: their History rows say so ([ActivityStatus.Cancelled]). */
    private suspend fun takenBack(accountId: String): Set<String> =
        store.activities(accountId, ActivityStatus.Cancelled).mapNotNull { it.sentNoteId }.toSet()

    /**
     * [note], handed out as a link, is known to its mint again: it waits to be claimed again ([NoteCheck.HandedOutAgain]), or, if the user
     * asked to take it back, is taken back now ([NoteCheck.TakenBack], back in the balance), unless the mint refuses
     * ([NoteCheck.TakeBackRefused]: the wish stays).
     */
    private suspend fun knownAgain(note: Note): NoteCheck =
        when (val taken = sender.takeBackIfAsked(note.id)) {
            null -> NoteCheck.HandedOutAgain
            is ReclaimResult.Reclaimed -> NoteCheck.TakenBack(taken.amountMsat)
            ReclaimResult.AlreadySpent -> NoteCheck.Spent
            ReclaimResult.WhenKnown -> NoteCheck.Unknown
            // Sent, its answer lost: settled on a refresh.
            ReclaimResult.Pending -> NoteCheck.Unreachable
            is ReclaimResult.Failed ->
                when (taken.problem) {
                    PayProblem.KeyChanged -> NoteCheck.KeyChanged(note.host)
                    PayProblem.Unreachable -> NoteCheck.Unreachable
                    // The wish stays: tried again on the next refresh while the mint knows it.
                    PayProblem.NotRecognized,
                    PayProblem.WithdrawLink,
                    PayProblem.NoAmount,
                    PayProblem.Expired,
                    PayProblem.MintNotAnswering,
                    PayProblem.PayeeRefused,
                    PayProblem.InvoiceMismatch,
                    PayProblem.OwnAddress,
                    PayProblem.NoFunds,
                    PayProblem.TooMuch,
                    PayProblem.NotExact,
                    PayProblem.NotWholeSats,
                    PayProblem.BelowMinimum,
                    PayProblem.AboveMaximum,
                    PayProblem.Refused,
                    PayProblem.OwnMintInvoice,
                    PayProblem.InvoiceUsed,
                    PayProblem.PaymentFailed -> NoteCheck.TakeBackRefused(taken.mintMessage)
                }
        }

    /**
     * Asks the mints again, now, about the active account's notes they said they don't know ([NoteState.Unknown]), but not the archived
     * ones, which only the archive asks about; one they know again is back in the balance. [NotesCheck.checked] counts those,
     * [NotesCheck.unknown] those still unknown (not those handed out as links). One handed out as a link that they know again waits to be
     * claimed again, out of the balance ([NotesCheck.handedOutAgain]), or is taken back into it if the user asked to
     * ([NotesCheck.takenBack], not in [NotesCheck.checked]), unless the mint refuses ([NotesCheck.takeBackRefused]).
     */
    suspend fun recheckUnknownNotes(): NotesCheck = locked {
        val notes = store.notes(activeId(), setOf(NoteState.Unknown)).first().filter { it.isUnknown() && !it.isArchived }
        if (notes.isEmpty()) return@locked NotesCheck(0, 0, emptyList())
        working(WalletTask.CheckingNotes(0, notes.size)) {
                var back = 0
                var still = 0
                var handedOut = 0
                var takenBack = 0
                var takeBackRefused = 0
                val unreachable = mutableListOf<String>()
                for ((i, note) in notes.withIndex()) {
                    _task.value = WalletTask.CheckingNotes(i, notes.size)
                    if (note.host in unreachable) continue
                    unknownCheckedAt[note.id] = now()
                    when (recheck(note.id)) {
                        is NoteCheck.Ok -> back++
                        NoteCheck.Unknown -> {
                            // Home asks this, whose warning counts only notes that were in the balance.
                            if (note.handedOut == null) still++
                            unknownAnsweredAt.update { it + (note.id to now()) }
                        }
                        NoteCheck.HandedOutAgain -> handedOut++
                        is NoteCheck.TakenBack -> takenBack++
                        is NoteCheck.TakeBackRefused -> takeBackRefused++
                        NoteCheck.Unreachable,
                        is NoteCheck.KeyChanged -> unreachable += note.host
                        NoteCheck.Spent,
                        NoteCheck.NotFound,
                        NoteCheck.Landed,
                        NoteCheck.NotLanded -> Unit
                    }
                }
                NotesCheck(
                    back,
                    0,
                    unreachable,
                    still,
                    handedOutAgain = handedOut,
                    takenBack = takenBack,
                    takeBackRefused = takeBackRefused,
                )
            }
            .also { if (it.checked > 0 || it.takenBack > 0) applyPolicies(activeId()) }
    }

    /**
     * Archives the active account's notes [ids] that their mint doesn't know ([NoteState.Unknown]): Home no longer warns of them, and only
     * the archive shows them. They stay out of the balance and are still asked about on refresh; one the mint knows again is back in the
     * balance, out of the archive. Returns how many were archived.
     */
    suspend fun archiveUnknownNotes(ids: Set<String>): Int = locked {
        val now = now()
        // When it was set aside (updatedAtMillis) stays: it times the asking.
        val archived =
            store
                .notes(activeId(), setOf(NoteState.Unknown))
                .first()
                .filter { it.id in ids && it.isUnknown() && !it.isArchived }
                .map { it.copy(archivedAtMillis = now) }
        store.upsertNotes(archived)
        archived.size
    }

    /**
     * Forgets an archived note of the active account for good ([Note.isArchived]): it no longer holds its mint, which can be removed then.
     * Its key comes from the recovery phrase, so if the mint ever knows it again, a scan finds it. One handed out as a link is gone from
     * the wallet for good without anyone knowing whether it was claimed: its History row is unverified ([ActivityStatus.Unverified]). False
     * if it isn't archived.
     */
    suspend fun removeArchivedNote(id: String): Boolean = locked {
        val note = store.note(id)?.takeIf { it.accountId == activeId() && it.isArchived } ?: return@locked false
        if (note.handedOut != null) sentNoteEnds(note, ActivityStatus.Unverified)
        store.deleteNote(note.id)
        unknownCheckedAt.remove(note.id)
        unknownAnsweredAt.update { it - note.id }
        true
    }

    /**
     * Settles the change [note] went into whose answer never came (see [NoteState.Ambiguous]), now rather than on the next refresh: the
     * mint is asked whether it landed.
     */
    private suspend fun settle(note: Note): NoteCheck {
        val entry =
            store.journal(setOf(JournalStatus.Prepared, JournalStatus.Unknown)).firstOrNull { note.id in it.inputIds }
                ?: return NoteCheck.NotFound
        return when (Reconciler(this).reconcile(entry)) {
            JournalStatus.Confirmed -> NoteCheck.Landed
            JournalStatus.Rejected -> NoteCheck.NotLanded
            JournalStatus.Prepared,
            JournalStatus.Unknown -> NoteCheck.Unreachable
        }
    }

    /** Renews the active account's note [id]: rotated onto a fresh wallet key, so any copy of the old one is worthless. */
    suspend fun rotateNote(id: String): RotateResult = locked {
        val note =
            store.note(id)?.takeIf { it.accountId == activeId() && it.isRecheckable() }
                ?: return@locked RotateResult.NotRotatable("no outstanding note $id")
        rotator.rotate(note.accountId, note.host, KeySet.of(note), note.indexInSet)
    }

    /**
     * Checks whether sent note [id] has been spent (on top of the check every refresh does). One its mint didn't know is asked about again:
     * known again, it waits to be claimed again, or is taken back if the user asked to.
     */
    suspend fun checkSharedNote(id: String): SharedNote? = locked {
        val accountId = activeId()
        val before = sender.sharedNote(id)?.state
        sender.askAgain(id)
        sender.reconcile(accountId)
        // Taken back just now, as the user asked: back in the balance.
        sender.sharedNote(id).also { if (it?.state == SharedNoteState.Reclaimed && before != it.state) applyPolicies(accountId) }
    }

    /** Merges the active account's notes [ids] (on one mint) into one. */
    suspend fun combineNotes(ids: Collection<String>): NoteActionResult = locked { noteManager.combine(ids) }

    /** The amounts note [id] can be split into, or null if it is too small to split. */
    suspend fun splitLimits(id: String): SplitLimits? = offMain { noteManager.splitLimits(id) }

    /** Splits note [id] into one worth [amountMsat] and the change (minus the mint's split fee). */
    suspend fun splitNote(id: String, amountMsat: Long): NoteActionResult = locked { noteManager.split(id, amountMsat) }

    /** What moving notes [ids] to the mint at [toHost] would send and deliver. */
    suspend fun quoteMintMove(ids: Collection<String>, toHost: String): MintMoveQuote = offMain { noteManager.quoteMove(ids, toHost) }

    /** Moves notes [ids] to the mint at [toHost]: melted here, minted there to a key of this account. */
    suspend fun moveToMint(ids: Collection<String>, toHost: String): MintMoveResult = locked { noteManager.move(ids, toHost) }

    /**
     * Settles unknown outcomes, then checks the address of every account of the active wallet and scans for new notes. As
     * [WalletTask.Updating], unless no mint has anything to tell (no address, nothing open, no handed-out note). Another wallet is left
     * alone: it catches up once it is active.
     *
     * The mints are asked at once, one lane per mint domain: a lane compares its mints' signing keys, then goes through the accounts that
     * use them in turn. A lookup for an unused key, the answer to most of them, carries no key, so the key is compared before any lookup:
     * once per app session, and on each refresh for a mint whose key doesn't match, which gets none of the wallet's keys. A mint that
     * doesn't answer ends its own lane alone, and a lane that fails lets the others finish before the refresh does.
     */
    suspend fun refresh(): RefreshResult = locked { refreshUnderLock() }

    private suspend fun refreshUnderLock(): RefreshResult =
        if (asksMints()) working(WalletTask.Updating) { refreshLocked() } else refreshLocked()

    private suspend fun asksMints(): Boolean {
        val ids = walletAccountIds()
        return store.journal(UNSETTLED).any { it.accountId in ids } ||
            store.receivedNotes(ReceivedState.PENDING).any { it.accountId in ids } ||
            ids.any { id ->
                store.addresses(id).first().isNotEmpty() || store.notes(id, NoteState.SHARED + NoteState.Unknown).first().isNotEmpty()
            }
    }

    private suspend fun refreshLocked(): RefreshResult {
        val start = now()
        val ids = walletAccountIds()
        reconciler.reconcileAll(ids)
        rotator.renewAfterFailedPayments(ids)
        received.retryAll(ids)
        val active = store.currentAccountId()
        // Oldest first, as walletAccountIds lists them.
        val accounts = ids.toList()
        // In turn, before the lanes: these rewrite account and address rows.
        for (id in accounts) {
            unknownNotes.recheckDue(id)
            // First: a held address that was paid may be the account's primary one now.
            store.addresses(id).first().filter { it.feeInvoice != null }.forEach { onboarding.settleHeld(id, it) }
        }
        val asks = accounts.map { id ->
            val addresses = store.addresses(id).first().filter { it.feeInvoice == null }
            // Every address is paid at its own mint (same recovery phrase, that mint's own keys), and a restored account's at the home
            // mint, or a mint it added, before the phone knows their names.
            MintAsks(id, (addresses.map { it.host } + listOfNotNull(homeOf(id)) + hostsPaidAt(id)).distinct())
        }
        val pinged = active?.let { mintsToAsk(it) }.orEmpty()
        // Doesn't wait for a mint that answers `rate limited`: the next refresh asks again.
        val run = LookupRun(settings)
        // One lane per mint domain, all at once: mints on one domain share their keys and counters.
        val lanes = (asks.flatMap { it.hosts } + pinged).distinct().groupBy(::spendDomain).values
        val result = supervisorScope {
            val asked = lanes.map { hosts -> async { lane(walletOf(ids.first()), hosts, asks, active, pinged, run, start) } }
            // What one lane found is kept even when another fails; the failure is the refresh's once all are through.
            asked.joinAll()
            asked.map { it.await() }
        }
            .fold(RefreshResult(0, 0), RefreshResult::plus)
        for (id in accounts) {
            sender.reconcile(id)
            // Note policies move money: only ever the active account's.
            if (id == active) applyPolicies(id)
        }
        return result
    }

    /** What a refresh asks for [accountId]: payments looked for on each of [hosts]. Its addresses aren't checked ([checkShownAddress]). */
    private class MintAsks(val accountId: String, val hosts: List<String>)

    /**
     * One mint domain's part of a refresh, beside the others: its mints' signing keys compared first (once per app session), then each
     * account in turn, then the [pinged] mints nothing heard from since [since] asked whether they are there. A mint whose key doesn't
     * match gets none of the accounts' keys, and is named ([RefreshResult.keyChanged]). A mint that doesn't answer ends only this lane.
     */
    private suspend fun lane(
        walletId: String,
        hosts: List<String>,
        asks: List<MintAsks>,
        active: String?,
        pinged: List<String>,
        run: LookupRun,
        since: Long,
    ): RefreshResult {
        // Without a network known to reach the internet, no answer would say anything: asking would only wait. A mint whose key didn't
        // match is asked on each refresh, as it gets nothing else: once its key matches again, it is used again.
        val before = trust.changedKeys(walletId).first()
        hosts
            .filter { silenceCounts(it) && ((walletId to it) !in keysCompared.value || it in before) }
            .forEach { askMint(walletId, it, compare = true) }
        var result = RefreshResult(0, 0)
        for (ask in asks) {
            // Read for each account: a note found with another key ends that mint's part of the refresh for the accounts after it too.
            val changed = trust.changedKeys(walletId).first()
            for (host in ask.hosts.filter { it in hosts }) {
                val scanned = if (host in changed) RefreshResult(0, 0, setOf(host)) else scanner.scanAll(ask.accountId, host, run)
                result += if (ask.accountId == active) scanned else scanned.keyChangedOnly()
            }
        }
        pinged
            .filter { silenceCounts(it) && it in hosts && (mintAnswers.value[it]?.atMillis ?: -1) < since }
            .forEach { askMint(walletId, it, compare = false) }
        return result
    }

    /** The mints [accountId] holds money on, and its home mint: a refresh asks each whether it is there ([mintsNotAnswering]). */
    private suspend fun mintsToAsk(accountId: String): List<String> {
        val held = store.notes(accountId, setOf(NoteState.Outstanding)).first().map { it.host }
        return (listOfNotNull(homeOf(accountId)) + held).distinct()
    }

    /**
     * Asks [host] whether it is there, so the wallet knows of one that doesn't answer before the user finds out by paying
     * ([mintsNotAnswering]). The answer carries the mint's signing key: with [compare], compared with the one [walletId] pinned
     * ([mintsWithChangedKey]).
     */
    private suspend fun askMint(walletId: String, host: String, compare: Boolean) {
        val pinned = store.mint(walletId, host)?.mintPubkey?.takeIf { compare }
        val answered =
            try {
                val presented = client.mintKey(host).mintPubkey
                pinned?.let { sawKey(walletId, host, presented?.toHex() != it) }
                true
            } catch (e: IOException) {
                false
            } catch (e: ProtocolViolation) {
                // A server that answers, but not as a mint: one behind a proxy that is down answers like that.
                false
            }
        heardFrom(host, answered)
    }

    /** The mints where [accountId] has handed out shares or holds a note paid to an address, whether or not it knows the address. */
    private suspend fun hostsPaidAt(id: String): Set<String> =
        store.noteHosts(id, KeySet.Share.PURPOSE) +
            store
                .mints(walletOf(id))
                .first()
                .map { it.host }
                .filter { (store.keyIndexOrNull(id, spendDomain(it), KeyCounter.Shares) ?: 0) > 0 }

    /**
     * An invoice for [amountMsat] that mints a note to the active account once paid (see [InvoiceReceiver]): on [on], one of its mints,
     * else on its home mint. The way to receive without a Lightning address. Follow it with [invoiceStatus].
     */
    suspend fun requestInvoice(amountMsat: Long, on: String? = null): InvoiceRequest = locked { invoices.request(amountMsat, on) }

    /** Looks up whether invoice [id] was paid; a paid one's note is in the wallet afterwards. */
    suspend fun invoiceStatus(id: String): InvoiceStatus = locked {
        invoices.status(id).also { if (it is InvoiceStatus.Paid) applyPolicies(activeId()) }
    }

    /**
     * Looks for payments to [address], one of the active account's: only its share is looked up, at its own mint, from where the last look
     * stopped (see [AddressScanner]). What Receive asks while it shows the address; [refresh] does the rest. Nothing is asked of a mint
     * whose signing key doesn't match ([RefreshResult.keyChanged]).
     */
    suspend fun lookForPayments(address: String): RefreshResult = locked {
        val id = activeId()
        val registered = store.addresses(id).first().firstOrNull { it.address == address && it.feeInvoice == null }
        val host = registered?.host ?: return@locked RefreshResult(0, 0)
        val result = scanner.scan(id, host, KeySet.Share(registered.share), LookupRun(settings))
        // As with a paid invoice: the note strategies see the money at once.
        if (result.receivedMsat > 0) applyPolicies(id)
        result
    }

    suspend fun previewClaim(input: String): ClaimPreview = offMain { claimer.preview(input, activeId()) }

    /** Claims the note now. It is kept first, so if it can't be claimed now ([ClaimResult.Kept]), a refresh claims it later. */
    suspend fun claim(preview: ClaimPreview.Ready): ClaimResult = locked {
        val id = activeId()
        claimer.claim(preview, id).also { applyPolicies(id) }
    }

    /** Keeps a note that can't be claimed now (offline, or locked); a refresh claims it once it can be. */
    suspend fun keepClaim(preview: ClaimPreview.Keepable): ClaimResult.Kept = locked { claimer.keep(preview, activeId()) }

    /**
     * Receives a link over Lightning into the preview's target mint (see [ClaimPreview.Melt]): the link's service pays an invoice of that
     * mint. A note link is kept meanwhile, and settled with the invoice if it isn't paid at once ([ClaimResult.Pending]).
     */
    suspend fun melt(preview: ClaimPreview.Melt): ClaimResult = locked {
        val id = activeId()
        claimer.melt(preview, id).also { applyPolicies(id) }
    }

    /** Asks a link's service, with the link itself, what it pays: the user agreed to show it the link ([UnclaimedReason.NotANote]). */
    suspend fun askLink(preview: ClaimPreview.Melt): ClaimPreview = offMain { claimer.ask(preview, activeId()) }

    /** [preview], received into [host], one of the account's mints, instead (for an account without a home mint). */
    suspend fun meltInto(preview: ClaimPreview.Melt, host: String): ClaimPreview = offMain { claimer.into(preview, host, activeId()) }

    /** Keeps a note link to be received over Lightning later: the account has no mint to receive it into yet. */
    suspend fun keepForLightning(preview: ClaimPreview.Melt): ClaimResult = locked { claimer.keepForLightning(preview, activeId()) }

    /** The link of a received note not claimed yet, to open it in Claim again (one that can only be received over Lightning). */
    @RevealsNoteSecret
    suspend fun receivedNoteLink(id: String): String? {
        val note = store.receivedNote(id)?.takeIf { it.accountId == activeId() } ?: return null
        val spend = note.k1?.let(Spend::parse) ?: return null
        return NoteLink(note.withdrawUrl, spend, note.declaredMsat, note.certificate).encode()
    }

    /**
     * Forgets a received note for good: one spent by someone else, or an archived one (its spend goes with it; the recovery phrase can't
     * bring it back).
     */
    suspend fun removeReceivedNote(id: String) = locked { received.remove(id) }

    /** Puts a kept received note aside: no longer tried until [retryReceivedNote]. */
    suspend fun archiveReceivedNote(id: String) = locked { received.archive(id) }

    /** Takes an archived received note out of the archive and claims it now (kept again if it can't be); null if it isn't archived. */
    suspend fun retryReceivedNote(id: String): ClaimResult? = locked {
        val account = activeId()
        received.retry(id).also { if (it != null) applyPolicies(account) }
    }

    internal fun syncWhenOnline() = onWaitingForNetwork()

    /**
     * Moves [amountMsat] (or everything, if null) from the active account to [toAccountId]. To an account of another wallet, the mints the
     * money is at are added to that wallet's list ([moveAddsMints]). A mint that can't take part keeps its notes here: the result says
     * which.
     */
    suspend fun moveFunds(toAccountId: String, amountMsat: Long?): MoveResult = locked {
        val id = activeId()
        // The other account's policies run once it is active: note policies move only the active account's money.
        mover.move(id, toAccountId, amountMsat).also { applyPolicies(id) }
    }

    /**
     * What [moveFunds] would do, asked of the mints the money is at without changing anything: what would move, and what would stay with
     * the active account because its mint doesn't answer or its signing key isn't the one known. For the user to decide on a move that
     * can't be whole before any of it is made.
     */
    suspend fun checkMoveFunds(toAccountId: String, amountMsat: Long?): MoveCheck = offMain {
        mover.check(activeId(), toAccountId, amountMsat)
    }

    /**
     * The mints [moveFunds] would add to the list of [toAccountId]'s wallet: those the money is at that the wallet doesn't have yet. None
     * for an account of the active wallet.
     */
    suspend fun moveAddsMints(toAccountId: String, amountMsat: Long?): List<String> = offMain {
        mover.mintsToAdd(activeId(), toAccountId, amountMsat)
    }

    /**
     * Deletes the active wallet from this device: its recovery phrase and every account of it, with their notes, journals and settings.
     * Their funds stay at the mint and can only be recovered with the phrase. Another account becomes active if there is one. Returns true
     * if one did.
     */
    suspend fun deleteActiveAccount(): Boolean = locked { deleteActive(prefer = null, wholeWallet = true) }

    private suspend fun deleteActive(prefer: String?, wholeWallet: Boolean): Boolean {
        val active = activeId()
        val walletId = walletOf(active)
        for (id in if (wholeWallet) siblings(active).map { it.id } else listOf(active)) {
            store.deleteAccount(id)
            policies.clear(id)
            _lastPolicyRun.update { it - id }
            keySets.keys.removeAll { it.first == id }
            addressStatuses.update { statuses -> statuses.filterKeys { it.first != id } }
            addressChecks.forgetAccount(id)
            failedProbes.update { probes -> probes.filterKeys { it.accountId != id } }
        }
        if (wholeWallet) {
            seeds.clear(walletId)
            trust.forgetWallet(walletId)
        }
        val remaining = store.accounts.first().map { it.account.id }
        val next = prefer?.takeIf { it in remaining } ?: remaining.firstOrNull()
        store.setActiveAccount(next)
        return next != null
    }

    // ---- Developer tools over the active account's derived keys

    suspend fun keyHosts(): List<String> = inspector.hosts(activeId())

    /** The active account's index of [set] on [host]: the next key it hands out, or where the next scan starts. */
    suspend fun keyIndex(host: String, set: KeySet): Long = store.indexOf(activeId(), host, set)

    /** The active account's indexes on [host]: each counter or scan start that is set, by the keys it counts. */
    suspend fun keyIndexes(host: String): Map<KeySet, Long> = store.indexesFlow(activeId(), host).first()

    /**
     * The active account's shares on [host]'s domain, in order: every one handed out, with the address on it at [host] if the phone knows
     * it.
     */
    suspend fun addressShares(host: String): List<AddressShare> {
        val id = activeId()
        val addresses = store.addresses(id).first().filter { it.host == host }.associateBy { it.share }
        val handedOut = store.keyIndexOrNull(id, spendDomain(host), KeyCounter.Shares) ?: 0
        return ((0 until handedOut) + addresses.keys).distinct().sorted().map { AddressShare(it, addresses[it]?.address) }
    }

    /** Keys 0 until index + [gap] of [set] on [host]. */
    suspend fun derivedKeys(host: String, set: KeySet, gap: Int = settings.scanStopAfterUnusedKeys): List<DerivedKey> =
        activeId().let { id -> inspector.keys(id, host, set, gap, store.keyChecks(id, host, set), failedProbes.value) }

    /** Looks up keys index until index + [gap], importing notes and moving the index past any used key found. */
    suspend fun scanKeysAhead(host: String, set: KeySet, gap: Int = settings.scanStopAfterUnusedKeys): KeyScanResult = locked {
        inspector.scanAhead(activeId(), host, set, gap)
    }

    /** Looks one key up; null if [host]'s signing key doesn't match, and nothing is asked. */
    suspend fun recheckKey(host: String, set: KeySet, index: Long): KeyProbe? = locked {
        try {
            inspector.recheck(set.key(activeId(), host, index))
        } catch (e: MintKeyChangedException) {
            null
        }
    }

    /** Finds the right index for [set] on [host] (lookups past the highest used key, gap limit 20) and sets it. */
    suspend fun findKeyIndex(host: String, set: KeySet, gap: Int = settings.scanStopAfterUnusedKeys): DiscoveryResult = locked {
        discovery.discover(activeId(), host, set, gap)
    }

    /** Sets an index by hand; refused below the highest key the wallet knows is used (+1). */
    suspend fun setKeyIndex(host: String, set: KeySet, index: Long): SetIndexResult = locked {
        val id = activeId()
        val floor = discovery.highestKnownUsed(id, host, set) + 1
        if (index < floor) return@locked SetIndexResult.BelowFloor(floor)
        store.setIndexOf(id, host, set, index)
        SetIndexResult.Applied(index)
    }

    /** Looks up keys 0 until index + [gap] of [set] on [host] and syncs the wallet with the answers. */
    suspend fun recheckAllKeys(host: String, set: KeySet, gap: Int = settings.scanStopAfterUnusedKeys): KeyScanResult = locked {
        inspector.recheckAll(activeId(), host, set, gap)
    }

    suspend fun keyIndexHealth(host: String, set: KeySet): IndexHealth {
        val id = activeId()
        val next = store.indexOf(id, host, set)
        return IndexHealth(next, discovery.highestKnownUsed(id, host, set), indexVerifiedAt.value[Triple(id, host, set)])
    }

    internal fun markIndexVerified(accountId: String, host: String, set: KeySet) = indexVerifiedAt.update {
        it + (Triple(accountId, host, set) to now())
    }

    /** The active account's indexes on [host], updated on every change (from any screen or background refresh). */
    fun keyIndexesFlow(host: String): Flow<Map<KeySet, Long>> =
        ofActive(emptyMap()) { id -> store.indexesFlow(id, host) }.distinctUntilChanged()

    /**
     * Emits whenever anything the developer key page shows for [host] may have changed: the active account's notes, lookup results,
     * indexes, policy runs or verification times. Lets that page stay in sync without polling.
     */
    fun keyViewChanges(host: String): Flow<Unit> =
        merge(
            notes.map {},
            keyProbes(host).map {},
            failedProbes.map {},
            keyIndexesFlow(host).map {},
            lastPolicyRun.map {},
            indexVerifiedAt.map {},
        )

    /** Rotates the active account's note at ([host], [set], [index]) onto the next wallet key. */
    suspend fun rotateKey(host: String, set: KeySet, index: Long): RotateResult = locked {
        rotator.rotate(activeId(), host, set, index)
    }

    /** Rotates every outstanding note of [set] on [host] onto new wallet keys, one at a time. */
    suspend fun rotateAllKeys(host: String, set: KeySet): RotateAllResult = locked {
        rotator.rotateAll(activeId(), host, { it == set })
    }

    /** The wallet key index the next rotate would use; a preview, not a reservation. */
    suspend fun nextWalletIndex(host: String): Long = store.indexOf(activeId(), host, KeySet.Wallet)

    /** Saves a lookup's answer; a lookup without one is only remembered for this session. */
    internal suspend fun recordProbe(id: KeyId, probe: KeyProbe) {
        if (probe is KeyProbe.Failed) {
            failedProbes.update { it + (id to probe) }
        } else {
            store.putKeyCheck(id, probe)
            failedProbes.update { it - id }
        }
    }

    /** The active wallet's operations whose outcome isn't settled yet. */
    suspend fun unresolvedOperations(): Int {
        val ids = walletAccountIds()
        return store
            .journal(UNSETTLED)
            // An invoice waiting to be paid isn't stuck (see [requestInvoice]).
            .count { it.accountId in ids && !(it.type == OperationType.Mint && it.detail == null) }
    }

    /** The ids of the active wallet's accounts; none before there is an account. */
    private suspend fun walletAccountIds(): Set<String> =
        store.currentAccountId()?.let { active -> siblings(active).map { it.id }.toSet() }.orEmpty()

    /** Applies [accountId]'s note policies, collecting at its home mint among them, to its notes only; must be called under the lock. */
    private suspend fun applyPolicies(accountId: String) {
        val collect =
            collectDefaults
                .takeIf { it.active(policies.collect(accountId).first()) }
                ?.let { homeOf(accountId)?.let { home -> CollectPolicy(home, collectFeeCap(accountId).first()) } }
        val run = policyEngine.apply(accountId, strategies.resolve(policies.strategy(accountId).first()), collect)
        if (run.didSomething) _lastPolicyRun.update { it + (accountId to run) }
    }

    /** [ofAccount] of whichever account is active, following switches; [none] while there is no account. */
    private fun <T> ofActive(none: T, ofAccount: (String) -> Flow<T>): Flow<T> =
        store.activeAccountId.flatMapLatest { id -> id?.let(ofAccount) ?: flowOf(none) }.distinctUntilChanged()

    /** [ofWallet] of the active account's wallet, following switches; [none] while there is no account. */
    private fun <T> ofActiveWallet(none: T, ofWallet: (String) -> Flow<T>): Flow<T> =
        activeAccount
            .map { it?.account?.walletId }
            .distinctUntilChanged()
            .flatMapLatest { id -> id?.let(ofWallet) ?: flowOf(none) }
            .distinctUntilChanged()

    /** [ofAccount] of every account of the active wallet, joined, following switches and accounts being added and removed. */
    private fun <T> ofActiveWalletAccounts(ofAccount: (String) -> Flow<List<T>>): Flow<List<T>> =
        activeWalletAccounts
            .map { list -> list.map { it.account.id } }
            .distinctUntilChanged()
            .flatMapLatest { ids ->
                if (ids.isEmpty()) flowOf(emptyList()) else combine(ids.map(ofAccount)) { lists -> lists.flatMap { it.toList() } }
            }
            .distinctUntilChanged()

    /**
     * Runs [block] under the wallet's lock, off the caller's thread: an entry point that asks mints, works out keys or checks signatures is
     * safe to call from the main thread ([compute]).
     */
    private suspend fun <T> locked(block: suspend () -> T): T = withContext(compute) { lock.withLock { block() } }

    /**
     * Runs [block] off the caller's thread, like [locked] without the lock: for what only reads, or asks a mint without changing anything.
     */
    private suspend fun <T> offMain(block: suspend () -> T): T = withContext(compute) { block() }

    internal suspend fun activeId(): String = checkNotNull(store.currentAccountId()) { "no active account" }

    /**
     * The account's keys on [host]'s domain ([AccountKeys]), kept for the life of the process. The seed they come from is not: it can
     * derive the keys of every mint, so it is made again for each new domain and zeroed straight after. An account not saved yet is its own
     * wallet's first.
     */
    internal suspend fun keys(accountId: String, host: String): AccountKeys {
        keySets[accountId to spendDomain(host)]?.let {
            return it
        }
        val account = accountOf(accountId)
        val words = checkNotNull(seeds.load(account?.walletId ?: accountId)) { "account has no seed" }
        // PBKDF2 (2048 rounds) and BIP-32: off the caller's thread, which may be the main one.
        return withContext(compute) {
            val seed = RecoveryPhrase.seed(words)
            try {
                keySets.getOrPut(accountId to spendDomain(host)) {
                    AccountKeys(ServiceRoot.fromSeed(seed, host).account(account?.index ?: 0))
                }
            } finally {
                seed.fill(0)
            }
        }
    }

    /** The keys, or null if the account has no seed (so nothing can be ours). */
    internal suspend fun keysIfSeeded(accountId: String?, host: String): AccountKeys? {
        if (accountId == null) return null
        if (keySets[accountId to spendDomain(host)] == null && seeds.load(walletOf(accountId)) == null) return null
        return keys(accountId, host)
    }

    internal suspend fun accountOf(accountId: String): Account? = store.account(accountId)

    /** Drops the keys kept for [accountId] (see [keys]): the account is gone. */
    internal fun forgetKeys(accountId: String) {
        keySets.keys.removeAll { it.first == accountId }
    }

    /** [accountId]'s wallet's mint at [host]: what it fetched and the key it pinned. */
    internal suspend fun mintOf(accountId: String, host: String): Mint? = store.mint(walletOf(accountId), host)

    /** The wallet (recovery phrase) of [accountId]. An account not saved yet is its own wallet's first. */
    internal suspend fun walletOf(accountId: String): String = accountOf(accountId)?.walletId ?: accountId

    /** [accountId]'s home mint; null while it has none. */
    internal suspend fun homeOf(accountId: String): String? = accountOf(accountId)?.homeHost

    /**
     * Where [accountId]'s payments take notes from first: 0 for the mint at [host] if it comes first, else 1 (see
     * [payFromOtherMintsFirst]).
     */
    internal suspend fun payOrder(accountId: String): (host: String) -> Int {
        val home = homeOf(accountId)
        val homeLast = policies.payFromOtherMintsFirst(accountId).first()
        return { host -> if ((host == home) != homeLast) 0 else 1 }
    }

    /** The accounts sharing [accountId]'s wallet, it included. */
    internal suspend fun siblings(accountId: String): List<Account> {
        val walletId = walletOf(accountId)
        return store.accountsOf(walletId)
    }

    /** Sets [address]'s last check; an answer is saved with the time, null drops it (the address isn't the account's any more). */
    internal suspend fun setAddressStatus(accountId: String, address: String, status: AddressStatus?) {
        addressStatuses.update { if (status == null) it - (accountId to address) else it + ((accountId to address) to status) }
        when (status) {
            null -> addressChecks.forget(accountId, address)
            is AddressStatus.CheckFailed -> Unit
            AddressStatus.Available,
            is AddressStatus.Invalid,
            AddressStatus.Ours,
            AddressStatus.Taken,
            AddressStatus.Unconfirmed -> addressChecks.record(accountId, address, AddressCheckRecord(now(), status))
        }
    }

    /** Stores a fresh recovery phrase for the wallet [walletId]. */
    internal suspend fun createSeed(walletId: String) {
        val entropy = ByteArray(16).also(random::nextBytes)
        try {
            seeds.save(walletId, MnemonicCode.toMnemonics(entropy))
        } finally {
            entropy.fill(0)
        }
    }

    /** Drops [accountId]'s phrase. */
    internal suspend fun discardSeed(accountId: String) {
        seeds.clear(accountId)
        // The phrase was the wallet's: what it connected to and chose goes with it.
        store.removeMints(accountId)
        trust.forgetWallet(accountId)
        keySets.keys.removeAll { it.first == accountId }
    }

    private companion object {
        const val ALREADY_HOME = "this is already the home mint"

        /** Journal entries whose outcome isn't settled yet. */
        val UNSETTLED = setOf(JournalStatus.Prepared, JournalStatus.Unknown)
    }
}

/** What a refresh brought in, and the mints it couldn't ask because their signing key doesn't match the pinned one ([keyChanged]). */
data class RefreshResult(val newNotes: Int, val receivedMsat: Long, val keyChanged: Set<String> = emptySet()) {
    operator fun plus(other: RefreshResult) =
        RefreshResult(newNotes + other.newNotes, receivedMsat + other.receivedMsat, keyChanged + other.keyChanged)

    /** Only which mints didn't match: the money another account brought in isn't the active one's. */
    fun keyChangedOnly() = RefreshResult(0, 0, keyChanged)
}

/** What the mint said about one note when asked again ([Wallet.recheckNote]). */
sealed interface NoteCheck {
    /** Still there and still ours; [amountMsat] as the mint reports it. */
    data class Ok(val amountMsat: Long, val certified: Boolean) : NoteCheck

    /** Spent at the mint (e.g. by this recovery phrase on another phone); now out of the balance. */
    data object Spent : NoteCheck

    /** The mint has no note at this key. */
    data object Unknown : NoteCheck

    /** Handed out as a link, the mint knows it again: it waits to be claimed again, out of the balance, with its link. */
    data object HandedOutAgain : NoteCheck

    /**
     * Handed out as a link, the user asked to take it back while its mint didn't know it ([ReclaimResult.WhenKnown]); the mint knows it
     * again, and it was taken back now: [amountMsat] is back in the balance, its History row cancelled.
     */
    data class TakenBack(val amountMsat: Long) : NoteCheck

    /**
     * Handed out as a link, the user asked to take it back while its mint didn't know it; the mint knows it again but refused the take back
     * ([mintMessage]: its own words for a refusal the wallet doesn't recognize, its text, in its language, never the app's). The wish
     * stays: its link is still not shown, it stays out of the balance, and it is tried again on the next refresh while the mint knows it.
     */
    data class TakeBackRefused(val mintMessage: String?) : NoteCheck

    /** No usable answer; nothing changed. */
    data object Unreachable : NoteCheck

    /** The change a confirming note went into landed: the note is spent, its outputs are recorded. */
    data object Landed : NoteCheck

    /** The change a confirming note went into never landed: the note is spendable again. */
    data object NotLanded : NoteCheck

    /** The mint's signing key doesn't match the pinned one (another, or none); operations on it are stopped. */
    data class KeyChanged(val host: String) : NoteCheck

    /** Not an outstanding note of the active account with a derived key. */
    data object NotFound : NoteCheck
}

/**
 * What [Wallet.recheckNotes] (or [Wallet.recheckUnknownNotes]) found: notes still there, notes gone (spent elsewhere), mints that didn't
 * answer, and notes set aside because their mint doesn't know them ([unknown]). The notes handed out as links, which were never in the
 * balance, are counted apart, never in [checked], [gone] or [unknown]:
 * - [handedOutAgain]: their mint knows them again; they wait to be claimed again, out of the balance ([NoteCheck.HandedOutAgain]).
 * - [handedOutUnknown]: their mint no longer knows them; set aside with the wallet's other unknown notes, still out of the balance, and
 *   still the recipient's should the mint know them again ([Wallet.recheckNotes] only).
 * - [takenBack]: the user asked to take them back while their mint didn't know them, and they were taken back now: back in the balance
 *   ([NoteCheck.TakenBack]).
 * - [takeBackRefused]: the user asked to take them back, their mint knows them again but refused the take back; the wish stays, tried again
 *   on the next refresh ([NoteCheck.TakeBackRefused]).
 */
data class NotesCheck(
    val checked: Int,
    val gone: Int,
    val unreachable: List<String>,
    val unknown: Int = 0,
    val handedOutAgain: Int = 0,
    val handedOutUnknown: Int = 0,
    val takenBack: Int = 0,
    val takeBackRefused: Int = 0,
)

/** Notes a lookup can confirm and a rotate can renew: outstanding, at a key derived from the seed. */
/**
 * Whether a payment, a move or note maintenance may take this note as an input. A note worth 0 is kept, shown and claimed like any other,
 * but it adds nothing to pay with, and it may stand for something other than its value (a token) that spending it would burn.
 */
internal fun Note.isPickable(): Boolean = amountMsat > 0

internal fun Note.isRecheckable(): Boolean = state == NoteState.Outstanding && kind == NoteKind.KeyPath && purpose != null && index != null

/** Set aside because its mint says it doesn't know it ([NoteState.Unknown]); a recheck may bring it back. */
internal fun Note.isUnknown(): Boolean = state == NoteState.Unknown && kind == NoteKind.KeyPath && purpose != null && index != null

/** In a change whose answer never came ([NoteState.Ambiguous]); a recheck settles it. */
internal fun Note.isConfirming(): Boolean = state == NoteState.Ambiguous && kind == NoteKind.KeyPath
