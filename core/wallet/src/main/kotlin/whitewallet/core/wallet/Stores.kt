package whitewallet.core.wallet

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import whitewallet.core.model.Account
import whitewallet.core.model.AccountSummary
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.AmountUnit
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Mint
import whitewallet.core.model.Note
import whitewallet.core.model.NoteState
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.RegisteredAddress
import whitewallet.core.model.WalletRecord
import whitewallet.lnurlcash.client.NetworkConditions

/**
 * Persistent wallet state for every wallet and account. Implemented by core:data on Android and in memory for tests. A wallet's rows come
 * before its accounts', and an account's before anything of it: mints (a host's withdraw URL and pinned key) and the home mint are per
 * wallet; everything else is per account.
 */
interface WalletStore {
    /** Oldest first: an account's place here is its mark's colour, so the order must stay stable. */
    val accounts: Flow<List<AccountSummary>>
    val activeAccountId: Flow<String?>

    suspend fun currentAccountId(): String?

    suspend fun setActiveAccount(id: String?)

    /** Every wallet, oldest first. */
    val wallets: Flow<List<WalletRecord>>

    suspend fun wallet(id: String): WalletRecord?

    /** Saves [wallet], or updates it in place: its accounts and everything of theirs stay. */
    suspend fun saveWallet(wallet: WalletRecord)

    suspend fun account(id: String): Account?

    /** The accounts of wallet [walletId], oldest first: the rows alone, without what [accounts] works out for each. */
    suspend fun accountsOf(walletId: String): List<Account>

    /** Saves [account] in its wallet ([Account.walletId]), which must be saved already; an update keeps everything of the account. */
    suspend fun saveAccount(account: Account)

    /**
     * Removes the account with all of its notes, received notes, addresses, counters, key checks, journal entries and history, and its
     * wallet with the wallet's mints once no account is left in it.
     */
    suspend fun deleteAccount(id: String)

    /** The account's notes in one of [states]: what most callers need, as spent notes are kept for good. */
    fun notes(accountId: String, states: Set<NoteState>): Flow<List<Note>>

    /** Whether the account holds or held a note, in any state. */
    suspend fun hasNotes(accountId: String): Boolean

    /** The mints the account holds or held a note at, in any state; with [purpose], only key-path notes of that chain. */
    suspend fun noteHosts(accountId: String, purpose: Int? = null): Set<String>

    /** The highest index the account holds or held a key-path note at on [host] (whatever its state) in chain [purpose], [share]. */
    suspend fun highestNoteIndex(accountId: String, host: String, purpose: Int, share: Long?): Long?

    /** The address the account's user made primary (Receive offers it first); null for none. */
    fun primaryAddress(accountId: String): Flow<RegisteredAddress?>

    suspend fun currentPrimaryAddress(accountId: String): RegisteredAddress?

    /** Makes the account's address [username]@[host], which must be saved already, its primary one; null: none is. */
    suspend fun setPrimaryAddress(accountId: String, username: String?, host: String?)

    /** Every Lightning address registered to the account, oldest first. */
    fun addresses(accountId: String): Flow<List<RegisteredAddress>>

    /** Saves [address], or updates it: an update keeps whether it is primary. */
    suspend fun saveAddress(accountId: String, address: RegisteredAddress)

    suspend fun deleteAddress(accountId: String, username: String, host: String)

    suspend fun mint(walletId: String, host: String): Mint?

    /** Saves [mint] for its wallet ([Mint.walletId]). */
    suspend fun saveMint(mint: Mint)

    /** Forgets the wallet's mint at [host] and its pinned key (see [Wallet.removeMint]); notes and history stay. */
    suspend fun removeMint(walletId: String, host: String)

    /** Forgets every mint of the wallet: its recovery phrase is gone from the phone. */
    suspend fun removeMints(walletId: String)

    /** Every mint the wallet has connected to (all its accounts share them), by host. */
    fun mints(walletId: String): Flow<List<Mint>>

    /** A note by `Q`, whichever account holds it. */
    suspend fun note(id: String): Note?

    /** The notes among [ids] (by `Q`), in no particular order; ids with no note are left out. */
    suspend fun notes(ids: Collection<String>): List<Note>

    suspend fun upsertNotes(notes: List<Note>)

    /** Forgets the note [id] (see [Wallet.removeArchivedNote]); its key's counter and checks stay. */
    suspend fun deleteNote(id: String)

    /**
     * Returns the next unused index of the account's LUD-26 [counter] on [domain] (a mint's spend domain: mints sharing a hostname share
     * keys) and durably advances it, atomically.
     */
    suspend fun reserveKeyIndex(accountId: String, domain: String, counter: KeyCounter): Long

    /** The next index [reserveKeyIndex] would return, or null if the counter was never set. */
    suspend fun keyIndexOrNull(accountId: String, domain: String, counter: KeyCounter): Long?

    /** Sets a LUD-26 counter directly (restore, developer tools). */
    suspend fun setKeyIndex(accountId: String, domain: String, counter: KeyCounter, next: Long)

    /** First note index of [share] the next scan of it at [host] starts from. */
    suspend fun shareScanFrom(accountId: String, host: String, share: Long): Long

    suspend fun setShareScanFrom(accountId: String, host: String, share: Long, index: Long)

    /**
     * The account's indexes on [host], updated on every change: each one that is set (the wallet and change counters of [host]'s domain,
     * and share scan starts), by the keys it counts.
     */
    fun indexesFlow(accountId: String, host: String): Flow<Map<KeySet, Long>>

    /**
     * The last answer the mint at [host] gave for each of the account's derived keys that was looked up there, kept across restarts. They
     * grow with every key used: read one mint's, or one key set's ([keyChecks] with a set), never the whole account's.
     */
    fun keyChecks(accountId: String, host: String): Flow<Map<KeyId, KeyProbe>>

    /** The last answers for the account's keys of [set] on [host] that were looked up. */
    suspend fun keyChecks(accountId: String, host: String, set: KeySet): Map<KeyId, KeyProbe>

    /** Saves [probe] as the last answer for [id], replacing the previous one. */
    suspend fun putKeyCheck(id: KeyId, probe: KeyProbe)

    suspend fun putJournal(entry: JournalEntry)

    /** The account's history, newest first, each row with the user's comment on it ([Activity.comment]). */
    fun activities(accountId: String): Flow<List<Activity>>

    /**
     * The account's history rows recorded at or after [sinceMillis], and those whose status can still change ([ActivityStatus.OPEN]), in no
     * particular order: what may still be news.
     */
    fun recentAndOpenActivities(accountId: String, sinceMillis: Long): Flow<List<Activity>>

    /** The account's history rows in [status], in no particular order. */
    suspend fun activities(accountId: String, status: ActivityStatus): List<Activity>

    /** The history row [id], if there is one. */
    suspend fun activity(id: String): Activity?

    /** Adds [activity], or replaces the row with the same id. */
    suspend fun putActivity(activity: Activity)

    /** Settles every pending row waiting for [journalId]. */
    suspend fun settleActivities(journalId: String, status: ActivityStatus)

    /**
     * The user's own comments on the account's history rows, by row id ([Activity.comment]). Kept apart from the rows: writing a row again
     * ([putActivity], [settleActivities]) never changes its comment, and a comment goes with its row.
     */
    fun activityComments(accountId: String): Flow<Map<String, String>>

    /** The user's comment on history row [id], if any. */
    suspend fun activityComment(id: String): String?

    /** Sets the comment on history row [id] as given; null or blank removes it. Nothing is kept for a row that doesn't exist. */
    suspend fun setActivityComment(id: String, text: String?, atMillis: Long)

    /** Journal entries of every account with one of [statuses]. */
    suspend fun journal(statuses: Set<JournalStatus>): List<JournalEntry>

    /** The journal entry [id], whatever its status, if there is one. */
    suspend fun journalEntry(id: String): JournalEntry?

    /** The failed melts ([JournalStatus.Rejected]) of [accountIds] whose notes may still need renewing ([JournalEntry.renewedAtMillis]). */
    suspend fun failedMelts(accountIds: Set<String>): List<JournalEntry>

    /** Marks the failed melt [id] done with: every one of its notes was renewed or spent. */
    suspend fun setRenewed(id: String, atMillis: Long)

    /** Opens again every failed melt done with that spent note [noteId]: the note is back, and may need renewing again. */
    suspend fun reopenFailedMelts(noteId: String)

    /** The account's received notes (see [ReceivedNote]) in one of [states], newest first. */
    fun receivedNotes(accountId: String, states: Set<ReceivedState>): Flow<List<ReceivedNote>>

    /** Whether the account keeps or kept a received note, in any state. */
    suspend fun hasReceivedNotes(accountId: String): Boolean

    /** A received note by `Q`, whichever account kept it. */
    suspend fun receivedNote(id: String): ReceivedNote?

    /** Received notes of every account in one of [states]. */
    suspend fun receivedNotes(states: Set<ReceivedState>): List<ReceivedNote>

    /** Adds [note], or replaces the one with the same `Q`. */
    suspend fun putReceivedNote(note: ReceivedNote)

    suspend fun deleteReceivedNote(id: String)
}

/** Holds each wallet's BIP-39 words, by wallet id. Implemented with Android Keystore encryption on device. */
interface SeedStore {
    suspend fun load(walletId: String): List<String>?

    suspend fun save(walletId: String, words: List<String>)

    /** Whether the user has written this wallet's words down and passed the verification step. */
    fun backupVerified(walletId: String): Flow<Boolean>

    suspend fun setBackupVerified(walletId: String)

    /** Deletes the wallet's words and backup flag. */
    suspend fun clear(walletId: String)
}

/** App-wide preferences, independent of accounts (they survive deleting every account). */
interface AppPreferences {
    /** Unlocks developer-only pages. Off by default. */
    val developerMode: Flow<Boolean>

    suspend fun setDeveloperMode(enabled: Boolean)

    /** Whether the user unlocked Developer options in About (brand `developer.options=unlock`). Off by default. */
    val developerOptionsUnlocked: Flow<Boolean>

    suspend fun setDeveloperOptionsUnlocked()

    /**
     * How many Lightning addresses an account may register per mint while developer mode is on; null until set, then the brand's limit
     * applies (see [AppDefaults.addressLimit]).
     */
    val maxAddressesPerMint: Flow<Int?>

    suspend fun setMaxAddressesPerMint(max: Int)

    /** How requests to mints behave while developer mode is on, to try the app on a bad connection. Normal until set. */
    val networkProfile: Flow<NetworkConditions.Profile>

    suspend fun setNetworkProfile(profile: NetworkConditions.Profile)

    /** The unit the user chose for amounts, or null to follow the brand's default ([AppDefaults.defaultAmountUnit]). */
    val amountUnit: Flow<AmountUnit?>

    suspend fun setAmountUnit(unit: AmountUnit)

    /** Whether the balance on Home is hidden (tap it to toggle). Off by default. */
    val balanceHidden: Flow<Boolean>

    suspend fun setBalanceHidden(hidden: Boolean)

    /** Whether opening the app asks for the phone's own lock (fingerprint, face, PIN). Off by default. */
    val appLock: Flow<Boolean>

    /** Whether every connection goes through Tor ("Connect through Tor"); the brand's default (`network.tor`) until set. */
    val connectThroughTor: Flow<Boolean>

    suspend fun setConnectThroughTor(enabled: Boolean)

    /** A SOCKS proxy (`host:port`) a developer uses instead of the app's own Tor, while developer mode is on; null for none. */
    val torProxy: Flow<String?>

    suspend fun setTorProxy(proxy: String?)

    suspend fun setAppLock(enabled: Boolean)

    /** How the Notes tab orders notes (a name the screen defines), or null for its default. */
    val notesSort: Flow<String?>

    suspend fun setNotesSort(sort: String)

    /** Ids of the release notes the user has seen ([ReleaseNoteTracker]), or null until the first are recorded. */
    val seenReleaseNotes: Flow<Set<String>?>

    suspend fun setSeenReleaseNotes(ids: Set<String>)

    /** Kept in memory only: for tests, each preference at its default until set. */
    class InMemory : AppPreferences {
        private val developer = MutableStateFlow(false)
        private val unlocked = MutableStateFlow(false)
        private val maxAddresses = MutableStateFlow<Int?>(null)
        private val profile = MutableStateFlow(NetworkConditions.Profile.Normal)
        private val unit = MutableStateFlow<AmountUnit?>(null)
        private val hidden = MutableStateFlow(false)
        private val lock = MutableStateFlow(false)
        private val tor = MutableStateFlow(false)
        private val proxy = MutableStateFlow<String?>(null)

        override val connectThroughTor: Flow<Boolean> = tor

        override suspend fun setConnectThroughTor(enabled: Boolean) {
            tor.value = enabled
        }

        override val torProxy: Flow<String?> = proxy

        override suspend fun setTorProxy(proxy: String?) {
            this.proxy.value = proxy
        }

        private val sort = MutableStateFlow<String?>(null)
        private val seen = MutableStateFlow<Set<String>?>(null)

        override val developerMode: Flow<Boolean> = developer

        override suspend fun setDeveloperMode(enabled: Boolean) {
            developer.value = enabled
        }

        override val developerOptionsUnlocked: Flow<Boolean> = unlocked

        override suspend fun setDeveloperOptionsUnlocked() {
            unlocked.value = true
        }

        override val maxAddressesPerMint: Flow<Int?> = maxAddresses

        override suspend fun setMaxAddressesPerMint(max: Int) {
            maxAddresses.value = max
        }

        override val networkProfile: Flow<NetworkConditions.Profile> = profile

        override suspend fun setNetworkProfile(profile: NetworkConditions.Profile) {
            this.profile.value = profile
        }

        override val amountUnit: Flow<AmountUnit?> = unit

        override suspend fun setAmountUnit(unit: AmountUnit) {
            this.unit.value = unit
        }

        override val balanceHidden: Flow<Boolean> = hidden

        override suspend fun setBalanceHidden(hidden: Boolean) {
            this.hidden.value = hidden
        }

        override val appLock: Flow<Boolean> = lock

        override suspend fun setAppLock(enabled: Boolean) {
            lock.value = enabled
        }

        override val notesSort: Flow<String?> = sort

        override suspend fun setNotesSort(sort: String) {
            this.sort.value = sort
        }

        override val seenReleaseNotes: Flow<Set<String>?> = seen

        override suspend fun setSeenReleaseNotes(ids: Set<String>) {
            seen.value = ids
        }
    }
}

/**
 * Note policies, each account's own: the id of the chosen note strategy (null until the user picks one; the brand's default applies, see
 * [NoteStrategies]), maintenance notices, collecting at its home mint, the fee cap for that with how long a mint whose move failed is left
 * alone, and which mint its payments come from first.
 */
interface NotePolicies {
    fun strategy(accountId: String): Flow<String?>

    suspend fun setStrategy(accountId: String, strategyId: String)

    /** Whether the account's notes on other mints are moved to its home mint; null until the user chooses (the brand's default). */
    fun collect(accountId: String): Flow<Boolean?>

    suspend fun setCollect(accountId: String, enabled: Boolean)

    /** The most an automatic move may cost, in percent of what it moves; null until chosen (the brand's default). */
    fun collectFeeCap(accountId: String): Flow<Int?>

    suspend fun setCollectFeeCap(accountId: String, percent: Int)

    /**
     * Until when collecting leaves each of the account's mints alone after a failed move, in epoch millis by host; kept across restarts so
     * a failing mint isn't tried on every start. A mint without one is not waited for.
     */
    fun collectWaits(accountId: String): Flow<Map<String, Long>>

    suspend fun setCollectWait(accountId: String, host: String, untilMillis: Long)

    /** Until when renewing the account's notes at each mint waits after the mint refused a renewal, by host; past times may stay. */
    fun renewalWaits(accountId: String): Flow<Map<String, Long>>

    suspend fun setRenewalWait(accountId: String, host: String, untilMillis: Long)

    /** Whether the account's payments use notes on other mints before its home mint's; off (home mint first) until chosen. */
    fun payFromOtherMintsFirst(accountId: String): Flow<Boolean>

    suspend fun setPayFromOtherMintsFirst(accountId: String, enabled: Boolean)

    /** Whether the user is told what the note policies did by themselves; null until chosen (the brand's default). */
    fun maintenanceNotices(accountId: String): Flow<Boolean?>

    suspend fun setMaintenanceNotices(accountId: String, enabled: Boolean)

    /** Forgets the account's policies. */
    suspend fun clear(accountId: String)

    /** Keeps policies in memory only; the default when no persistent store is given. */
    class InMemory(private val defaultStrategy: String? = null) : NotePolicies {
        private val strategies = MutableStateFlow<Map<String, String>>(emptyMap())
        private val collect = MutableStateFlow<Map<String, Boolean>>(emptyMap())
        private val feeCaps = MutableStateFlow<Map<String, Int>>(emptyMap())
        private val collectWaits = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
        private val renewalWaits = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
        private val otherMintsFirst = MutableStateFlow<Map<String, Boolean>>(emptyMap())
        private val notices = MutableStateFlow<Map<String, Boolean>>(emptyMap())

        override fun strategy(accountId: String): Flow<String?> = strategies.map { it[accountId] ?: defaultStrategy }

        override suspend fun setStrategy(accountId: String, strategyId: String) = strategies.update { it + (accountId to strategyId) }

        override fun collect(accountId: String): Flow<Boolean?> = collect.map { it[accountId] }

        override suspend fun setCollect(accountId: String, enabled: Boolean) = collect.update { it + (accountId to enabled) }

        override fun collectFeeCap(accountId: String): Flow<Int?> = feeCaps.map { it[accountId] }

        override suspend fun setCollectFeeCap(accountId: String, percent: Int) = feeCaps.update { it + (accountId to percent) }

        override fun collectWaits(accountId: String): Flow<Map<String, Long>> = collectWaits.map { it[accountId].orEmpty() }

        override suspend fun setCollectWait(accountId: String, host: String, untilMillis: Long) = collectWaits.update {
            it + (accountId to (it[accountId].orEmpty() + (host to untilMillis)))
        }

        override fun renewalWaits(accountId: String): Flow<Map<String, Long>> = renewalWaits.map { it[accountId].orEmpty() }

        override suspend fun setRenewalWait(accountId: String, host: String, untilMillis: Long) = renewalWaits.update {
            it + (accountId to (it[accountId].orEmpty() + (host to untilMillis)))
        }

        override fun payFromOtherMintsFirst(accountId: String): Flow<Boolean> = otherMintsFirst.map { it[accountId] ?: false }

        override suspend fun setPayFromOtherMintsFirst(accountId: String, enabled: Boolean) = otherMintsFirst.update {
            it + (accountId to enabled)
        }

        override fun maintenanceNotices(accountId: String): Flow<Boolean?> = notices.map { it[accountId] }

        override suspend fun setMaintenanceNotices(accountId: String, enabled: Boolean) = notices.update { it + (accountId to enabled) }

        override suspend fun clear(accountId: String) {
            strategies.update { it - accountId }
            notices.update { it - accountId }
            collect.update { it - accountId }
            feeCaps.update { it - accountId }
            collectWaits.update { it - accountId }
            renewalWaits.update { it - accountId }
            otherMintsFirst.update { it - accountId }
        }
    }
}
