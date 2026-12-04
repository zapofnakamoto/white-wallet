package whitewallet.feature.settings

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whitewallet.brand.ui.ButtonKind
import whitewallet.core.designsystem.LoadingIndicator
import whitewallet.core.designsystem.LoadingPhase
import whitewallet.core.designsystem.MintChoiceLine
import whitewallet.core.designsystem.MintChoiceSheet
import whitewallet.core.designsystem.MintOption
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletCard
import whitewallet.core.designsystem.WalletDialog
import whitewallet.core.designsystem.WalletTextField
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.formatAmount
import whitewallet.core.designsystem.loadingPhase
import whitewallet.core.designsystem.localTime
import whitewallet.core.designsystem.recentTime
import whitewallet.core.designsystem.shortenedOnion
import whitewallet.core.model.NoteState
import whitewallet.core.wallet.AddressShare
import whitewallet.core.wallet.DerivedKey
import whitewallet.core.wallet.DiscoveryResult
import whitewallet.core.wallet.IndexHealth
import whitewallet.core.wallet.KeyProbe
import whitewallet.core.wallet.KeyScanResult
import whitewallet.core.wallet.KeySet
import whitewallet.core.wallet.KeyStatus
import whitewallet.core.wallet.RotateAllResult
import whitewallet.core.wallet.RotateResult
import whitewallet.core.wallet.SetIndexResult
import whitewallet.core.wallet.Wallet

data class DerivedKeysState(
    val hosts: List<String> = emptyList(),
    /** The account's shares on [host]: a tab each. */
    val shares: List<AddressShare> = emptyList(),
    /** The mint of the account's primary address. */
    val homeHost: String? = null,
    /** Of [hosts], those that didn't answer the last time the wallet asked. */
    val silent: Set<String> = emptySet(),
    val host: String? = null,
    /** The tab: the keys one index counts. */
    val set: KeySet = KeySet.Wallet,
    val indexes: Map<KeySet, Long> = emptyMap(),
    val keys: List<DerivedKey> = emptyList(),
    val expanded: Long? = null,
    val busy: Boolean = false,
    /** Gap limit for Scan ahead, Recheck all, Find index and the list; session only. */
    val gapLimit: Int = DEFAULT_GAP,
    /** The gap limit as typed. */
    val gapInput: String = DEFAULT_GAP.toString(),
    val health: IndexHealth? = null,
    /** The outcome of the last index action (scan ahead, recheck all, find, set). */
    val indexMessage: IndexMessage? = null,
    /** Non-null while the "Set index" dialog is open: the typed value. */
    val setIndexInput: String? = null,
    /** A rotate waiting for confirmation. */
    val rotateRequest: RotateRequest? = null,
    /** The outcome of the last rotate on this page. */
    val lastRotate: RotateOutcome? = null,
    /** The tabs are those of [host]: false until first read and while another mint's are read; then no tab is drawn. */
    val tabsLoaded: Boolean = true,
    /** The index and the keys are those of [host] and [set]: false while they are read; then neither is drawn. */
    val loaded: Boolean = true,
    /** [host]'s signing key doesn't match the pinned one: nothing is looked up there, so what would ask it is off. */
    val keyChanged: Boolean = false,
) {
    /** The tabs: the account's LUD-26 chains and shares. */
    val sets: List<KeySet>
        get() = listOf(KeySet.Wallet, KeySet.Change) + shares.map { it.set }

    /** Keys on this tab whose note is outstanding in the wallet. */
    val rotatable: List<DerivedKey>
        get() = keys.filter { it.noteState == NoteState.Outstanding }

    /** The tab's one index: the next key the wallet will use (for addresses: where the scan starts). */
    val index: Long
        get() = indexes[set] ?: 0
}

private const val DEFAULT_GAP = 20

sealed interface IndexMessage {
    data class Scanned(val result: KeyScanResult) : IndexMessage

    data class Found(val result: DiscoveryResult) : IndexMessage

    data class Set(val result: SetIndexResult) : IndexMessage
}

sealed interface RotateRequest {
    val nextWalletIndex: Long

    data class One(val key: DerivedKey, override val nextWalletIndex: Long) : RotateRequest

    data class All(val count: Int, val totalMsat: Long, override val nextWalletIndex: Long) : RotateRequest
}

sealed interface RotateOutcome {
    data class One(val result: RotateResult) : RotateOutcome

    data class All(val result: RotateAllResult) : RotateOutcome
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class DerivedKeysViewModel @Inject constructor(private val wallet: Wallet) : ViewModel() {
    private val _state = MutableStateFlow(DerivedKeysState(tabsLoaded = false, loaded = false))
    val state: StateFlow<DerivedKeysState> = _state

    init {
        viewModelScope.launch {
            val hosts = wallet.keyHosts()
            val home = wallet.homeHost.first()
            val silent = wallet.mintsNotAnswering.first()
            _state.update { it.copy(hosts = hosts, homeHost = home, silent = silent, host = hosts.firstOrNull()) }
            reload()
        }
        // Stay in sync with changes made anywhere else (refresh, auto-rotate, claims, other screens):
        // observe the same store Home observes, re-subscribing when the mint changes.
        viewModelScope.launch {
            _state
                .map { it.host }
                .distinctUntilChanged()
                .filterNotNull()
                .flatMapLatest { wallet.keyViewChanges(it) }
                .debounce(SYNC_DEBOUNCE_MILLIS)
                .collect { reload() }
        }
        // The mint's key is compared once it is picked, so the page says up front when it doesn't match; read with the keys (reload).
        viewModelScope.launch { _state.map { it.host }.distinctUntilChanged().filterNotNull().collectLatest(wallet::checkMintKey) }
        viewModelScope.launch { wallet.mintsWithChangedKey.drop(1).collect { reload() } }
    }

    fun selectHost(host: String) = update {
        copy(host = host, expanded = null, lastRotate = null, indexMessage = null, tabsLoaded = false, loaded = false)
    }

    fun selectSet(set: KeySet) = update { copy(set = set, expanded = null, lastRotate = null, indexMessage = null, loaded = false) }

    fun toggle(index: Long) = _state.update { it.copy(expanded = if (it.expanded == index) null else index) }

    /** Accepts 1..[MAX_GAP]; the list and the action ranges follow it. */
    fun onGapInput(value: String) {
        val digits = value.filter(Char::isDigit).take(3)
        val gap = digits.toIntOrNull()?.takeIf { it in 1..MAX_GAP }
        if (gap == null) _state.update { it.copy(gapInput = digits) } else update { copy(gapInput = digits, gapLimit = gap) }
    }

    /** From the index until gap unused keys follow the last used one. A mint whose key doesn't match says so above instead. */
    fun scanAhead() = action { s, host ->
        val result = wallet.scanKeysAhead(host, s.set, s.gapLimit)
        _state.update { it.copy(indexMessage = IndexMessage.Scanned(result).takeUnless { result.keyChanged }) }
    }

    /** From 0 until gap unused keys follow the last used one (at least index + gap). */
    fun recheckAll() = action { s, host ->
        val result = wallet.recheckAllKeys(host, s.set, s.gapLimit)
        _state.update { it.copy(indexMessage = IndexMessage.Scanned(result).takeUnless { result.keyChanged }) }
    }

    fun recheck(index: Long) = action { s, host -> wallet.recheckKey(host, s.set, index) }

    fun findIndex() = action { s, host ->
        val result = wallet.findKeyIndex(host, s.set, s.gapLimit)
        _state.update { it.copy(indexMessage = IndexMessage.Found(result).takeUnless { result.keyChanged }) }
    }

    fun openSetIndex() = _state.update { it.copy(setIndexInput = it.index.toString()) }

    fun onSetIndexInput(value: String) = _state.update { it.copy(setIndexInput = value.filter(Char::isDigit).take(9)) }

    fun dismissSetIndex() = _state.update { it.copy(setIndexInput = null) }

    fun confirmSetIndex() {
        val value = _state.value.setIndexInput?.toLongOrNull() ?: return
        _state.update { it.copy(setIndexInput = null) }
        action { s, host ->
            val result = wallet.setKeyIndex(host, s.set, value)
            _state.update { it.copy(indexMessage = IndexMessage.Set(result)) }
        }
    }

    fun askRotate(index: Long) {
        val s = _state.value
        val host = s.host ?: return
        val key = s.keys.firstOrNull { it.id.index == index && it.noteState == NoteState.Outstanding } ?: return
        viewModelScope.launch {
            val next = wallet.nextWalletIndex(host)
            _state.update { it.copy(rotateRequest = RotateRequest.One(key, next)) }
        }
    }

    fun askRotateAll() {
        val s = _state.value
        val host = s.host ?: return
        val notes = s.rotatable.takeIf { it.isNotEmpty() } ?: return
        viewModelScope.launch {
            val next = wallet.nextWalletIndex(host)
            _state.update { it.copy(rotateRequest = RotateRequest.All(notes.size, notes.sumOf { k -> k.noteAmountMsat ?: 0 }, next)) }
        }
    }

    fun dismissRotate() = _state.update { it.copy(rotateRequest = null) }

    fun confirmRotate() {
        val request = _state.value.rotateRequest ?: return
        _state.update { it.copy(rotateRequest = null) }
        action { s, host ->
            val outcome =
                when (request) {
                    is RotateRequest.One -> RotateOutcome.One(wallet.rotateKey(host, s.set, request.key.id.index))
                    is RotateRequest.All -> RotateOutcome.All(wallet.rotateAllKeys(host, s.set))
                }
            _state.update { it.copy(lastRotate = outcome, expanded = null) }
        }
    }

    private fun update(change: DerivedKeysState.() -> DerivedKeysState) {
        _state.update(change)
        viewModelScope.launch { reload() }
    }

    /** Runs [block] with the state and its mint's host, unless busy or without a mint. */
    private fun action(block: suspend (DerivedKeysState, String) -> Unit) {
        val s = _state.value
        val host = s.host
        if (s.busy || host == null) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block(s, host)
            } finally {
                reload()
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun reload() {
        val s = _state.value
        val host = s.host ?: return _state.update { it.copy(tabsLoaded = true, loaded = true) }
        val indexes = wallet.keyIndexes(host)
        val shares = wallet.addressShares(host)
        val health = wallet.keyIndexHealth(host, s.set)
        val keys = wallet.derivedKeys(host, s.set, s.gapLimit)
        val keyChanged = host in wallet.mintsWithChangedKey.first()
        _state.update {
            // Another mint or tab was picked meanwhile: what was read is not what it shows; its own reload follows.
            if (it.host != host || it.set != s.set) it
            else
                it.copy(
                    indexes = indexes,
                    shares = shares,
                    keys = keys,
                    health = health,
                    keyChanged = keyChanged,
                    tabsLoaded = true,
                    loaded = true,
                )
        }
    }

    private companion object {
        const val MAX_GAP = 200

        /** A rotate-all writes many rows; reload once they settle. */
        const val SYNC_DEBOUNCE_MILLIS = 150L
    }
}

@Composable
fun DerivedKeysRoute(onBack: () -> Unit, viewModel: DerivedKeysViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DerivedKeysScreen(
        state,
        onBack,
        onHost = viewModel::selectHost,
        onSet = viewModel::selectSet,
        onToggle = viewModel::toggle,
        onRecheck = viewModel::recheck,
        index =
            IndexActions(
                onScanAhead = viewModel::scanAhead,
                onRecheckAll = viewModel::recheckAll,
                onFind = viewModel::findIndex,
                onGapInput = viewModel::onGapInput,
                onOpenSet = viewModel::openSetIndex,
                onSetInput = viewModel::onSetIndexInput,
                onConfirmSet = viewModel::confirmSetIndex,
                onDismissSet = viewModel::dismissSetIndex,
            ),
        rotate = RotateActions(viewModel::askRotate, viewModel::askRotateAll, viewModel::confirmRotate, viewModel::dismissRotate),
    )
}

/** Whose keys are shown: "Keys on mint.example.com · Change", the mint picker as on Receive, once there is another to pick. */
@Composable
private fun KeysMintLine(state: DerivedKeysState, host: String, onHost: (String) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val home = host == state.homeHost
    MintChoiceLine(
        stringResource(if (home) R.string.keys_on_home else R.string.keys_on, shortenedOnion(host)),
        { picking = true }.takeIf { state.hosts.size > 1 },
        Modifier.padding(horizontal = 16.dp),
    )
    if (picking) {
        MintChoiceSheet(
            title = stringResource(R.string.keys_on_title),
            options =
                state.hosts.map {
                    val isHome = it == state.homeHost
                    MintOption(it, isHome, stringResource(R.string.keys_home_detail).takeIf { isHome }, answering = it !in state.silent)
                },
            selected = host,
            onSelect = { picked ->
                picking = false
                picked?.let(onHost)
            },
            onDismiss = { picking = false },
        )
    }
}

/** Developer page: the active account's derived note keys (public `Q`/`cp1` only), local indexes and lookups. */
@Composable
fun DerivedKeysScreen(
    state: DerivedKeysState,
    onBack: () -> Unit,
    onHost: (String) -> Unit,
    onSet: (KeySet) -> Unit,
    onToggle: (Long) -> Unit,
    onRecheck: (Long) -> Unit,
    index: IndexActions,
    rotate: RotateActions,
) {
    Scaffold(topBar = { WalletTopBar(stringResource(R.string.keys_title), onBack) }) { padding ->
        val tabs = loadingPhase(loading = !state.tabsLoaded)
        val keys = loadingPhase(loading = !state.loaded)
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            state.host?.let { host -> item { KeysMintLine(state, host, onHost) } }
            // Read from the phone (a moment): no tabs before the mint's shares are known, no keys before they are this tab's.
            if (tabs != LoadingPhase.Content) {
                if (tabs == LoadingPhase.Indicator) item { LoadingIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
                return@LazyColumn
            }
            item {
                PrimaryScrollableTabRow(selectedTabIndex = state.sets.indexOf(state.set).coerceAtLeast(0), edgePadding = 0.dp) {
                    state.sets.forEach { set ->
                        Tab(
                            selected = state.set == set,
                            onClick = { onSet(set) },
                            text = {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(keySetLabel(set))
                                    state.shares
                                        .firstOrNull { it.set == set }
                                        ?.address
                                        ?.let {
                                            Text(it, style = MaterialTheme.typography.labelSmall)
                                        }
                                }
                            },
                        )
                    }
                }
            }
            if (keys != LoadingPhase.Content) {
                if (keys == LoadingPhase.Indicator) item { LoadingIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
                return@LazyColumn
            }
            item { IndexCard(state, rotate.onAskAll, index) }
            if (state.host == null) item { Text(stringResource(R.string.keys_no_mint), modifier = Modifier.padding(16.dp)) }
            items(state.keys, key = { it.id.index }) { key ->
                KeyRow(
                    key,
                    expanded = state.expanded == key.id.index,
                    busy = state.busy,
                    keyChanged = state.keyChanged,
                    onToggle = { onToggle(key.id.index) },
                    onRecheck = { onRecheck(key.id.index) },
                    onRotate = { rotate.onAsk(key.id.index) },
                )
                HorizontalDivider()
            }
        }
    }
    state.rotateRequest?.let { RotateDialog(it, rotate.onConfirm, rotate.onDismiss) }
    state.setIndexInput?.let { SetIndexDialog(it, (state.health?.highestUsed ?: -1) + 1, index) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IndexCard(state: DerivedKeysState, onRotateAll: () -> Unit, index: IndexActions) {
    val n = state.index
    WalletCard(Modifier.fillMaxWidth().padding(16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.keys_index, n), style = MaterialTheme.typography.titleLarge)
                    state.host?.let { Text(shortenedOnion(it), style = MaterialTheme.typography.bodySmall) }
                }
                WalletTextField(
                    value = state.gapInput,
                    onValueChange = index.onGapInput,
                    label = { Text(stringResource(R.string.keys_gap_limit)) },
                    isError = state.gapInput.toIntOrNull()?.let { it !in 1..200 } ?: true,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(120.dp),
                )
            }
            state.health?.let { HealthText(it) }
            if (state.keyChanged) {
                Text(
                    stringResource(DesignR.string.mint_key_changed, shortenedOnion(state.host.orEmpty())),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.indexMessage?.let { IndexMessageText(it) }
            state.lastRotate?.let { RotateOutcomeText(it) }
            val enabled = !state.busy && state.host != null
            // What would ask the mint: nothing is asked of one whose key doesn't match.
            val asks = enabled && !state.keyChanged
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WalletButton(kind = ButtonKind.Secondary, onClick = index.onScanAhead, enabled = asks) {
                    Text(stringResource(R.string.keys_scan_ahead, n))
                }
                WalletButton(kind = ButtonKind.Secondary, onClick = index.onRecheckAll, enabled = asks) {
                    Text(stringResource(R.string.keys_recheck_all))
                }
                WalletButton(kind = ButtonKind.Secondary, onClick = index.onFind, enabled = asks) {
                    Text(stringResource(R.string.keys_find_index))
                }
                WalletButton(kind = ButtonKind.Secondary, onClick = index.onOpenSet, enabled = enabled) {
                    Text(stringResource(R.string.keys_set_index))
                }
                if (state.rotatable.isNotEmpty()) {
                    WalletButton(kind = ButtonKind.Secondary, onClick = onRotateAll, enabled = asks) {
                        Text(stringResource(R.string.keys_renew_all, state.rotatable.size))
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthText(health: IndexHealth) {
    val verified =
        health.lastVerifiedAtMillis?.let { stringResource(R.string.keys_verified_at, localTime(it, TIME_SKELETON)) }
            ?: stringResource(R.string.keys_not_verified)
    Text(verified, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (health.behind) {
        Text(
            stringResource(R.string.keys_behind, health.highestUsed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun IndexMessageText(message: IndexMessage) {
    val (text, error) =
        when (message) {
            is IndexMessage.Scanned ->
                message.result.let { r ->
                    val line = stringResource(R.string.keys_scanned, r.from, r.until - 1, r.outstanding, r.imported, r.indexAfter)
                    (r.stoppedEarly?.let { line + "\n" + stringResource(R.string.keys_scan_stopped, it) } ?: line) to
                        (r.stoppedEarly != null)
                }
            is IndexMessage.Found ->
                message.result.let { r ->
                    r.stoppedEarly?.let { stringResource(R.string.keys_scan_stopped, it) to true }
                        ?: (stringResource(R.string.keys_found, r.next, r.checked, r.imported) to false)
                }
            is IndexMessage.Set ->
                when (val r = message.result) {
                    is SetIndexResult.Applied -> stringResource(R.string.keys_set_applied, r.index) to false
                    is SetIndexResult.BelowFloor -> stringResource(R.string.keys_set_below, r.floor) to true
                }
        }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

/** What the index controls can ask for. */
class IndexActions(
    val onScanAhead: () -> Unit,
    val onRecheckAll: () -> Unit,
    val onFind: () -> Unit,
    val onGapInput: (String) -> Unit,
    val onOpenSet: () -> Unit,
    val onSetInput: (String) -> Unit,
    val onConfirmSet: () -> Unit,
    val onDismissSet: () -> Unit,
)

@Composable
private fun SetIndexDialog(input: String, floor: Long, actions: IndexActions) {
    val value = input.toLongOrNull()
    WalletDialog(
        onDismissRequest = actions.onDismissSet,
        title = { Text(stringResource(R.string.keys_set_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.keys_set_body, floor))
                WalletTextField(
                    value = input,
                    onValueChange = actions.onSetInput,
                    label = { Text(stringResource(R.string.keys_set_field)) },
                    isError = value != null && value < floor,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            WalletButton(kind = ButtonKind.Text, onClick = actions.onConfirmSet, enabled = value != null && value >= floor) {
                Text(stringResource(R.string.keys_set_apply))
            }
        },
        dismissButton = {
            WalletButton(kind = ButtonKind.Text, onClick = actions.onDismissSet) { Text(stringResource(DesignR.string.cancel)) }
        },
    )
}

/** What the rotate controls can ask for. */
class RotateActions(val onAsk: (Long) -> Unit, val onAskAll: () -> Unit, val onConfirm: () -> Unit, val onDismiss: () -> Unit)

@Composable
private fun RotateDialog(request: RotateRequest, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val (title, body) =
        when (request) {
            is RotateRequest.One ->
                stringResource(R.string.keys_renew_title) to
                    stringResource(
                        R.string.keys_renew_body,
                        formatAmount(request.key.noteAmountMsat ?: 0),
                        request.key.id.index,
                        keySetLabel(request.key.id.set),
                        request.nextWalletIndex,
                    )
            is RotateRequest.All ->
                stringResource(R.string.keys_renew_all_title, request.count) to
                    stringResource(R.string.keys_renew_all_body, formatAmount(request.totalMsat), request.nextWalletIndex)
        }
    WalletDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { WalletButton(kind = ButtonKind.Text, onClick = onConfirm) { Text(stringResource(R.string.keys_renew)) } },
        dismissButton = { WalletButton(kind = ButtonKind.Text, onClick = onDismiss) { Text(stringResource(DesignR.string.cancel)) } },
    )
}

@Composable
private fun RotateOutcomeText(outcome: RotateOutcome) {
    val (text, error) =
        when (outcome) {
            is RotateOutcome.One ->
                when (val r = outcome.result) {
                    is RotateResult.Rotated ->
                        stringResource(R.string.keys_renewed, formatAmount(r.amountMsat), r.fromIndex, r.toIndex) to false
                    is RotateResult.Failed -> stringResource(R.string.keys_renew_failed, r.reason.orEmpty()) to true
                    RotateResult.Pending -> stringResource(R.string.keys_renew_pending) to false
                    is RotateResult.NotRotatable -> stringResource(R.string.keys_renew_not_possible, r.reason) to true
                }
            is RotateOutcome.All ->
                outcome.result.let { r ->
                    val summary = stringResource(R.string.keys_renewed_all, r.rotated, formatAmount(r.totalMsat), r.failed, r.pending)
                    (r.stoppedEarly?.let { summary + "\n" + stringResource(R.string.keys_scan_stopped, it) } ?: summary) to
                        (r.failed > 0 || r.stoppedEarly != null)
                }
        }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun KeyRow(
    key: DerivedKey,
    expanded: Boolean,
    busy: Boolean,
    keyChanged: Boolean,
    onToggle: () -> Unit,
    onRecheck: () -> Unit,
    onRotate: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("#${key.id.index}", fontFamily = FontFamily.Monospace, modifier = Modifier.width(48.dp))
            Text(key.cp1.take(10) + "…" + key.cp1.takeLast(6), fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
            StatusText(key.status)
        }
        Text(
            statusHint(key.status, key.id.set),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        (key.failure ?: key.probe?.takeIf { it is KeyProbe.Refused })?.let {
            Text(lookupText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (expanded) {
            Text("Q   ${key.q}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Text(key.cp1, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            if (key.failure == null || key.probe != null) Text(lookupText(key.probe), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val asks = !busy && !keyChanged
                WalletButton(kind = ButtonKind.Text, onClick = onRecheck, enabled = asks) {
                    Text(stringResource(DesignR.string.check_again))
                }
                if (key.noteState == NoteState.Outstanding) {
                    WalletButton(kind = ButtonKind.Text, onClick = onRotate, enabled = asks) { Text(stringResource(R.string.keys_renew)) }
                }
                WalletButton(
                    kind = ButtonKind.Text,
                    onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("cp1", key.cp1))) } },
                ) {
                    Text(stringResource(R.string.logs_copy))
                }
            }
        }
    }
}

@Composable
private fun StatusText(status: KeyStatus) {
    val (text, color) =
        when (status) {
            is KeyStatus.Funded -> formatAmount(status.amountMsat) to MaterialTheme.colorScheme.primary
            KeyStatus.Confirming -> stringResource(R.string.keys_status_confirming) to MaterialTheme.colorScheme.secondary
            KeyStatus.Spent -> stringResource(R.string.keys_status_spent) to MaterialTheme.colorScheme.tertiary
            KeyStatus.Skipped -> stringResource(R.string.keys_status_skipped) to MaterialTheme.colorScheme.onSurfaceVariant
            KeyStatus.HandedOut -> stringResource(R.string.keys_status_handed_out) to MaterialTheme.colorScheme.onSurfaceVariant
            KeyStatus.Next -> stringResource(R.string.keys_status_next) to MaterialTheme.colorScheme.primary
            KeyStatus.Free -> stringResource(R.string.keys_status_free) to MaterialTheme.colorScheme.onSurfaceVariant
        }
    Text(text, color = color, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun statusHint(status: KeyStatus, set: KeySet): String =
    stringResource(
        when (status) {
            is KeyStatus.Funded -> R.string.keys_hint_funded
            KeyStatus.Confirming -> R.string.keys_hint_confirming
            KeyStatus.Spent -> R.string.keys_hint_spent
            KeyStatus.Skipped -> R.string.keys_hint_skipped
            KeyStatus.HandedOut -> R.string.keys_hint_handed_out
            KeyStatus.Next -> if (set is KeySet.Share) R.string.keys_hint_next_address else R.string.keys_hint_next
            KeyStatus.Free -> R.string.keys_hint_free
        }
    )

/** What the mint said at the last lookup this session. */
@Composable
private fun lookupText(probe: KeyProbe?): String {
    if (probe == null) return stringResource(R.string.keys_lookup_none)
    val time = checkedAt(probe.checkedAtMillis)
    val answer =
        when (probe) {
            is KeyProbe.Outstanding ->
                stringResource(
                    R.string.keys_detail_outstanding,
                    formatAmount(probe.amountMsat),
                    stringResource(if (probe.certified) R.string.keys_certified else R.string.keys_uncertified),
                ) + if (probe.imported) " · " + stringResource(R.string.keys_imported) else ""
            is KeyProbe.Spent -> stringResource(R.string.keys_status_spent)
            is KeyProbe.Unused -> stringResource(R.string.keys_lookup_unused)
            is KeyProbe.Refused -> stringResource(R.string.keys_lookup_refused, probe.reason.orEmpty())
            is KeyProbe.Failed -> stringResource(R.string.keys_lookup_failed, probe.reason)
        }
    return stringResource(R.string.keys_lookup, answer, time)
}

/** Time of day for today's lookups; date and time for older (saved) ones. */
private fun checkedAt(millis: Long): String = recentTime(millis)

@Composable
private fun keySetLabel(set: KeySet): String =
    when (set) {
        KeySet.Wallet -> stringResource(R.string.keys_purpose_wallet)
        KeySet.Change -> stringResource(R.string.keys_purpose_change)
        is KeySet.Share -> stringResource(R.string.keys_address_number, set.n + 1)
    }

private const val TIME_SKELETON = "jm"
