package whitewallet.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import whitewallet.brand.WalletStatus
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.ButtonKind
import whitewallet.core.designsystem.HostText
import whitewallet.core.designsystem.KeyChangedCard
import whitewallet.core.designsystem.PrimaryButton
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.ScreenColumn
import whitewallet.core.designsystem.SuccessAction
import whitewallet.core.designsystem.SuccessScreen
import whitewallet.core.designsystem.TorLine
import whitewallet.core.designsystem.TorOnlyAddressWarning
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletDialog
import whitewallet.core.designsystem.WalletLinearProgress
import whitewallet.core.designsystem.WalletMintMark
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.formatAmount
import whitewallet.core.designsystem.pageLoaded
import whitewallet.core.model.TorNote
import whitewallet.core.wallet.MintPreview
import whitewallet.core.wallet.MintRefusal
import whitewallet.core.wallet.OnboardResult
import whitewallet.core.wallet.ScanProgress

/**
 * Adding a mint: in a wallet's setup ([setup]), from the main screen or from Settings → Mints. Pick it, see what it is (nothing saved yet),
 * add it while the wallet looks for what its phrase holds there, then see what was found. [onFinish] says where to go on.
 */
@Composable
fun AddMintRoute(setup: Boolean, onFinish: (AddMintFinish) -> Unit, viewModel: AddMintViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) { viewModel.init(setup) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.finish) { state.finish?.let(onFinish) }
    AddMintScreen(
        // The title is the route's from the first frame, before the view model knows it.
        if (state.loaded) state else state.copy(setup = setup),
        AddMintActions(
            onBack = viewModel::back,
            mint = MintActions(viewModel::onMintSelected, viewModel::onCustomHostChange),
            onNext = viewModel::next,
            onAdd = viewModel::add,
            onAcceptKey = viewModel::acceptKey,
            onCheckAgain = viewModel::checkAgain,
            onTryAgain = viewModel::tryAgain,
            onCancel = viewModel::cancel,
            onDone = viewModel::done,
            onSkip = viewModel::skip,
            onAbandon = viewModel::abandon,
            onKeep = viewModel::keepSetup,
        ),
    )
}

class AddMintActions(
    val onBack: () -> Unit = {},
    val mint: MintActions = MintActions({}, {}),
    val onNext: () -> Unit = {},
    val onAdd: () -> Unit = {},
    val onAcceptKey: (String) -> Unit = {},
    val onCheckAgain: () -> Unit = {},
    val onTryAgain: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onDone: () -> Unit = {},
    val onSkip: () -> Unit = {},
    val onAbandon: () -> Unit = {},
    val onKeep: () -> Unit = {},
)

@Composable
fun AddMintScreen(state: AddMintState, actions: AddMintActions) {
    BackHandler(enabled = state.step != AddMintStep.Adding) { actions.onBack() }
    if (state.confirmAbandon) AbandonDialog(actions)
    val title =
        stringResource(
            when (state.step) {
                AddMintStep.Adding -> R.string.add_mint_adding_title
                AddMintStep.Result ->
                    when {
                        // Only a scan that stopped is an error of the restore; a mint that wasn't added leaves the flow where it was.
                        state.failed != null && state.kept -> R.string.scan_mint_unfinished
                        state.failed != null -> if (state.setup) R.string.add_mint_setup_title else R.string.add_mint_title
                        // A setup isn't done with its mint: the title says what is, and the button leads on.
                        state.setup && !state.keyAccepted -> R.string.mint_added_title
                        else -> R.string.add_mint_done_title
                    }
                AddMintStep.Pick,
                AddMintStep.Info -> if (state.setup) R.string.add_mint_setup_title else R.string.add_mint_title
            }
        )
    // A failure that added nothing goes back to the pick from here too.
    val failedOnly = state.step == AddMintStep.Result && state.failed != null && !state.kept
    val back = actions.onBack.takeIf { state.step == AddMintStep.Pick || state.step == AddMintStep.Info || failedOnly }
    // Outside a setup, a mint added (or its new key used) ends on the success screen; the setup goes on to its address instead.
    val success = state.step == AddMintStep.Result && state.failed == null && !state.setup
    Scaffold(topBar = { WalletTopBar(if (success) stringResource(R.string.add_mint_title) else title, back) }) { padding ->
        // Before the mints to pick from are known (a moment): only the title, so the page doesn't show one thing and then another.
        if (!pageLoaded(state.loaded, Modifier.padding(padding))) return@Scaffold
        if (success && state.keyAccepted) return@Scaffold KeyAcceptedContent(state, actions, Modifier.padding(padding))
        if (success) return@Scaffold MintAddedContent(state, actions, Modifier.padding(padding))
        ScreenColumn(Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            when (state.step) {
                AddMintStep.Pick -> PickContent(state, actions)
                AddMintStep.Info -> state.preview?.let { InfoContent(it, state, actions) }
                AddMintStep.Adding -> AddingContent(state.progress)
                AddMintStep.Result -> ResultContent(state, actions)
            }
        }
    }
}

@Composable
private fun PickContent(state: AddMintState, actions: AddMintActions) {
    Text(stringResource(if (state.setup) R.string.add_mint_setup_body else R.string.add_mint_body), textAlign = TextAlign.Center)
    if (state.showMintPicker) MintPicker(state.mintOptions, state.selectedMint, state.customHost, state.busy, actions.mint, state.problems)
    else Text(state.host, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    state.error?.let { error ->
        Text(
            when (error) {
                AddMintError.NotAllowed -> stringResource(R.string.add_mint_error_not_allowed)
                AddMintError.Unreachable -> stringResource(R.string.add_mint_error_unreachable)
                is AddMintError.Invalid -> mintRefusalText(error.refusal, error.mintReason, state.host)
                is AddMintError.WithoutKey ->
                    stringResource(if (error.asked) R.string.add_mint_pick_without_key else R.string.add_mint_key_unanswered, error.host)
            },
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
    }
    if (state.torOnly) Text(stringResource(DesignR.string.tor_only), textAlign = TextAlign.Center)
    // Going on is this step's way to try again: it starts Tor again.
    if (state.tor != null) {
        TorLine(state.tor, onRetry = null)
        // The first start of all downloads Tor's view of the network: its percentage stands still for a long while.
        if (state.tor is TorNote.Connecting) Hint(stringResource(DesignR.string.tor_first_connection))
    } else if (state.offline) Text(stringResource(R.string.add_mint_offline), textAlign = TextAlign.Center)
    PrimaryButton(stringResource(R.string.add_mint_next), actions.onNext, enabled = state.canNext, busy = state.busy)
    if (state.canSkip) {
        WalletButton(kind = ButtonKind.Text, onClick = actions.onSkip, enabled = !state.busy) {
            Text(stringResource(R.string.onboarding_skip_mint))
        }
        Hint(stringResource(R.string.onboarding_skip_mint_hint))
    }
}

/** What the mint says about itself, before anything is saved: the user decides here. */
@Composable
private fun InfoContent(preview: MintPreview.Ready, state: AddMintState, actions: AddMintActions) {
    // As the mint will show in its lists, its registered name bolder: where a look-alike host shows best.
    WalletMintMark(preview.host, home = state.becomesHome, size = 40.dp)
    HostText(
        preview.host,
        style = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center),
    )
    preview.description?.let { Text(it, textAlign = TextAlign.Center) }
    // The wallet has it with another key: that is all there is to decide here, and leaving decides nothing.
    if (preview.keyDiffers) {
        KeyChangedCard(preview.host, preview.knownKey, preview.signingKey, actions.onAcceptKey.takeUnless { state.busy })
        return WalletButton(kind = ButtonKind.Text, onClick = actions.onBack) { Text(stringResource(R.string.add_mint_other)) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        InfoRow(stringResource(R.string.add_mint_fees), fees(preview.feeBaseMsat, preview.feePpm))
        InfoRow(
            stringResource(R.string.add_mint_limits),
            stringResource(R.string.add_mint_limits_value, formatAmount(preview.minSendableMsat), formatAmount(preview.maxSendableMsat)),
        )
        InfoRow(
            stringResource(R.string.add_mint_address_fee),
            preview.addressFeeMsat?.let { formatAmount(it) } ?: stringResource(R.string.add_mint_address_free),
        )
        InfoRow(stringResource(R.string.add_mint_key), preview.signingKey?.let(::shortKey) ?: stringResource(R.string.add_mint_key_none))
    }
    // No mint is added without the signing key the user saw: it is asked again, in case the key is back.
    if (preview.signingKey == null) {
        Text(
            if (preview.keyAnswered) stringResource(R.string.onboarding_error_mint_without_key)
            else stringResource(R.string.add_mint_key_unanswered, preview.host),
            textAlign = TextAlign.Center,
        )
        if (state.tor != null) TorLine(state.tor, onRetry = null)
        else if (state.offline) Text(stringResource(R.string.add_mint_offline), textAlign = TextAlign.Center)
        PrimaryButton(stringResource(DesignR.string.check_again), actions.onCheckAgain, enabled = !state.offline, busy = state.busy)
        return WalletButton(kind = ButtonKind.Text, onClick = actions.onBack, enabled = !state.busy) {
            Text(stringResource(R.string.add_mint_other))
        }
    }
    if (preview.knownKey != null || preview.host in state.known) Hint(stringResource(R.string.add_mint_known))
    // Chosen as home, its Lightning address is where others pay.
    if (state.becomesHome) TorOnlyAddressWarning(preview.host)
    Hint(stringResource(R.string.onboarding_mint_custody))
    PrimaryButton(stringResource(if (state.setup) R.string.add_mint_use else R.string.add_mint_add), actions.onAdd)
    WalletButton(kind = ButtonKind.Text, onClick = actions.onBack) { Text(stringResource(R.string.add_mint_other)) }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun fees(baseMsat: Long?, ppm: Long?): String {
    if (baseMsat == null && ppm == null) return stringResource(R.string.add_mint_fees_unknown)
    val percent = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }.format((ppm ?: 0) / 10_000.0)
    return stringResource(R.string.add_mint_fees_value, formatAmount(baseMsat ?: 0), percent)
}

private fun shortKey(key: String): String = if (key.length <= 20) key else "${key.take(8)}…${key.takeLast(8)}"

/** While the scan looks: per account, how many keys it looked up and what it found so far. */
@Composable
private fun AddingContent(progress: ScanProgress?) {
    Text(stringResource(R.string.add_mint_adding_body), textAlign = TextAlign.Center)
    WalletLinearProgress(Modifier.fillMaxWidth())
    if (progress?.mintAskedToWait == true) Text(stringResource(R.string.scan_mint_asked_to_wait), textAlign = TextAlign.Center)
    ScanAccounts(progress)
}

/**
 * A scan's accounts so far: how many keys it looked up for each and what it found. [empty] says an account is through with nothing found:
 * "Nothing" on a mint just added, "Nothing new" where the account may hold money already.
 */
@Composable
internal fun ScanAccounts(progress: ScanProgress?, @StringRes empty: Int = R.string.add_mint_account_empty) {
    progress?.accounts?.forEach { account ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.add_mint_account, account.index + 1), style = MaterialTheme.typography.titleSmall)
                Text(
                    pluralStringResource(R.plurals.add_mint_keys_checked, account.keysChecked, account.keysChecked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                if (account.foundMsat > 0) formatAmount(account.foundMsat)
                else stringResource(if (account.done) empty else R.string.add_mint_account_looking),
                color = if (account.foundMsat > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResultContent(state: AddMintState, actions: AddMintActions) {
    val failed = state.failed
    when {
        state.keyAccepted ->
            Text(stringResource(DesignR.string.mint_key_accepted, state.preview?.host.orEmpty()), textAlign = TextAlign.Center)
        failed != null -> {
            Text(
                when {
                    state.keyChanged -> stringResource(R.string.add_mint_failed_key)
                    state.withoutSigningKey -> stringResource(R.string.onboarding_error_mint_without_key)
                    // The scan stopped: the mint is added, and what was found stays.
                    state.kept -> stringResource(R.string.add_mint_failed_body)
                    failed is OnboardResult.MintInvalid -> mintRefusalText(failed.refusal, failed.mintReason, state.host)
                    else -> stringResource(R.string.add_mint_error_unreachable)
                },
                textAlign = TextAlign.Center,
            )
            if (state.found.isNotEmpty()) Hint(stringResource(R.string.add_mint_failed_kept, formatAmount(state.foundMsat)))
        }
        state.progress == null -> Text(stringResource(R.string.add_mint_added_body), textAlign = TextAlign.Center)
        state.found.isEmpty() -> Text(stringResource(R.string.add_mint_found_none), textAlign = TextAlign.Center)
        else -> {
            Text(
                stringResource(R.string.add_mint_found_total, formatAmount(state.foundMsat)),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(pluralStringResource(R.plurals.add_mint_found_accounts, state.found.size, state.found.size), textAlign = TextAlign.Center)
            FoundAccountRows(state.found)
        }
    }
    when {
        failed == null -> PrimaryButton(stringResource(if (state.setup) R.string.add_mint_next else DesignR.string.done), actions.onDone)
        // The mint is added, only its scan stopped: again right here, or later from the main screen.
        state.kept -> {
            PrimaryButton(stringResource(DesignR.string.try_again), actions.onAdd)
            WalletButton(kind = ButtonKind.Text, onClick = actions.onDone) { Text(stringResource(R.string.add_mint_later)) }
        }
        // Nothing was added: again, or out of here (in a setup, to another mint; the pick can give the setup up).
        else -> {
            PrimaryButton(stringResource(DesignR.string.try_again), actions.onTryAgain)
            if (state.setup)
                WalletButton(kind = ButtonKind.Text, onClick = actions.onDone) { Text(stringResource(R.string.add_mint_other)) }
            else WalletButton(kind = ButtonKind.Text, onClick = actions.onCancel) { Text(stringResource(DesignR.string.cancel)) }
        }
    }
}

/**
 * Why a mint can't be used, in the user's words: the mint's own (often English) only where it gave them for a refusal, never the app's name
 * for the reason.
 */
@Composable
internal fun mintRefusalText(refusal: MintRefusal, mintReason: String?, host: String): String =
    when (refusal) {
        MintRefusal.NotAHost -> stringResource(R.string.add_mint_error_not_a_host)
        MintRefusal.NotAMint -> stringResource(R.string.add_mint_error_invalid)
        MintRefusal.KeyChanged -> stringResource(DesignR.string.mint_key_changed, host)
        MintRefusal.WithoutSigningKey -> stringResource(R.string.onboarding_error_mint_without_key)
        MintRefusal.Refused ->
            mintReason?.let { stringResource(R.string.onboarding_error_mint, it) } ?: stringResource(R.string.onboarding_error_mint_plain)
        // States the screens don't offer: nothing more to say than that it can't be used.
        MintRefusal.NoAccount,
        MintRefusal.NoMint,
        MintRefusal.AlreadyHome -> stringResource(R.string.onboarding_error_mint_plain)
    }

@Composable
internal fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)

/** Giving a setup up removes the wallet from this phone; its money stays with the recovery phrase. */
@Composable
private fun AbandonDialog(actions: AddMintActions) {
    WalletDialog(
        onDismissRequest = actions.onKeep,
        title = { Text(stringResource(R.string.setup_abandon_title)) },
        text = { Text(stringResource(R.string.setup_abandon_body)) },
        confirmButton = {
            WalletButton(kind = ButtonKind.Text, onClick = actions.onAbandon) { Text(stringResource(R.string.setup_abandon_confirm)) }
        },
        dismissButton = {
            WalletButton(kind = ButtonKind.Text, onClick = actions.onKeep) { Text(stringResource(R.string.setup_abandon_keep)) }
        },
    )
}

/** The mint is added (outside a setup): what the wallet's phrase held there, on the success screen. */
@Composable
private fun MintAddedContent(state: AddMintState, actions: AddMintActions, modifier: Modifier) {
    SuccessScreen(
        anchor = Anchor.MintAdded,
        status = WalletStatus.Done(state.foundMsat),
        title = stringResource(R.string.mint_added_title),
        done = SuccessAction(stringResource(DesignR.string.done), actions.onDone),
        modifier = modifier,
        // The title says the mint is added; below only what the phrase held there: how much and where, or that it held nothing.
        lines =
            when {
                state.progress == null -> emptyList()
                state.found.isEmpty() -> listOf(stringResource(R.string.scan_result_none))
                else ->
                    listOfNotNull(
                        stringResource(R.string.add_mint_found_total, formatAmount(state.foundMsat)),
                        state.found.singleOrNull()?.name,
                    )
            },
        content = { if (state.found.size > 1) FoundAccountRows(state.found) },
    )
}

/** The mint known before now uses the new signing key the user accepted here (outside a setup): nothing was scanned, so no amount. */
@Composable
private fun KeyAcceptedContent(state: AddMintState, actions: AddMintActions, modifier: Modifier) {
    SuccessScreen(
        anchor = Anchor.MintKeyAccepted,
        status = WalletStatus.Done(0),
        title = stringResource(DesignR.string.mint_key_accepted_title),
        done = SuccessAction(stringResource(DesignR.string.done), actions.onDone),
        modifier = modifier,
        lines = listOf(stringResource(DesignR.string.mint_key_accepted, state.preview?.host.orEmpty())),
    )
}

/** Each account the wallet's phrase held money for at the mint, with how much. */
@Composable
private fun FoundAccountRows(found: List<FoundAccount>) {
    found.forEach { account ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(account.name)
            Text(formatAmount(account.amountMsat), color = MaterialTheme.colorScheme.primary)
        }
    }
}
