package whitewallet.feature.claim

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import whitewallet.brand.ProblemKind
import whitewallet.brand.WalletStatus
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.ButtonKind
import whitewallet.brand.ui.NoteFacePlace
import whitewallet.brand.ui.NoteFaceSize
import whitewallet.brand.ui.NoteStatus
import whitewallet.brand.ui.walletColors
import whitewallet.core.designsystem.MintChoiceLine
import whitewallet.core.designsystem.MintChoiceSheet
import whitewallet.core.designsystem.MintOption
import whitewallet.core.designsystem.PrimaryButton
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.ResultScreen
import whitewallet.core.designsystem.ResultTone
import whitewallet.core.designsystem.ScreenColumn
import whitewallet.core.designsystem.SecureScreen
import whitewallet.core.designsystem.SuccessAction
import whitewallet.core.designsystem.SuccessScreen
import whitewallet.core.designsystem.TorLine
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletCard
import whitewallet.core.designsystem.WalletNoteFace
import whitewallet.core.designsystem.WalletTextField
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.formatAmount
import whitewallet.core.designsystem.pageLoaded
import whitewallet.core.designsystem.recentTime
import whitewallet.core.designsystem.shortenedOnion
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.UnclaimedReason
import whitewallet.core.scanner.QrScanner
import whitewallet.core.wallet.ClaimFailure
import whitewallet.core.wallet.ClaimPreview
import whitewallet.core.wallet.ClaimResult
import whitewallet.core.wallet.MeltProblem
import whitewallet.core.wallet.PayProblem
import whitewallet.core.wallet.ReclaimResult

@Composable
fun ClaimRoute(onBack: () -> Unit, onPay: (String) -> Unit = {}, viewModel: ClaimViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Something to pay rather than a note: Send takes it.
    LaunchedEffect(state.pay) {
        state.pay?.let {
            onPay(it)
            viewModel.payOpened()
        }
    }
    BackHandler(enabled = state.scanning) { viewModel.stopScan() }
    // The field holds a bearer link: no screenshots, no Recents thumbnail.
    SecureScreen {
        ClaimScreen(
            state,
            onBack,
            onInputChange = viewModel::onInputChange,
            onCheck = viewModel::check,
            onClaim = viewModel::claim,
            onStartScan = viewModel::startScan,
            onScanned = viewModel::onScanned,
            onStopScan = viewModel::stopScan,
            onKeep = viewModel::keep,
            onTakeBack = viewModel::takeBack,
            onFaucet = viewModel::noteFromFaucet,
            onFaucetWithdraw = viewModel::withdrawLinkFromFaucet,
            melt = MeltActions(viewModel::melt, viewModel::askLink, viewModel::meltInto, viewModel::keepForLightning),
        )
    }
}

@Composable
fun ClaimScreen(
    state: ClaimState,
    onBack: () -> Unit,
    onInputChange: (String) -> Unit,
    onCheck: () -> Unit,
    onClaim: () -> Unit,
    onStartScan: () -> Unit = {},
    onScanned: (String) -> Unit = {},
    onStopScan: () -> Unit = {},
    onKeep: () -> Unit = {},
    onTakeBack: () -> Unit = {},
    /** Developer: have the regtest faucet make a note on this local mint. */
    onFaucet: (String) -> Unit = {},
    /** Developer: have the regtest faucet make a plain withdraw link, received over Lightning. */
    onFaucetWithdraw: () -> Unit = {},
    melt: MeltActions = MeltActions(),
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // A link received over Lightning isn't claimed as a note: its own title, here and on its result.
    val overLightning = state.preview is ClaimPreview.Melt
    val title = if (overLightning) R.string.claim_title_lightning else R.string.claim_title
    Scaffold(topBar = { WalletTopBar(stringResource(title), onBack) }) { padding ->
        if (!pageLoaded(state.loaded, Modifier.padding(padding))) return@Scaffold
        // A link from outside being asked what it is: nothing else until it is known, here or in Send.
        if (state.opening) {
            ScreenColumn(Modifier.padding(padding)) { Text(stringResource(R.string.claim_opening), textAlign = TextAlign.Center) }
            return@Scaffold
        }
        // The money is in: the success screen, as a payment received. Kept, waiting or refused stays a result below.
        (state.result as? ClaimResult.Claimed)?.let { claimed ->
            SuccessScreen(
                anchor = Anchor.NoteClaimed,
                status = WalletStatus.PaymentReceived(claimed.amountMsat),
                title = stringResource(if (overLightning) R.string.claim_received_title else R.string.claim_success_title),
                amountMsat = claimed.amountMsat,
                done = SuccessAction(stringResource(DesignR.string.done), onBack),
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        (state.takenBack as? ReclaimResult.Reclaimed)?.let { reclaimed ->
            SuccessScreen(
                anchor = Anchor.NoteTakenBack,
                status = WalletStatus.Done(reclaimed.amountMsat),
                title = stringResource(DesignR.string.take_back_done_title),
                amountMsat = reclaimed.amountMsat,
                done = SuccessAction(stringResource(DesignR.string.done), onBack),
                modifier = Modifier.padding(padding),
                lines = listOf(stringResource(DesignR.string.own_claim_done)),
            )
            return@Scaffold
        }
        // Anything else it ended in: on the same layout, as a problem or a wait.
        (state.result ?: state.takenBack)?.let {
            val outcome =
                state.result?.let { result -> claimOutcome(result, overLightning, keepForLightning = state.preview !is ClaimPreview.Melt) }
                    ?: takeBackOutcome(checkNotNull(state.takenBack))
            ResultScreen(
                outcome.tone,
                Anchor.ClaimResult,
                outcome.status,
                outcome.title,
                done = SuccessAction(stringResource(DesignR.string.done), onBack),
                modifier = Modifier.padding(padding),
                more =
                    when {
                        outcome.receiveOverLightning -> SuccessAction(stringResource(R.string.claim_melt_receive), onCheck)
                        // Claiming one's own note again, as on its page.
                        state.takenBack is ReclaimResult.Failed -> SuccessAction(stringResource(DesignR.string.try_again), onTakeBack)
                        else -> null
                    },
                lines = outcome.lines,
            )
            return@Scaffold
        }
        ScreenColumn(Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState())) {
            if (state.scanning) {
                Text(stringResource(R.string.claim_scan_hint), textAlign = TextAlign.Center)
                QrScanner(onScanned = onScanned, modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.large))
                WalletButton(kind = ButtonKind.Text, onClick = onStopScan) { Text(stringResource(DesignR.string.cancel)) }
                return@ScreenColumn
            }
            // Once checked, the link is one line: the note below is what counts. Editing it opens it up again.
            var editing by remember { mutableStateOf(false) }
            val compact = state.preview != null && !editing
            WalletTextField(
                value = state.input,
                onValueChange = onInputChange,
                label = { Text(stringResource(R.string.claim_input)) },
                minLines = if (compact) 1 else 3,
                maxLines = if (compact) 1 else Int.MAX_VALUE,
                enabled = !state.busy,
                modifier = Modifier.fillMaxWidth().onFocusChanged { editing = it.isFocused },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                WalletButton(kind = ButtonKind.Secondary, onClick = onStartScan, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                    Text(stringResource(DesignR.string.scan_qr))
                }
                WalletButton(
                    kind = ButtonKind.Secondary,
                    onClick = {
                        scope.launch {
                            val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                            if (!text.isNullOrBlank()) onScanned(text)
                        }
                    },
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(DesignR.string.paste))
                }
            }
            // What is checked or claimed waits for Tor, and goes on by itself; each step's own button tries again once Tor failed.
            state.tor?.let { TorLine(it, onRetry = null) }

            when (val preview = state.preview) {
                is ClaimPreview.Ready -> {
                    ReadyCard(preview, state)
                    PrimaryButton(stringResource(R.string.claim_action, formatAmount(preview.amountMsat)), onClaim, busy = state.busy)
                }
                is ClaimPreview.Keepable -> {
                    KeepCard(preview, state.phoneOffline)
                    PrimaryButton(stringResource(R.string.claim_keep), onKeep, busy = state.busy)
                }
                is ClaimPreview.Melt -> MeltSection(preview, state, melt, onCheck)
                // The user's own note: taken back, as on its note screen, never claimed.
                is ClaimPreview.OwnShared ->
                    if (preview.reachable) {
                        OwnCard(preview)
                        PrimaryButton(
                            stringResource(R.string.claim_take_back, formatAmount(preview.amountMsat)),
                            onTakeBack,
                            busy = state.busy,
                        )
                    } else {
                        Text(
                            stringResource(if (state.phoneOffline) R.string.claim_own_phone_offline else R.string.claim_own_offline),
                            textAlign = TextAlign.Center,
                        )
                        PrimaryButton(stringResource(R.string.claim_check), onCheck, enabled = state.input.isNotBlank(), busy = state.busy)
                    }
                ClaimPreview.AlreadyInWallet,
                ClaimPreview.AlreadySpent,
                is ClaimPreview.Invalid,
                is ClaimPreview.MintRefused,
                ClaimPreview.NotSpendable,
                ClaimPreview.OfflineLink,
                is ClaimPreview.PayLink,
                null -> {
                    preview?.let { Text(previewMessage(it), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
                    PrimaryButton(stringResource(R.string.claim_check), onCheck, enabled = state.input.isNotBlank(), busy = state.busy)
                    FaucetButtons(state, onFaucet, onFaucetWithdraw)
                }
            }
        }
    }
}

/**
 * Developer mode in a debug build: the regtest faucet makes a note on a local mint, as `regtest.sh note` would, or a plain withdraw link of
 * its own (received over Lightning), and it is checked here.
 */
@Composable
private fun FaucetButtons(state: ClaimState, onFaucet: (String) -> Unit, onWithdraw: () -> Unit) {
    if (state.faucetMints.isEmpty()) return
    val enabled = !state.busy && !state.faucet.busy
    state.faucetMints.forEach { mint ->
        WalletButton(kind = ButtonKind.Secondary, onClick = { onFaucet(mint) }, enabled = enabled) {
            Text(stringResource(R.string.regtest_note, formatAmount(FAUCET_SATS * 1_000), mint))
        }
    }
    WalletButton(kind = ButtonKind.Secondary, onClick = onWithdraw, enabled = enabled) {
        Text(stringResource(R.string.regtest_withdraw_link, formatAmount(FAUCET_SATS * 1_000)))
    }
    state.faucet.error?.let {
        Text(
            stringResource(R.string.regtest_note_failed, it),
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ReadyCard(preview: ClaimPreview.Ready, state: ClaimState) {
    WalletCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            WalletNoteFace(
                size = NoteFaceSize.Large,
                preview.amountMsat,
                modifier = Modifier.fillMaxWidth(),
                status = if (preview.certified) NoteStatus.Ready else NoteStatus.Uncertified,
                certified = preview.certified,
                mint = preview.link.host,
                trusted = preview.trusted,
                place = NoteFacePlace.Claim,
                // In the colour its mint's notes have on the notes view, once it is claimed.
                colors = MaterialTheme.walletColors.note(homeMint = preview.link.host == state.home),
                host = preview.link.host,
            )
            Text(
                stringResource(if (preview.isOwnMint) R.string.claim_home_mint else R.string.claim_mint, preview.link.host),
                style = MaterialTheme.typography.bodyMedium,
            )
            // Trust is the user's own list (Settings → Mints), by signing key; nothing is blocked either way.
            Text(
                stringResource(if (preview.trusted) R.string.claim_trusted else R.string.claim_not_trusted),
                style = MaterialTheme.typography.bodySmall,
                color = if (preview.trusted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // A certified amount is the normal case and says nothing; only one that can't be verified needs the user.
            if (!preview.certified) {
                Text(
                    stringResource(R.string.claim_not_certified),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (!preview.isOwnMint)
                Text(stringResource(R.string.claim_other_mint, preview.link.host), style = MaterialTheme.typography.bodySmall)
            if (preview.hasOtherPaths)
                Text(
                    stringResource(R.string.claim_other_paths),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            Text(stringResource(R.string.claim_bearer_warning), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** What a link received over Lightning can ask for (see [ClaimPreview.Melt]). */
class MeltActions(
    val melt: () -> Unit = {},
    val ask: () -> Unit = {},
    val into: (String) -> Unit = {},
    val keep: () -> Unit = {},
)

/**
 * A link received over Lightning: why it isn't kept at its own mint, what it pays and about what arrives, into which mint; or what's
 * missing for that: a mint to receive into, what the link pays (asked of its service with the link, once the user agrees), or an amount the
 * mint takes.
 */
@Composable
private fun MeltSection(preview: ClaimPreview.Melt, state: ClaimState, actions: MeltActions, onCheck: () -> Unit) {
    val host = preview.link.host
    WalletCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (preview.problem == null) preview.expectedMsat?.let { Text(formatAmount(it), style = MaterialTheme.typography.titleLarge) }
            Text(meltReason(preview.reason, host), style = MaterialTheme.typography.bodyMedium)
            val target = preview.target
            val amount = preview.amountMsat
            when {
                preview.problem == MeltProblem.NoMint -> Text(stringResource(R.string.claim_melt_no_mint))
                target == null -> Text(stringResource(R.string.claim_melt_pick))
                amount == null -> Text(stringResource(R.string.claim_melt_ask_hint, host), style = MaterialTheme.typography.bodySmall)
                preview.problem == MeltProblem.OutOfRange ->
                    Text(
                        stringResource(
                            R.string.claim_melt_out_of_range,
                            formatAmount(amount),
                            target,
                            formatAmount(preview.acceptMinMsat),
                            formatAmount(preview.acceptMaxMsat),
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                preview.problem == MeltProblem.MintUnreachable ->
                    Text(
                        stringResource(
                            if (state.overTor) DesignR.string.mint_no_answer_over_tor else DesignR.string.mint_not_answering,
                            shortenedOnion(target),
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                else ->
                    Text(stringResource(R.string.claim_melt_pays, host, formatAmount(amount), formatAmount(preview.expectedMsat ?: amount)))
            }
        }
    }
    val target = preview.target
    // Without a home mint the picker opens at once: there is nothing to receive into until one is picked.
    var picking by rememberSaveable(target == null) { mutableStateOf(target == null && preview.problem != MeltProblem.NoMint) }
    if (preview.problem != MeltProblem.NoMint) {
        // "Into mint.example.com · Change", as on Receive; also when that mint doesn't take it, so another can be tried.
        if (target != null)
            MintChoiceLine(
                stringResource(
                    if (target == state.home) R.string.claim_melt_into_home else R.string.claim_melt_into,
                    shortenedOnion(target),
                ),
                { picking = true }.takeIf { preview.mints.size > 1 && !state.busy },
            )
        if (picking)
            IntoSheet(preview, state, onDismiss = { picking = false }) { host ->
                picking = false
                if (host != target) actions.into(host)
            }
    }
    when {
        preview.problem == MeltProblem.NoMint ->
            if (preview.link.note != null) PrimaryButton(stringResource(R.string.claim_keep_for_later), actions.keep, busy = state.busy)
        target == null ->
            WalletButton(kind = ButtonKind.Secondary, onClick = { picking = true }, enabled = !state.busy) {
                Text(stringResource(DesignR.string.mint_choice_choose))
            }
        preview.amountMsat == null ->
            PrimaryButton(stringResource(R.string.claim_melt_ask, preview.link.host), actions.ask, busy = state.busy)
        preview.problem != null -> PrimaryButton(stringResource(R.string.claim_check), onCheck, busy = state.busy)
        else ->
            PrimaryButton(
                stringResource(R.string.claim_melt_action, formatAmount(preview.expectedMsat ?: preview.amountMsat ?: 0)),
                actions.melt,
                busy = state.busy,
            )
    }
}

/** The mint picker for which of the account's mints a link received over Lightning goes into; the picked one is checked then. */
@Composable
private fun IntoSheet(preview: ClaimPreview.Melt, state: ClaimState, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    MintChoiceSheet(
        title = stringResource(R.string.claim_melt_into_title),
        options =
            preview.mints.map { host ->
                val changed = host in state.keyChanged
                MintOption(
                    host,
                    host == state.home,
                    stringResource(R.string.claim_melt_into_home_detail).takeIf { host == state.home && !changed },
                    enabled = !changed,
                    keyChanged = changed,
                    answering = host !in state.silent,
                )
            },
        selected = preview.target,
        onSelect = { host -> host?.let(onSelect) },
        onDismiss = onDismiss,
    )
}

/** Why a link from [host] is received over Lightning rather than kept at its own mint ([reason] null: there is no note in it). */
@Composable
private fun meltReason(reason: UnclaimedReason?, host: String): String =
    when (reason) {
        null -> stringResource(R.string.claim_melt_plain, host)
        UnclaimedReason.NoSigningKey -> stringResource(R.string.claim_melt_no_signing_key, host)
        // Only those above make a note Lightning only.
        UnclaimedReason.NotANote,
        UnclaimedReason.Refused,
        UnclaimedReason.Unreachable,
        UnclaimedReason.ByUser,
        UnclaimedReason.Spent -> stringResource(R.string.claim_melt_not_a_note, host)
    }

/** The user's own note, handed out and not claimed yet. */
@Composable
private fun OwnCard(preview: ClaimPreview.OwnShared) {
    WalletCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            WalletNoteFace(
                size = NoteFaceSize.Large,
                preview.amountMsat,
                modifier = Modifier.fillMaxWidth(),
                status = NoteStatus.Waiting,
                certified = preview.certified,
                place = NoteFacePlace.Claim,
                host = preview.host,
            )
            Text(stringResource(R.string.claim_own_shared), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * A note that can't be claimed now: why, what it is worth as far as known, and what keeping it means. Its mint couldn't be reached: the
 * phone is [offline], or there was no answer.
 */
@Composable
private fun KeepCard(preview: ClaimPreview.Keepable, offline: Boolean) {
    WalletCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val amount =
                when (preview) {
                    // Its mint isn't asked, as offline: what the link's certificate proves, else what the link says.
                    is ClaimPreview.Offline ->
                        preview.certifiedMsat?.let { formatAmount(it) }
                            ?: preview.declaredMsat?.let { stringResource(R.string.claim_amount_declared, formatAmount(it)) }
                    is ClaimPreview.KeyChanged ->
                        preview.certifiedMsat?.let { formatAmount(it) }
                            ?: preview.link.declaredAmountMsat?.let { stringResource(R.string.claim_amount_declared, formatAmount(it)) }
                    is ClaimPreview.Locked ->
                        preview.amountMsat?.let { formatAmount(it) }
                            ?: preview.link.declaredAmountMsat?.let { stringResource(R.string.claim_amount_declared, formatAmount(it)) }
                }
            amount?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
            Text(
                when (preview) {
                    is ClaimPreview.Offline -> stringResource(if (offline) R.string.claim_offline else R.string.claim_unreachable)
                    is ClaimPreview.Locked ->
                        preview.untilMillis?.let { stringResource(R.string.claim_locked_until, recentTime(it)) }
                            ?: stringResource(R.string.claim_locked_for, lockDuration(preview.forSeconds ?: 0))
                    is ClaimPreview.KeyChanged -> stringResource(R.string.claim_key_changed, shortenedOnion(preview.host))
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(stringResource(R.string.claim_kept_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** A wait in the largest whole unit that doesn't understate it: minutes, hours or days, rounded up. */
@Composable
private fun lockDuration(seconds: Long): String {
    val minutes = (seconds + 59) / 60
    val hours = (minutes + 59) / 60
    val days = (hours + 23) / 24
    return when {
        hours >= 24 -> pluralStringResource(R.plurals.claim_duration_days, days.toInt(), days)
        minutes >= 60 -> pluralStringResource(R.plurals.claim_duration_hours, hours.toInt(), hours)
        else -> pluralStringResource(R.plurals.claim_duration_minutes, minutes.toInt(), minutes)
    }
}

@Composable
private fun previewMessage(preview: ClaimPreview): String =
    when (preview) {
        is ClaimPreview.Invalid -> stringResource(R.string.claim_invalid, preview.reason)
        is ClaimPreview.MintRefused ->
            listOfNotNull(
                    stringResource(R.string.claim_mint_refused),
                    preview.reason?.let { stringResource(DesignR.string.mint_message, it) },
                )
                .joinToString("\n")
        ClaimPreview.OfflineLink -> stringResource(R.string.claim_offline_link)
        ClaimPreview.AlreadySpent -> stringResource(R.string.claim_spent)
        ClaimPreview.AlreadyInWallet -> stringResource(R.string.claim_in_wallet)
        ClaimPreview.NotSpendable -> stringResource(R.string.claim_not_spendable)
        is ClaimPreview.Ready,
        is ClaimPreview.Keepable,
        is ClaimPreview.Melt,
        is ClaimPreview.PayLink,
        is ClaimPreview.OwnShared -> ""
    }

/** How a claim or a take back ended, when not on the success screen: its picture, title, lines and whether Lightning can still help. */
private class Outcome(
    val tone: ResultTone,
    val status: WalletStatus,
    val title: String,
    val lines: List<String>,
    val receiveOverLightning: Boolean = false,
)

/** The mint's own words, if it gave any (often English), under the app's: never in place of them. */
@Composable
private fun mintWords(reason: String?): List<String> = listOfNotNull(reason?.let { stringResource(DesignR.string.mint_message, it) })

@Composable
private fun claimOutcome(result: ClaimResult, overLightning: Boolean, keepForLightning: Boolean): Outcome {
    val problem = WalletStatus.Problem(ProblemKind.Other)
    return when (result) {
        is ClaimResult.Claimed -> error("on the success screen")
        is ClaimResult.Failed ->
            when {
                overLightning ->
                    Outcome(ResultTone.Problem, problem, stringResource(R.string.claim_nothing_received), mintWords(result.reason))
                result.outcome == ClaimFailure.Spent ->
                    Outcome(
                        ResultTone.Problem,
                        problem,
                        stringResource(R.string.claim_spent),
                        listOf(stringResource(R.string.claim_nothing_added)) + mintWords(result.reason),
                    )
                // Kept and tried again: a wait, not a failure.
                result.outcome == ClaimFailure.Retrying ->
                    Outcome(
                        ResultTone.Waiting,
                        WalletStatus.None,
                        stringResource(DesignR.string.not_claimed_yet_title),
                        listOf(stringResource(R.string.claim_retry_hint)) + mintWords(result.reason),
                    )
                else ->
                    Outcome(
                        ResultTone.Problem,
                        problem,
                        stringResource(R.string.claim_failed_plain),
                        listOf(stringResource(R.string.claim_nothing_added)) + mintWords(result.reason),
                    )
            }
        ClaimResult.Pending ->
            Outcome(
                ResultTone.Waiting,
                WalletStatus.None,
                stringResource(DesignR.string.no_answer_title),
                listOf(stringResource(DesignR.string.no_answer_hint)),
            )
        is ClaimResult.Kept -> {
            val note = result.note
            val lockedUntil = note.lockedUntilMillis
            val why =
                when {
                    note.state == ReceivedState.Locked && lockedUntil != null ->
                        stringResource(R.string.claim_kept_until, recentTime(lockedUntil))
                    note.state == ReceivedState.Locked -> stringResource(R.string.claim_kept_locked)
                    note.state == ReceivedState.KeyChanged -> stringResource(R.string.claim_kept_key_changed)
                    // Kept from a melt the account had no mint for: received over Lightning once it has one.
                    note.state == ReceivedState.LightningOnly && overLightning -> stringResource(R.string.claim_kept_for_lightning)
                    // Its mint can't keep it: why, and that Lightning can still bring it in.
                    note.state == ReceivedState.LightningOnly -> meltReason(note.unclaimedReason, note.host)
                    else -> stringResource(R.string.claim_kept)
                }
            Outcome(
                ResultTone.Waiting,
                WalletStatus.None,
                stringResource(R.string.claim_kept_title),
                listOf(why, stringResource(R.string.claim_kept_hint)),
                receiveOverLightning = note.state == ReceivedState.LightningOnly && keepForLightning,
            )
        }
    }
}

/** How claiming one's own handed-out note ended, when not on the success screen: in the same words as on the note's page. */
@Composable
private fun takeBackOutcome(result: ReclaimResult): Outcome {
    val problem = WalletStatus.Problem(ProblemKind.Other)
    return when (result) {
        is ReclaimResult.Reclaimed -> error("on the success screen")
        ReclaimResult.Pending ->
            Outcome(
                ResultTone.Waiting,
                WalletStatus.None,
                stringResource(DesignR.string.no_answer_title),
                listOf(stringResource(DesignR.string.own_claim_no_answer_hint)),
            )
        ReclaimResult.AlreadySpent -> Outcome(ResultTone.Problem, problem, stringResource(DesignR.string.own_claim_too_late), emptyList())
        ReclaimResult.WhenKnown ->
            Outcome(
                ResultTone.Waiting,
                WalletStatus.None,
                stringResource(DesignR.string.not_claimed_yet_title),
                listOf(stringResource(DesignR.string.note_take_back_when_known)),
            )
        is ReclaimResult.Failed ->
            Outcome(
                ResultTone.Problem,
                problem,
                stringResource(DesignR.string.take_back_failed),
                listOfNotNull(ownClaimReason(result.problem, result.mintMessage)) + mintWords(result.mintMessage),
            )
    }
}

/**
 * Why claiming one's own note didn't happen, where the app knows: no connection, or a key that doesn't match. A refusal is the mint's to
 * say.
 */
@Composable
private fun ownClaimReason(problem: PayProblem, mintMessage: String?): String? =
    when (problem) {
        PayProblem.Unreachable -> stringResource(DesignR.string.couldnt_connect)
        PayProblem.KeyChanged -> stringResource(DesignR.string.mint_key_changed_nothing_sent)
        // The mint's own words, if any, say why: else the app says it.
        PayProblem.Refused -> if (mintMessage == null) stringResource(DesignR.string.own_claim_refused) else null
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
        PayProblem.OwnMintInvoice,
        PayProblem.InvoiceUsed,
        PayProblem.PaymentFailed -> null
    }
