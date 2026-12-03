package whitewallet.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.NumberFormat
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import whitewallet.brand.ui.ButtonKind
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletFilterChip
import whitewallet.core.designsystem.WalletListItem
import whitewallet.core.designsystem.WalletSwitch
import whitewallet.core.designsystem.WalletTextField
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.pageLoaded
import whitewallet.core.model.TorStatus
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorReach
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.NetworkConditions

/** A page that is only reachable while developer mode is on. Registered by the app module. */
data class DeveloperPage(@StringRes val title: Int, @StringRes val description: Int, val route: String)

data class DeveloperSettingsState(
    val enabled: Boolean,
    val maxAddresses: Int,
    val network: NetworkConditions.Profile,
    val torProxy: String = "",
)

@HiltViewModel
class DeveloperSettingsViewModel
@Inject
constructor(private val preferences: AppPreferences, defaults: AppDefaults, wallet: Wallet, private val tor: TorReach = TorReach.none()) :
    ViewModel() {
    /** The developer limit, starting from the brand's until changed here. */
    private val brandLimit = defaults.maxAddresses.coerceIn(1, MAX_ADDRESSES)

    /** A bad connection can be chosen (debug builds only). */
    val networkOffered: Boolean = defaults.simulatedFailures

    /** Null until the settings are read: one value for all of them, so the page shows them together. */
    val state: StateFlow<DeveloperSettingsState?> =
        combine(preferences.developerMode, preferences.maxAddressesPerMint, preferences.networkProfile, preferences.torProxy) {
                enabled,
                max,
                network,
                proxy ->
                DeveloperSettingsState(enabled, max ?: brandLimit, network, proxy.orEmpty())
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Where the app's Tor stands, for the proxy field. */
    val torStatus: StateFlow<TorStatus> = tor.status

    fun setTorProxy(proxy: String) {
        viewModelScope.launch { preferences.setTorProxy(proxy.ifBlank { null }) }
    }

    fun setNetworkProfile(profile: NetworkConditions.Profile) {
        viewModelScope.launch { preferences.setNetworkProfile(profile) }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { preferences.setDeveloperMode(value) }
    }

    fun setMaxAddresses(value: Int) {
        viewModelScope.launch { preferences.setMaxAddressesPerMint(value.coerceIn(1, MAX_ADDRESSES)) }
    }

    companion object {
        const val MAX_ADDRESSES = 20
    }
}

@Composable
fun DeveloperSettingsRoute(
    pages: List<DeveloperPage>,
    onBack: () -> Unit,
    onOpenPage: (route: String) -> Unit,
    viewModel: DeveloperSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tor by viewModel.torStatus.collectAsStateWithLifecycle()
    DeveloperSettingsScreen(
        state?.enabled,
        pages,
        onBack,
        onToggle = viewModel::setEnabled,
        onOpenPage,
        state?.maxAddresses ?: 1,
        onMaxAddresses = viewModel::setMaxAddresses,
        network = state?.network?.takeIf { viewModel.networkOffered },
        onNetwork = viewModel::setNetworkProfile,
        torProxy = state?.torProxy?.takeIf { viewModel.networkOffered },
        onTorProxy = viewModel::setTorProxy,
        torStatus = tor.toString(),
    )
}

@Composable
fun DeveloperSettingsScreen(
    /** Null until read: the page draws nothing then (rather than the switch off first). */
    enabled: Boolean?,
    pages: List<DeveloperPage>,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onOpenPage: (route: String) -> Unit,
    maxAddresses: Int = 1,
    onMaxAddresses: (Int) -> Unit = {},
    /** The chosen connection; null where none can be chosen (release builds). */
    network: NetworkConditions.Profile? = null,
    onNetwork: (NetworkConditions.Profile) -> Unit = {},
    /** The developer's SOCKS proxy instead of the app's own Tor; null where none can be set (release builds). */
    torProxy: String? = null,
    onTorProxy: (String) -> Unit = {},
    torStatus: String = "",
) {
    Scaffold(topBar = { WalletTopBar(stringResource(R.string.developer_title), onBack) }) { padding ->
        if (!pageLoaded(enabled != null, Modifier.padding(padding))) return@Scaffold
        enabled ?: return@Scaffold
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState())) {
            WalletListItem(
                headlineContent = { Text(stringResource(R.string.developer_mode)) },
                supportingContent = { Text(stringResource(R.string.developer_mode_hint)) },
                trailingContent = { WalletSwitch(checked = enabled, onCheckedChange = onToggle) },
                modifier = Modifier.clickable { onToggle(!enabled) },
            )
            if (enabled) {
                HorizontalDivider()
                WalletListItem(
                    headlineContent = { Text(stringResource(R.string.developer_max_addresses)) },
                    supportingContent = { Text(stringResource(R.string.developer_max_addresses_hint)) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val fewer = stringResource(R.string.developer_max_addresses_fewer)
                            val more = stringResource(R.string.developer_max_addresses_more)
                            WalletButton(
                                kind = ButtonKind.Text,
                                onClick = { onMaxAddresses(maxAddresses - 1) },
                                enabled = maxAddresses > 1,
                                modifier = Modifier.semantics { contentDescription = fewer },
                            ) {
                                Text("−")
                            }
                            Text(NumberFormat.getIntegerInstance().format(maxAddresses), style = MaterialTheme.typography.titleMedium)
                            WalletButton(
                                kind = ButtonKind.Text,
                                onClick = { onMaxAddresses(maxAddresses + 1) },
                                enabled = maxAddresses < DeveloperSettingsViewModel.MAX_ADDRESSES,
                                modifier = Modifier.semantics { contentDescription = more },
                            ) {
                                Text("+")
                            }
                        }
                    },
                )
                HorizontalDivider()
                if (network != null) {
                    NetworkChoice(network, onNetwork)
                    HorizontalDivider()
                }
                if (torProxy != null) {
                    TorProxy(torProxy, onTorProxy, torStatus)
                    HorizontalDivider()
                }
                if (pages.isEmpty()) {
                    Text(
                        stringResource(R.string.developer_no_pages),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                pages.forEach { page ->
                    WalletListItem(
                        headlineContent = { Text(stringResource(page.title)) },
                        supportingContent = { Text(stringResource(page.description)) },
                        modifier = Modifier.clickable { onOpenPage(page.route) },
                    )
                }
            }
        }
    }
}

/** A SOCKS proxy (`host:port`) the app uses instead of its own Tor; empty for its own. Saved as typed. */
@Composable
private fun TorProxy(saved: String, onChange: (String) -> Unit, status: String) {
    var text by remember { mutableStateOf(saved) }
    val invalid = text.isNotBlank() && SocksAddress.parse(text) == null
    WalletListItem(
        headlineContent = {
            WalletTextField(
                value = text,
                onValueChange = {
                    text = it
                    onChange(it)
                },
                label = { Text(stringResource(R.string.developer_tor_proxy)) },
                singleLine = true,
                isError = invalid,
                supportingText = {
                    Text(
                        if (invalid) stringResource(R.string.developer_tor_proxy_invalid)
                        else stringResource(R.string.developer_tor_proxy_hint)
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        supportingContent = if (status.isEmpty()) null else ({ Text(stringResource(R.string.developer_tor_status, status)) }),
    )
}

/** How requests to mints behave, to try the app on a bad connection: one chip per profile, and what it does. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkChoice(chosen: NetworkConditions.Profile, onChoose: (NetworkConditions.Profile) -> Unit) {
    WalletListItem(
        headlineContent = { Text(stringResource(R.string.developer_network)) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(networkHint(chosen)))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NetworkConditions.Profile.entries.forEach { profile ->
                        WalletFilterChip(
                            selected = profile == chosen,
                            onClick = { onChoose(profile) },
                            label = { Text(stringResource(networkName(profile))) },
                        )
                    }
                }
            }
        },
    )
}

private fun networkName(profile: NetworkConditions.Profile): Int =
    when (profile) {
        NetworkConditions.Profile.Normal -> R.string.developer_network_normal
        NetworkConditions.Profile.Slow -> R.string.developer_network_slow
        NetworkConditions.Profile.VerySlow -> R.string.developer_network_very_slow
        NetworkConditions.Profile.Flaky -> R.string.developer_network_flaky
        NetworkConditions.Profile.Offline -> R.string.developer_network_offline
    }

private fun networkHint(profile: NetworkConditions.Profile): Int =
    when (profile) {
        NetworkConditions.Profile.Normal -> R.string.developer_network_normal_hint
        NetworkConditions.Profile.Slow -> R.string.developer_network_slow_hint
        NetworkConditions.Profile.VerySlow -> R.string.developer_network_very_slow_hint
        NetworkConditions.Profile.Flaky -> R.string.developer_network_flaky_hint
        NetworkConditions.Profile.Offline -> R.string.developer_network_offline_hint
    }
