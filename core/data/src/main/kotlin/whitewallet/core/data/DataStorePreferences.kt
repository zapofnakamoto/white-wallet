package whitewallet.core.data

import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import whitewallet.core.model.AmountUnit
import whitewallet.core.wallet.AddressCheckRecord
import whitewallet.core.wallet.AddressChecks
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.MintKey
import whitewallet.core.wallet.MintTrustStore
import whitewallet.core.wallet.NotePolicies
import whitewallet.lnurlcash.client.NetworkConditions

/**
 * App-wide preferences and per-account note policies, in the `settings` DataStore. Developer mode starts as [developerModeByDefault] (on in
 * debug builds) and the app lock as [appLockByDefault] (brand `security.appLock`) until the user sets them.
 */
internal class DataStorePreferences(
    private val prefs: DataStore<Preferences>,
    private val developerModeByDefault: Boolean = false,
    private val appLockByDefault: Boolean = false,
    private val connectThroughTorByDefault: Boolean = false,
    /** A debug build: every write of "Connect through Tor" is logged with where it came from, and every value read (tag WhiteWalletTor). */
    private val logTorSetting: Boolean = false,
) : AppPreferences, NotePolicies, MintTrustStore, AddressChecks {
    override val developerMode: Flow<Boolean> = read { it[DEVELOPER_MODE] ?: developerModeByDefault }

    override suspend fun setDeveloperMode(enabled: Boolean) {
        prefs.edit { it[DEVELOPER_MODE] = enabled }
    }

    override val developerOptionsUnlocked: Flow<Boolean> = read { it[DEVELOPER_UNLOCKED] ?: false }

    override suspend fun setDeveloperOptionsUnlocked() {
        prefs.edit { it[DEVELOPER_UNLOCKED] = true }
    }

    override val maxAddressesPerMint: Flow<Int?> = read { it[MAX_ADDRESSES] }

    override suspend fun setMaxAddressesPerMint(max: Int) {
        prefs.edit { it[MAX_ADDRESSES] = max.coerceAtLeast(1) }
    }

    override val networkProfile: Flow<NetworkConditions.Profile> = read { p ->
        NetworkConditions.Profile.entries.firstOrNull { it.name == p[NETWORK_PROFILE] } ?: NetworkConditions.Profile.Normal
    }

    override suspend fun setNetworkProfile(profile: NetworkConditions.Profile) {
        prefs.edit { it[NETWORK_PROFILE] = profile.name }
    }

    override val amountUnit: Flow<AmountUnit?> = read { p ->
        p[AMOUNT_UNIT]?.let { name -> AmountUnit.entries.firstOrNull { it.name == name } }
    }

    override suspend fun setAmountUnit(unit: AmountUnit) {
        prefs.edit { it[AMOUNT_UNIT] = unit.name }
    }

    override val balanceHidden: Flow<Boolean> = read { it[BALANCE_HIDDEN] ?: false }

    override suspend fun setBalanceHidden(hidden: Boolean) {
        prefs.edit { it[BALANCE_HIDDEN] = hidden }
    }

    override fun trusted(walletId: String): Flow<Set<MintKey>> = read { p ->
        p[trustedKey(walletId)].orEmpty().mapNotNull(::mintKey).toSet()
    }

    override fun untrusted(walletId: String): Flow<Set<MintKey>> = read { p ->
        p[untrustedKey(walletId)].orEmpty().mapNotNull(::mintKey).toSet()
    }

    override suspend fun setTrusted(walletId: String, mint: MintKey, trusted: Boolean) {
        val entry = "${mint.host} ${mint.pubkey}"
        prefs.edit {
            val (add, remove) =
                if (trusted) trustedKey(walletId) to untrustedKey(walletId) else untrustedKey(walletId) to trustedKey(walletId)
            it[add] = it[add].orEmpty() + entry
            it[remove] = it[remove].orEmpty() - entry
        }
    }

    override suspend fun forget(walletId: String, mint: MintKey) {
        val entry = "${mint.host} ${mint.pubkey}"
        prefs.edit {
            it[trustedKey(walletId)] = it[trustedKey(walletId)].orEmpty() - entry
            it[untrustedKey(walletId)] = it[untrustedKey(walletId)].orEmpty() - entry
        }
    }

    override suspend fun forgetWallet(walletId: String) {
        prefs.edit {
            it.remove(trustedKey(walletId))
            it.remove(untrustedKey(walletId))
            it.remove(changedKeysKey(walletId))
        }
    }

    override fun changedKeys(walletId: String): Flow<Set<String>> = read { it[changedKeysKey(walletId)].orEmpty() }

    override suspend fun setKeyChanged(walletId: String, host: String, changed: Boolean) {
        prefs.edit {
            val hosts = it[changedKeysKey(walletId)].orEmpty()
            it[changedKeysKey(walletId)] = if (changed) hosts + host else hosts - host
        }
    }

    override fun checks(accountId: String): Flow<Map<String, AddressCheckRecord>> = read { prefs ->
        prefs[addressChecksKey(accountId)].orEmpty().mapNotNull(AddressChecks::decode).toMap()
    }

    override suspend fun record(accountId: String, address: String, check: AddressCheckRecord) {
        val entry = AddressChecks.encode(address, check) ?: return
        prefs.edit {
            it[addressChecksKey(accountId)] =
                it[addressChecksKey(accountId)].orEmpty().filterNot { e -> e.startsWith("$address ") }.toSet() + entry
        }
    }

    override suspend fun forget(accountId: String, address: String) {
        prefs.edit {
            it[addressChecksKey(accountId)] = it[addressChecksKey(accountId)].orEmpty().filterNot { e -> e.startsWith("$address ") }.toSet()
        }
    }

    override suspend fun forgetAccount(accountId: String) {
        prefs.edit { it.remove(addressChecksKey(accountId)) }
    }

    /** [value] of the preferences, following them: each edit rewrites the whole file, so only a change of [value] is passed on. */
    private fun <T> read(value: (Preferences) -> T): Flow<T> = prefs.data.map(value).distinctUntilChanged()

    /** Stored as "host pubkey" (a host never contains a space). */
    private fun mintKey(entry: String): MintKey? = entry.split(' ').takeIf { it.size == 2 }?.let { MintKey(it[0], it[1]) }

    override val notesSort: Flow<String?> = read { it[NOTES_SORT] }

    override suspend fun setNotesSort(sort: String) {
        prefs.edit { it[NOTES_SORT] = sort }
    }

    override val seenReleaseNotes: Flow<Set<String>?> = read { it[SEEN_RELEASE_NOTES] }

    override suspend fun setSeenReleaseNotes(ids: Set<String>) {
        prefs.edit { it[SEEN_RELEASE_NOTES] = ids }
    }

    override val appLock: Flow<Boolean> = read { it[APP_LOCK] ?: appLockByDefault }

    override suspend fun setAppLock(enabled: Boolean) {
        prefs.edit { it[APP_LOCK] = enabled }
    }

    override val connectThroughTor: Flow<Boolean> = read {
        it[CONNECT_THROUGH_TOR] ?: connectThroughTorByDefault
    }
        .onEach { if (logTorSetting) Log.i(TOR_LOG, "Connect through Tor read: $it") }

    override suspend fun setConnectThroughTor(enabled: Boolean) {
        if (logTorSetting) Log.i(TOR_LOG, "Connect through Tor set to $enabled", Throwable("set from"))
        prefs.edit { it[CONNECT_THROUGH_TOR] = enabled }
        if (logTorSetting) Log.i(TOR_LOG, "Connect through Tor written: $enabled")
    }

    override val torProxy: Flow<String?> = read { it[TOR_PROXY] }

    override suspend fun setTorProxy(proxy: String?) {
        prefs.edit { if (proxy.isNullOrBlank()) it.remove(TOR_PROXY) else it[TOR_PROXY] = proxy.trim() }
    }

    override fun strategy(accountId: String): Flow<String?> = read { it[strategyKey(accountId)] }

    override suspend fun setStrategy(accountId: String, strategyId: String) {
        prefs.edit { it[strategyKey(accountId)] = strategyId }
    }

    override fun collect(accountId: String): Flow<Boolean?> = read { it[collectKey(accountId)] }

    override suspend fun setCollect(accountId: String, enabled: Boolean) {
        prefs.edit { it[collectKey(accountId)] = enabled }
    }

    override fun collectFeeCap(accountId: String): Flow<Int?> = read { it[feeCapKey(accountId)] }

    override suspend fun setCollectFeeCap(accountId: String, percent: Int) {
        prefs.edit { it[feeCapKey(accountId)] = percent }
    }

    override fun collectWaits(accountId: String): Flow<Map<String, Long>> = waits(collectWaitsKey(accountId))

    override suspend fun setCollectWait(accountId: String, host: String, untilMillis: Long) =
        setWait(collectWaitsKey(accountId), host, untilMillis)

    override fun renewalWaits(accountId: String): Flow<Map<String, Long>> = waits(renewalWaitsKey(accountId))

    override suspend fun setRenewalWait(accountId: String, host: String, untilMillis: Long) =
        setWait(renewalWaitsKey(accountId), host, untilMillis)

    private fun waits(key: Preferences.Key<Set<String>>): Flow<Map<String, Long>> = read { prefs ->
        prefs[key].orEmpty().mapNotNull(::wait).toMap()
    }

    private suspend fun setWait(key: Preferences.Key<Set<String>>, host: String, untilMillis: Long) {
        prefs.edit { it[key] = it[key].orEmpty().filterNot { e -> e.startsWith("$host ") }.toSet() + "$host $untilMillis" }
    }

    /** Stored as "host untilMillis" (a host never contains a space). */
    private fun wait(entry: String): Pair<String, Long>? =
        entry.split(' ').takeIf { it.size == 2 }?.let { (host, until) -> until.toLongOrNull()?.let { host to it } }

    override fun payFromOtherMintsFirst(accountId: String): Flow<Boolean> = read { it[otherMintsFirstKey(accountId)] ?: false }

    override suspend fun setPayFromOtherMintsFirst(accountId: String, enabled: Boolean) {
        prefs.edit { it[otherMintsFirstKey(accountId)] = enabled }
    }

    override fun maintenanceNotices(accountId: String): Flow<Boolean?> = read { it[noticesKey(accountId)] }

    override suspend fun setMaintenanceNotices(accountId: String, enabled: Boolean) {
        prefs.edit { it[noticesKey(accountId)] = enabled }
    }

    override suspend fun clear(accountId: String) {
        prefs.edit {
            it.remove(strategyKey(accountId))
            it.remove(noticesKey(accountId))
            it.remove(collectKey(accountId))
            it.remove(feeCapKey(accountId))
            it.remove(collectWaitsKey(accountId))
            it.remove(renewalWaitsKey(accountId))
            it.remove(otherMintsFirstKey(accountId))
        }
    }

    internal companion object {
        private val DEVELOPER_MODE = booleanPreferencesKey("developer_mode")
        private val DEVELOPER_UNLOCKED = booleanPreferencesKey("developer_options_unlocked")
        private val MAX_ADDRESSES = intPreferencesKey("max_addresses_per_mint")
        private val NETWORK_PROFILE = stringPreferencesKey("network_profile")
        private val AMOUNT_UNIT = stringPreferencesKey("amount_unit")
        private val BALANCE_HIDDEN = booleanPreferencesKey("balance_hidden")
        private val APP_LOCK = booleanPreferencesKey("app_lock")
        private val CONNECT_THROUGH_TOR = booleanPreferencesKey("connect_through_tor")
        private const val TOR_LOG = "WhiteWalletTor"
        private val TOR_PROXY = stringPreferencesKey("tor_proxy")
        private val NOTES_SORT = stringPreferencesKey("notes_sort")
        private val SEEN_RELEASE_NOTES = stringSetPreferencesKey("seen_release_notes")

        private fun strategyKey(accountId: String) = stringPreferencesKey("note_strategy_$accountId")

        private fun collectKey(accountId: String) = booleanPreferencesKey("collect_at_home_$accountId")

        private fun feeCapKey(accountId: String) = intPreferencesKey("collect_fee_cap_$accountId")

        private fun collectWaitsKey(accountId: String) = stringSetPreferencesKey("collect_waits_$accountId")

        private fun renewalWaitsKey(accountId: String) = stringSetPreferencesKey("renewal_waits_$accountId")

        private fun otherMintsFirstKey(accountId: String) = booleanPreferencesKey("pay_from_other_mints_first_$accountId")

        private fun noticesKey(accountId: String) = booleanPreferencesKey("maintenance_notices_$accountId")

        internal fun trustedKey(walletId: String) = stringSetPreferencesKey("trusted_mints_$walletId")

        internal fun untrustedKey(walletId: String) = stringSetPreferencesKey("untrusted_mints_$walletId")

        /** The hosts of the wallet's mints whose signing key differed from the pinned one when last compared. */
        internal fun changedKeysKey(walletId: String) = stringSetPreferencesKey("changed_key_mints_$walletId")

        /** An account's address checks ([AddressChecks.encode]). */
        internal fun addressChecksKey(accountId: String) = stringSetPreferencesKey("address_checks_$accountId")

        /**
         * Keys changed since v0.3.0: an installed app keeps the value under the new name. Trust choices were the device's until each wallet
         * ([walletIds], every one on the phone) had its own; each wallet starts with them. Settings that are gone are dropped: each
         * account's auto-renew switch (`auto_rotate_<accountId>`).
         */
        fun migrations(walletIds: suspend () -> List<String>): List<DataMigration<Preferences>> =
            listOf(
                RenamedKey(intPreferencesKey("max_addresses_per_service"), MAX_ADDRESSES),
                PerWallet(stringSetPreferencesKey("trusted_mints"), walletIds, ::trustedKey),
                PerWallet(stringSetPreferencesKey("untrusted_mints"), walletIds, ::untrustedKey),
                RemovedKeys(prefix = "auto_rotate_"),
            )
    }
}

/** Gives every wallet of [walletIds] the device-wide set under [old] once, joined with its own ([new]). */
private class PerWallet(
    private val old: Preferences.Key<Set<String>>,
    private val walletIds: suspend () -> List<String>,
    private val new: (String) -> Preferences.Key<Set<String>>,
) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = old in currentData

    override suspend fun migrate(currentData: Preferences): Preferences {
        val wallets = walletIds()
        return currentData
            .toMutablePreferences()
            .apply {
                val value = remove(old).orEmpty()
                wallets.forEach { this[new(it)] = this[new(it)].orEmpty() + value }
            }
            .toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

/** Drops every key whose name starts with [prefix] (a setting that is gone, one key per account). */
private class RemovedKeys(private val prefix: String) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = currentData.asMap().keys.any { it.name.startsWith(prefix) }

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData
            .toMutablePreferences()
            .apply { currentData.asMap().keys.filter { it.name.startsWith(prefix) }.forEach { remove(it) } }
            .toPreferences()

    override suspend fun cleanUp() = Unit
}

/** Moves a value from [old] to [new] once; a value already under [new] wins. */
private class RenamedKey<T>(private val old: Preferences.Key<T>, private val new: Preferences.Key<T>) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = old in currentData

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData
            .toMutablePreferences()
            .apply {
                val value = remove(old)
                if (new !in this && value != null) this[new] = value
            }
            .toPreferences()

    override suspend fun cleanUp() = Unit
}
