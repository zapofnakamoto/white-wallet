package whitewallet.feature.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import whitewallet.brand.ui.ButtonKind
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.TorStatusLine
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletListItem
import whitewallet.core.designsystem.WalletSwitch
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.WholeDuration
import whitewallet.core.designsystem.pageLoaded
import whitewallet.core.model.TorStatus
import whitewallet.core.tor.TorReach
import whitewallet.core.tor.TorSwitch
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppLockPolicy
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.Timings

@HiltViewModel
class SecuritySettingsViewModel
@Inject
constructor(
    private val preferences: AppPreferences,
    defaults: AppDefaults,
    private val torSwitch: TorSwitch,
    private val tor: TorReach = TorReach.none(),
) : ViewModel() {
    /** Null until the setting is read. */
    val appLock: StateFlow<Boolean?> =
        preferences.appLock.map<Boolean, Boolean?> { it }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The brand's `security.appLock=always`: on, with no switch. */
    val always = defaults.appLock == AppLockPolicy.Always
    val relockAfterMillis = defaults.timings.relockAfterMillis

    fun setAppLock(enabled: Boolean) {
        viewModelScope.launch { preferences.setAppLock(enabled) }
    }

    /** "Connect through Tor"; null until the setting is read. */
    val connectThroughTor: StateFlow<Boolean?> = torSwitch.on

    /** Tor's state under the switch, while the wallet uses Tor and the phone is online ([securityTorStatus]). */
    val torStatus: StateFlow<TorStatus?> =
        combine(torSwitch.on, tor.uses, tor.status, tor.connection) { on, uses, status, phone ->
                securityTorStatus(on, uses, status, phoneOffline = phone == Connection.Offline)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The switch is off, yet a mint reachable only through Tor runs Tor (Home shows its mark): only that mint goes through it. Null until
     * the switch is read.
     */
    val torOnlyMints: StateFlow<Boolean?> =
        combine(torSwitch.on, tor.uses) { on, uses -> on?.let { !it && uses } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The user took a new Tor identity on this visit to the page: said in place of the button. */
    val newTorIdentity: StateFlow<Boolean>
        get() = newIdentityTaken

    private val newIdentityTaken = MutableStateFlow(false)

    fun newTorIdentity() {
        torSwitch.newIdentity()
        newIdentityTaken.value = true
    }

    /** Tor didn't start: the page's own way to start it again, as nothing here asks a mint. */
    fun tryTorAgain() = torSwitch.tryAgain()

    fun setConnectThroughTor(enabled: Boolean) {
        // In effect at the tap, Tor starting with it; written to the store after, also if this page is left meanwhile.
        torSwitch.set(enabled)
    }
}

@Composable
fun SecuritySettingsRoute(onBack: () -> Unit, viewModel: SecuritySettingsViewModel = hiltViewModel()) {
    val appLock by viewModel.appLock.collectAsStateWithLifecycle()
    val tor by viewModel.connectThroughTor.collectAsStateWithLifecycle()
    val torStatus by viewModel.torStatus.collectAsStateWithLifecycle()
    val torOnlyMints by viewModel.torOnlyMints.collectAsStateWithLifecycle()
    val newTorIdentity by viewModel.newTorIdentity.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current as? FragmentActivity
    val available = DeviceAuth.isAvailable(context)
    val title = stringResource(R.string.security_app_lock)
    val subtitle = stringResource(R.string.security_confirm)
    SecuritySettingsScreen(
        // Both settings at once: the page doesn't grow a row after it is drawn.
        appLock.takeIf { tor != null && torOnlyMints != null },
        available,
        onBack,
        viewModel.always,
        viewModel.relockAfterMillis,
        // The Tor row with what it says under it at once: it doesn't grow a line after it is drawn.
        connectThroughTor = tor.takeIf { torOnlyMints != null },
        onConnectThroughTor = viewModel::setConnectThroughTor,
        torStatus = torStatus,
        torOnlyMints = torOnlyMints == true,
        newTorIdentity = newTorIdentity,
        onNewTorIdentity = viewModel::newTorIdentity,
        onTryTorAgain = viewModel::tryTorAgain,
    ) { enabled ->
        // Both ways ask for the phone's lock: whoever holds the unlocked phone can't quietly switch it off.
        DeviceAuth.authenticate(
            activity ?: return@SecuritySettingsScreen,
            title,
            subtitle,
            onSuccess = { viewModel.setAppLock(enabled) },
            onCancel = {},
        )
    }
}

/**
 * What the Security page says about Tor under "Connect through Tor": Tor's state while the switch is [on] or the wallet otherwise [usesTor]
 * (a mint reachable only through Tor; Home's mark leads here), nothing while the phone is [phoneOffline] (Tor can't connect; Home says
 * why).
 */
internal fun securityTorStatus(on: Boolean?, usesTor: Boolean, status: TorStatus, phoneOffline: Boolean): TorStatus? = status.takeIf {
    (on == true || usesTor) && !phoneOffline
}

/** The switch of "Connect through Tor", for tests. */
const val TOR_SWITCH = "security_tor_switch"

/**
 * App lock: opening the app (and returning to it after a while) asks for the phone's own lock. "Connect through Tor": every connection goes
 * through the app's Tor ([connectThroughTor] null: not read yet, no switch).
 */
@Composable
fun SecuritySettingsScreen(
    appLock: Boolean?,
    available: Boolean,
    onBack: () -> Unit,
    always: Boolean = false,
    relockAfterMillis: Long = Timings().relockAfterMillis,
    connectThroughTor: Boolean? = null,
    onConnectThroughTor: (Boolean) -> Unit = {},
    torStatus: TorStatus? = null,
    /** The switch is off, but mints reachable only through Tor still go through it: said under the switch. */
    torOnlyMints: Boolean = false,
    /** A new Tor identity was taken on this visit: said in place of the button that takes one. */
    newTorIdentity: Boolean = false,
    onNewTorIdentity: () -> Unit = {},
    onTryTorAgain: () -> Unit = {},
    onAppLock: (Boolean) -> Unit,
) {
    Scaffold(topBar = { WalletTopBar(stringResource(R.string.security_title), onBack) }) { padding ->
        // Not read yet (a moment): nothing, rather than a switch that is off first.
        if (!pageLoaded(appLock != null, Modifier.padding(padding))) return@Scaffold
        appLock ?: return@Scaffold
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            WalletListItem(
                headlineContent = { Text(stringResource(R.string.security_app_lock)) },
                supportingContent = {
                    Column {
                        Text(if (available) appLockHint(relockAfterMillis) else stringResource(R.string.security_no_screen_lock))
                        if (always) Text(stringResource(R.string.security_app_lock_on_always))
                    }
                },
                trailingContent =
                    if (always) null
                    else {
                        { WalletSwitch(checked = appLock, onCheckedChange = onAppLock, enabled = available || appLock) }
                    },
            )
            if (connectThroughTor != null) {
                HorizontalDivider()
                WalletListItem(
                    headlineContent = { Text(stringResource(R.string.security_tor)) },
                    supportingContent = {
                        Column {
                            Text(stringResource(R.string.security_tor_hint))
                            if (torOnlyMints) Text(stringResource(R.string.security_tor_mints_only), Modifier.padding(top = 8.dp))
                            // While Tor is used: its state on a line of its own, with the onion as on Home (Tor starts with the app,
                            // so not connected means it stopped; the next connection starts it again).
                            torStatus?.let { TorStatusLine(it, Modifier.padding(top = 8.dp)) }
                        }
                    },
                    trailingContent = {
                        WalletSwitch(
                            checked = connectThroughTor,
                            onCheckedChange = onConnectThroughTor,
                            modifier = Modifier.testTag(TOR_SWITCH),
                        )
                    },
                    modifier = Modifier.clickable { onConnectThroughTor(!connectThroughTor) },
                )
                // While connected: a way to go on as someone the mints haven't seen before.
                if (torStatus == TorStatus.Ready) {
                    if (newTorIdentity) {
                        Text(
                            stringResource(R.string.security_tor_new_identity_done),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    } else {
                        WalletButton(kind = ButtonKind.Text, onClick = onNewTorIdentity, modifier = Modifier.padding(horizontal = 4.dp)) {
                            Text(stringResource(R.string.security_tor_new_identity))
                        }
                    }
                }
                // Couldn't connect: the way to try again right under where it says so.
                if (torStatus == TorStatus.Failed) {
                    WalletButton(kind = ButtonKind.Text, onClick = onTryTorAgain, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(stringResource(DesignR.string.try_again))
                    }
                }
                HorizontalDivider()
            }
            Text(
                stringResource(R.string.security_encrypted),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/** What the lock does, with the brand's `security.appLock.relockAfter` in its largest whole unit. */
@Composable
private fun appLockHint(relockAfterMillis: Long): String {
    if (relockAfterMillis == 0L) return stringResource(R.string.security_app_lock_hint_always)
    val after =
        WholeDuration.exact(relockAfterMillis, listOf(WholeDuration.Unit.Seconds, WholeDuration.Unit.Minutes, WholeDuration.Unit.Hours))
    val id =
        when (after.unit) {
            WholeDuration.Unit.Hours -> R.plurals.security_app_lock_hint_hours
            WholeDuration.Unit.Minutes -> R.plurals.security_app_lock_hint_minutes
            WholeDuration.Unit.Seconds,
            WholeDuration.Unit.Days -> R.plurals.security_app_lock_hint_seconds
        }
    return pluralStringResource(id, after.count, after.count)
}
