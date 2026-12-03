package whitewallet.feature.home

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whitewallet.brand.MaintenanceStep
import whitewallet.brand.WalletStatus
import whitewallet.brand.WalletTask
import whitewallet.brand.ui.ActivityType
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.ButtonKind
import whitewallet.brand.ui.MoneyDirection
import whitewallet.brand.ui.NavigationItem
import whitewallet.brand.ui.Page
import whitewallet.brand.ui.Tone
import whitewallet.brand.ui.walletColors
import whitewallet.core.designsystem.AccountActions
import whitewallet.core.designsystem.AccountSwitcher
import whitewallet.core.designsystem.AttentionCard
import whitewallet.core.designsystem.BrandBody
import whitewallet.core.designsystem.BrandDecoration
import whitewallet.core.designsystem.BrandTitle
import whitewallet.core.designsystem.CountingAmountText
import whitewallet.core.designsystem.EmptyState
import whitewallet.core.designsystem.HostText
import whitewallet.core.designsystem.LastFigure
import whitewallet.core.designsystem.LoadingIndicator
import whitewallet.core.designsystem.LoadingPhase
import whitewallet.core.designsystem.MintKeyWarning
import whitewallet.core.designsystem.PrimaryButton
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.ReceivedNoteActions
import whitewallet.core.designsystem.ReceivedNoteRow
import whitewallet.core.designsystem.ReleaseNotesSheet
import whitewallet.core.designsystem.TorLine
import whitewallet.core.designsystem.TorStatusIcon
import whitewallet.core.designsystem.WalletAccountButton
import whitewallet.core.designsystem.WalletActivityIcon
import whitewallet.core.designsystem.WalletButton
import whitewallet.core.designsystem.WalletCard
import whitewallet.core.designsystem.WalletCircularProgress
import whitewallet.core.designsystem.WalletFilterChip
import whitewallet.core.designsystem.WalletListItem
import whitewallet.core.designsystem.WalletMintMark
import whitewallet.core.designsystem.WalletNavigationBar
import whitewallet.core.designsystem.WalletSheet
import whitewallet.core.designsystem.WalletSnackbarHost
import whitewallet.core.designsystem.WalletStatusScope
import whitewallet.core.designsystem.WalletTopBar
import whitewallet.core.designsystem.WithReleaseBadge
import whitewallet.core.designsystem.formatAmount
import whitewallet.core.designsystem.loadingPhase
import whitewallet.core.designsystem.needsUser
import whitewallet.core.designsystem.recentTime
import whitewallet.core.designsystem.shortenedOnion
import whitewallet.core.designsystem.waitsFor
import whitewallet.core.model.AccountChoice
import whitewallet.core.model.AccountSummary
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.TorStatus
import whitewallet.core.wallet.AccountMint
import whitewallet.core.wallet.HistoryFilterOption
import whitewallet.core.wallet.MaintenanceNotice
import whitewallet.core.wallet.sentNoteId

@Composable
fun HomeRoute(
    appName: String,
    onReceive: () -> Unit,
    onSettings: () -> Unit,
    onBackup: () -> Unit,
    /** Opens Settings → Wallets, where wallets and accounts are added, renamed and removed. */
    onManageWallets: () -> Unit,
    onMoveFunds: () -> Unit,
    /** Null until sending exists; the Send button shows disabled. */
    onSend: (() -> Unit)? = null,
    /** Opens Send, paying from the mint given (a mint's row under the balance). */
    onSendFrom: (String) -> Unit = {},
    /** Opens Receive, on the mint given. */
    onReceiveOn: (String) -> Unit = {},
    /** Opens a sent note (its QR code while nobody has claimed it). */
    onOpenNote: (String) -> Unit = {},
    /** Opens a mint's details (from the changed-signing-key warning). */
    onOpenMint: (String) -> Unit = {},
    /** The Notes tab, if the brand shows one. */
    notesTab: NotesTabSlot? = null,
    /** Opens the notes view's page of what needs the user, where the notes view is a page of its own (no tab); null without one. */
    onOpenNotesAttention: (() -> Unit)? = null,
    /** The brand's own pages, in the top bar's menu. */
    menu: List<HomeMenuItem> = emptyList(),
    /** Scan any QR code: a note to claim or something to pay. Null hides the button. */
    onScan: (() -> Unit)? = null,
    /** Opens where a mint is added, for a wallet without one. */
    onAddMint: () -> Unit = {},
    /** Opens the scan of the wallet's mints, started, while one wasn't looked through. */
    onScanMints: () -> Unit = {},
    /** Opens the account's mints (Account → Your mints). */
    onOpenMints: () -> Unit = {},
    /** Opens Security, where "Connect through Tor" is: the top bar's Tor mark. */
    onOpenTor: () -> Unit = {},
    /** Opens a link in Claim (a received note only Lightning can bring in). */
    onClaim: (String) -> Unit = {},
    /** A link from outside (a deep link, shared text, an NFC tag) that the app can't use: said once, then [onUnreadableLinkShown]. */
    unreadableLink: Boolean = false,
    onUnreadableLinkShown: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
    releaseNotes: ReleaseNotesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val unseenNotes by releaseNotes.unseen.collectAsStateWithLifecycle()
    if (unseenNotes.isNotEmpty()) ReleaseNotesSheet(unseenNotes, onDone = releaseNotes::seen, onDismiss = releaseNotes::dismissed)
    LifecycleResumeEffect(viewModel) {
        viewModel.setVisible(true)
        onPauseOrDispose { viewModel.setVisible(false) }
    }
    HomeScreen(
        appName,
        state,
        history = { viewModel.history.collectAsStateWithLifecycle().value?.of(state.activeAccountId) },
        onSend,
        onReceive,
        onRefresh = viewModel::refresh,
        onSettings,
        onBackup,
        onDismissBackup = viewModel::dismissBackupPrompt,
        accountActions = AccountActions(viewModel::switchAccount, onManageWallets, onMoveFunds),
        onOpenNote,
        onToggleBalance = viewModel::toggleBalanceHidden,
        onOpenMint,
        notesTab,
        menu,
        onOpenNotesAttention = onOpenNotesAttention,
        mintRow = MintRowActions(onSendFrom, onReceiveOn),
        onNoticeShown = viewModel::noticeShown,
        onRecheckUnknown = viewModel::recheckUnknown,
        onUnknownCheckShown = viewModel::unknownCheckShown,
        received =
            ReceivedNoteActions(
                remove = viewModel::removeReceived,
                archive = viewModel::archiveReceived,
                receive = { id -> viewModel.receiveReceived(id, onClaim) },
            ),
        onScan = onScan,
        onAddMint = onAddMint,
        onScanMints = onScanMints,
        onOpenMints = onOpenMints,
        onOpenTor = onOpenTor,
        unreadableLink = unreadableLink,
        onUnreadableLinkShown = onUnreadableLinkShown,
    )
}

/**
 * Tor's state in the top bar, the onion as on Security ([TorStatusIcon]); read aloud with its state, and, where only mints reachable only
 * through Tor use it ([everything] false), with that.
 */
@Composable
private fun TorMark(status: TorStatus, everything: Boolean, onClick: () -> Unit) {
    val description =
        when (status) {
            TorStatus.Ready -> R.string.home_tor_mark_ready
            is TorStatus.Starting -> R.string.home_tor_mark_starting
            TorStatus.Off -> R.string.home_tor_mark_off
            TorStatus.Failed -> R.string.home_tor_mark_failed
        }
    // Read out: only mints reachable only through Tor use it, where the switch is off (the same onion either way; Security says more).
    val label =
        if (everything) stringResource(description) else stringResource(R.string.home_tor_mark_mints_only, stringResource(description))
    IconButton(onClick = onClick) { TorStatusIcon(status, label) }
}

/** An entry of the top bar's menu: a page of the brand's own. */
class HomeMenuItem(@StringRes val title: Int, val onClick: () -> Unit)

/**
 * The Notes tab, supplied by the app (the notes view lives in its own module): its content and its own refresh (asking the mints about
 * every note).
 */
class NotesTabSlot(
    val refreshing: Boolean,
    val onRefresh: () -> Unit,
    val content: @Composable () -> Unit,
    /** Opens the tab's page of what needs the user (Home's alerts about notes and mints lead there). */
    val onOpenAttention: () -> Unit = {},
)

private enum class HomeTab {
    Wallet,
    Notes,
    History,
}

/** Tabs in a bottom bar: the wallet (balance, Send, Receive), the notes (if the brand shows them) and the history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    appName: String,
    state: HomeState,
    /** The account's history, newest first; null until read. Asked only while History is shown. */
    history: @Composable () -> List<Activity>?,
    onSend: (() -> Unit)?,
    onReceive: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onBackup: () -> Unit,
    onDismissBackup: () -> Unit,
    accountActions: AccountActions,
    onOpenNote: (String) -> Unit = {},
    onToggleBalance: () -> Unit = {},
    onOpenMint: (String) -> Unit = {},
    notesTab: NotesTabSlot? = null,
    menu: List<HomeMenuItem> = emptyList(),
    onOpenNotesAttention: (() -> Unit)? = null,
    mintRow: MintRowActions = MintRowActions(),
    onNoticeShown: () -> Unit = {},
    onRecheckUnknown: () -> Unit = {},
    onUnknownCheckShown: () -> Unit = {},
    received: ReceivedNoteActions = ReceivedNoteActions(),
    onScan: (() -> Unit)? = null,
    onAddMint: () -> Unit = {},
    onScanMints: () -> Unit = {},
    onOpenMints: () -> Unit = {},
    unreadableLink: Boolean = false,
    onUnreadableLinkShown: () -> Unit = {},
    onOpenTor: () -> Unit = {},
) {
    var saved by rememberSaveable { mutableStateOf(HomeTab.Wallet) }
    val tab = saved.takeIf { it != HomeTab.Notes || notesTab != null } ?: HomeTab.Wallet
    var historyFilters by rememberSaveable { mutableStateOf(emptySet<HistoryFilter>()) }
    var showAccounts by remember { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    state.notice?.let { notice ->
        val message = noticeMessage(notice)
        val details = stringResource(DesignR.string.details)
        LaunchedEffect(notice) {
            val result = snackbars.showSnackbar(message, actionLabel = details, withDismissAction = false, duration = SnackbarDuration.Long)
            onNoticeShown()
            // Details: History, with note maintenance shown.
            if (result == SnackbarResult.ActionPerformed) {
                historyFilters = setOf(HistoryFilter.Maintenance)
                saved = HomeTab.History
            }
        }
    }
    state.unknownCheck?.let { check ->
        val message = unknownCheckMessage(check)
        LaunchedEffect(check) {
            snackbars.showSnackbar(message, duration = SnackbarDuration.Long)
            onUnknownCheckShown()
        }
    }
    if (unreadableLink) {
        val message = stringResource(R.string.home_link_unreadable)
        LaunchedEffect(Unit) {
            snackbars.showSnackbar(message, duration = SnackbarDuration.Long)
            onUnreadableLinkShown()
        }
    }
    // Back from History returns to the wallet before leaving the app.
    BackHandler(enabled = tab != HomeTab.Wallet) { saved = HomeTab.Wallet }
    Scaffold(
        snackbarHost = { WalletSnackbarHost(snackbars) },
        topBar = {
            val title =
                when (tab) {
                    HomeTab.Wallet -> appName
                    HomeTab.Notes -> stringResource(R.string.home_tab_notes)
                    HomeTab.History -> stringResource(R.string.home_tab_history)
                }
            val actions: @Composable () -> Unit = {
                // While the wallet uses Tor, on every tab: whether it is connected, at a glance; it opens where Tor is switched.
                state.torMark?.let { TorMark(it, everything = state.overTor, onOpenTor) }
                // Scanning is a step towards Send or Claim: a quiet icon on the wallet tab, so Send and Receive stand alone below.
                if (tab == HomeTab.Wallet && onScan != null) {
                    IconButton(onClick = onScan) { Icon(painterResource(DesignR.drawable.ic_qr_scan), stringResource(R.string.home_scan)) }
                }
                // The account in use, on every tab: its mark opens the switcher. Where it shows, it has the Refresh button's place, and
                // the page is pulled to refresh.
                val choice = AccountChoice(state.accounts, state.activeAccountId, state.walletNames, state.showAccounts)
                val account = choice.active?.takeIf { choice.shown }
                if (account == null) {
                    IconButton(onClick = notesTab?.takeIf { tab == HomeTab.Notes }?.onRefresh ?: onRefresh) {
                        Icon(painterResource(DesignR.drawable.ic_refresh), stringResource(DesignR.string.refresh))
                    }
                }
                IconButton(onClick = onSettings) {
                    Icon(painterResource(DesignR.drawable.ic_settings), stringResource(DesignR.string.settings))
                }
                WalletAccountButton(choice) { showAccounts = true }
                if (menu.isNotEmpty()) MenuButton(menu)
            }
            if (tab == HomeTab.Wallet) {
                // The wallet tab's title is the app's name, which a brand may draw as its wordmark; an alpha or beta
                // carries its badge.
                WalletTopBar(
                    title = { WithReleaseBadge(centered = false) { BrandTitle(Anchor.HomeTitle, title) { Text(title) } } },
                    onBack = null,
                    actions = actions,
                )
            } else {
                WalletTopBar(title, actions = actions)
            }
        },
        bottomBar = {
            WalletNavigationBar(
                listOfNotNull(
                    tabItem(tab == HomeTab.Wallet, DesignR.drawable.ic_wallet, R.string.home_tab_wallet) { saved = HomeTab.Wallet },
                    if (notesTab != null)
                        tabItem(tab == HomeTab.Notes, DesignR.drawable.ic_notes, R.string.home_tab_notes) { saved = HomeTab.Notes }
                    else null,
                    tabItem(tab == HomeTab.History, DesignR.drawable.ic_history, R.string.home_tab_history) { saved = HomeTab.History },
                )
            )
        },
    ) { padding ->
        val notes = notesTab?.takeIf { tab == HomeTab.Notes }
        val cover = figuresCover(state.loaded, state.task, state.refreshing)
        // The balance last drawn for the account in use: coming back from under the cover, it counts on from there.
        val lastBalance = remember(state.activeAccountId) { LastFigure() }
        val refresh = notes?.onRefresh ?: onRefresh
        val refreshLabel = stringResource(DesignR.string.refresh)
        PullToRefreshBox(
            isRefreshing = cover == null && (notes?.refreshing ?: state.refreshing),
            onRefresh = refresh,
            // Who can't pull (a screen reader, a switch) refreshes by this action.
            modifier =
                Modifier.padding(padding).fillMaxSize().semantics {
                    customActions =
                        listOf(
                            CustomAccessibilityAction(refreshLabel) {
                                refresh()
                                true
                            }
                        )
                },
        ) {
            when {
                cover is Cover.Working -> LoadingScreen(cover.task, state)
                cover == Cover.Loading -> LoadingIndicator(Modifier.fillMaxSize())
                cover == Cover.Blank -> Box(Modifier.fillMaxSize())
                else ->
                    when (tab) {
                        HomeTab.Wallet ->
                            WalletTab(
                                state,
                                onSend,
                                onReceive,
                                onAccounts = { showAccounts = true },
                                onBackup,
                                onDismissBackup,
                                onToggleBalance,
                                onOpenMint,
                                mintRow,
                                onRecheckUnknown,
                                onRefresh,
                                received,
                                onOpenIncoming = if (notesTab != null) ({ saved = HomeTab.Notes }) else null,
                                onOpenAttention =
                                    notesTab?.let { slot ->
                                        {
                                            slot.onOpenAttention()
                                            saved = HomeTab.Notes
                                        }
                                    } ?: onOpenNotesAttention,
                                onOpenShared = { saved = if (notesTab != null) HomeTab.Notes else HomeTab.History },
                                onOpenMints,
                                onAddMint,
                                onScanMints,
                                lastBalance,
                            )
                        HomeTab.Notes -> notesTab?.content?.invoke()
                        // Nothing until the history is read (an empty one would say "no payments yet").
                        HomeTab.History ->
                            history()?.let { activity ->
                                HistoryTab(
                                    activity,
                                    option = state.historyFilter,
                                    selected = historyFilters,
                                    onSelect = { historyFilters = it },
                                    onOpenNote,
                                    onReceive,
                                )
                            }
                    }
            }
        }
    }
    if (showAccounts) {
        AccountSwitcher(
            accounts = state.accounts,
            activeId = state.activeAccountId,
            walletNames = state.walletNames,
            onSelect = {
                showAccounts = false
                accountActions.onSwitch(it)
            },
            onManage = {
                showAccounts = false
                accountActions.onManage()
            },
            onMove = {
                showAccounts = false
                accountActions.onMove()
            },
            onDismiss = { showAccounts = false },
        )
    }
}

@Composable
private fun MenuButton(items: List<HomeMenuItem>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(painterResource(DesignR.drawable.ic_more), stringResource(DesignR.string.more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.title)) },
                    onClick = {
                        open = false
                        item.onClick()
                    },
                )
            }
        }
    }
}

private fun tabItem(selected: Boolean, @DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) =
    NavigationItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(painterResource(icon), contentDescription = null) },
        label = { Text(stringResource(label)) },
    )

/** What Home shows over its tabs instead of their figures; null: the figures. */
private sealed interface Cover {
    /** Not read yet, or about to change before they were ever shown: nothing, for a moment. */
    data object Blank : Cover

    /** Still not read after a while: the loading indicator of every page. */
    data object Loading : Cover

    /** The wallet has worked on [task] for a while: the loading screen. */
    data class Working(val task: WalletTask) : Cover
}

/**
 * Whether Home shows its figures, by the rule of every page that loads ([loadingPhase]). Work that takes a while ([task]) covers them with
 * the loading screen, since they are about to change, and that stays for its shortest time even when the work ends sooner; quick work only
 * spins the pull-to-refresh indicator. Figures never shown yet aren't shown stale in the meantime. A cover that is up stays up through a
 * refresh that is already running ([refreshing]): opening the app slowly is one wait, not the figures between two.
 */
@Composable
private fun figuresCover(loaded: Boolean, task: WalletTask?, refreshing: Boolean): Cover? {
    var shown by remember { mutableStateOf(false) }
    var covered by remember { mutableStateOf(false) }
    // The work the loading screen is about while it stays up after the work ended.
    val last = remember { Ref<WalletTask>() }
    if (task != null) last.value = task
    val cover =
        when (loadingPhase(loading = !loaded || task != null || (covered && refreshing))) {
            LoadingPhase.Indicator -> (task ?: last.value)?.let(Cover::Working) ?: Cover.Loading
            LoadingPhase.Blank -> if (loaded && shown) null else Cover.Blank
            LoadingPhase.Content -> null
        }
    SideEffect { covered = cover is Cover.Working || cover == Cover.Loading }
    if (cover == null) {
        SideEffect {
            shown = true
            if (task == null) last.value = null
        }
    }
    return cover
}

/** What the wallet works on, in the brand's picture ([Anchor.Loading]) and in words, instead of the figures. */
@Composable
private fun LoadingScreen(task: WalletTask, state: HomeState) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            // Scrollable, so the pull-to-refresh box around it gets the gestures it expects.
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            WalletStatusScope(WalletStatus.Working(task)) {
                BrandDecoration(Anchor.Loading) {
                    val checking = task as? WalletTask.CheckingNotes
                    WalletCircularProgress(
                        Modifier.size(56.dp),
                        progress = checking?.let { { it.checked.toFloat() / it.total.coerceAtLeast(1) } },
                    )
                }
            }
            Text(
                workingText(task, state),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** What [task] is, in the user's language; maintenance the brand doesn't show (notes, mints) is updating the balance. */
@Composable
private fun workingText(task: WalletTask, state: HomeState): String {
    val maintaining = task as? WalletTask.Maintaining
    state.strategyText
        ?.takeIf { maintaining != null && state.notesVisible }
        ?.let {
            return stringResource(it)
        }
    val words =
        when {
            task is WalletTask.CheckingNotes ->
                return pluralStringResource(R.plurals.home_working_checking_notes, task.total, task.checked + 1, task.total)
            maintaining == null || !state.notesVisible -> R.string.home_working_updating
            else ->
                when (maintaining.step) {
                    MaintenanceStep.Combining -> R.string.home_working_combining
                    MaintenanceStep.Splitting -> R.string.home_working_splitting
                    MaintenanceStep.MovingHome -> R.string.home_working_moving_home
                }
        }
    return stringResource(words)
}

/** The active account's wallet and name, as one line: the wallet by the name the user gave it, else its number. */
@Composable
private fun accountInWallet(state: HomeState, active: AccountSummary): String {
    val wallet = state.walletNames[active.account.walletId] ?: stringResource(DesignR.string.accounts_wallet, state.activeWalletNumber)
    return stringResource(DesignR.string.account_in_wallet, wallet, active.account.name)
}

/** Balance and the two actions, centred; notices only when something needs the user. */
@Composable
private fun WalletTab(
    state: HomeState,
    onSend: (() -> Unit)?,
    onReceive: () -> Unit,
    onAccounts: () -> Unit,
    onBackup: () -> Unit,
    onDismissBackup: () -> Unit,
    onToggleBalance: () -> Unit,
    onOpenMint: (String) -> Unit,
    mintRow: MintRowActions,
    onRecheckUnknown: () -> Unit,
    onRefresh: () -> Unit,
    received: ReceivedNoteActions,
    /** Opens the notes view, where received notes and those a mint doesn't know are listed too; null without one. */
    onOpenIncoming: (() -> Unit)?,
    /** Opens the notes view's page of what needs the user; null without a notes view (each card then keeps its own action). */
    onOpenAttention: (() -> Unit)?,
    /** Opens where the notes handed out are listed, each leading to its QR code and to taking it back. */
    onOpenShared: () -> Unit,
    /** Opens the account's mints, all of them, for those without a row here. */
    onOpenMints: () -> Unit,
    onAddMint: () -> Unit,
    onScanMints: () -> Unit,
    /** The balance last drawn, kept while the tab is covered or away. */
    lastBalance: LastFigure,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Alerts are pinned to the top, one at a time, the most important; the others are counted, never hidden without a word.
            // The balance stays in the middle of the screen below them: as much room under it as the alerts take above, while it fits.
            val alerts = state.alerts
            var otherAlerts by rememberSaveable { mutableStateOf(false) }
            var alertsHeight by remember { mutableStateOf(0.dp) }
            val density = LocalDensity.current
            @Composable
            fun Alert(alert: HomeAlert) =
                when (alert) {
                    is HomeAlert.KeyChanged,
                    is HomeAlert.UnknownNotes,
                    is HomeAlert.MintNotAnswering,
                    is HomeAlert.MintsNotAnswering -> NotesAlert(alert, state, onOpenAttention, onOpenMint, onRecheckUnknown, onRefresh)
                    HomeAlert.AddMint -> AddMintPrompt(onAddMint)
                    HomeAlert.Backup -> BackupPrompt(onBackup, onDismissBackup)
                    HomeAlert.Scan -> ScanPrompt(onScanMints)
                }
            Column(
                Modifier.fillMaxWidth().onSizeChanged { alertsHeight = with(density) { it.height.toDp() } },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                alerts.firstOrNull()?.let { Alert(it) }
                if (alerts.size > 1) {
                    Text(
                        pluralStringResource(R.plurals.home_alerts_more, alerts.size - 1, alerts.size - 1),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { otherAlerts = true }.padding(8.dp),
                    )
                }
            }
            // The others open in a sheet over Home: the balance stays where it is. It closes by itself once they're dealt with.
            val hasOthers = alerts.size > 1
            LaunchedEffect(hasOthers) { if (!hasOthers) otherAlerts = false }
            if (otherAlerts && hasOthers) {
                WalletSheet(onDismissRequest = { otherAlerts = false }) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        alerts.drop(1).forEach { Alert(it) }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            WalletStatusScope(state.status) { BrandDecoration(Anchor.HomeHeader) }
            // With several wallets, an account's name alone doesn't say whose money this is: the wallet is named too.
            if (state.showAccounts && state.walletCount > 1) {
                state.activeAccount?.let {
                    Text(
                        accountInWallet(state, it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.clickable(onClick = onAccounts),
                    )
                }
            }
            // Counts to a new balance after a refresh or a payment, also from the one shown before the wallet covered it to update;
            // another account's is drawn at once.
            CountingAmountText(
                state.balanceMsat,
                hidden = state.balanceHidden,
                onToggleHidden = onToggleBalance,
                of = state.activeAccountId,
                last = lastBalance,
            )
            // Received but not claimed yet: next to the balance, never in it.
            if (state.received.any { it.isPending }) {
                Text(
                    if (state.balanceHidden) stringResource(DesignR.string.received_title)
                    else stringResource(DesignR.string.received_total, formatAmount(state.incomingMsat)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = onOpenIncoming?.let { Modifier.clickable(onClick = it) } ?: Modifier,
                )
            }
            // In the balance, yet stuck until the mint's signing key matches again: said under it, leading to that mint.
            if (state.keyChangedMsat > 0) {
                Text(
                    if (state.balanceHidden) stringResource(R.string.home_key_changed_part_title)
                    else stringResource(R.string.home_key_changed_part, formatAmount(state.keyChangedMsat)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = state.keyChangedMint?.let { host -> Modifier.clickable { onOpenMint(host) } } ?: Modifier,
                )
            }
            if (state.mintRows.isNotEmpty()) {
                BalanceByMint(state, onOpenMint, mintRow, onOpenMints)
            }
            // Handed out as links and not claimed yet: out of the balance, and the user's until someone claims them.
            if (state.sharedMsat > 0) {
                Text(
                    if (state.balanceHidden) stringResource(DesignR.string.handed_out_title)
                    else stringResource(DesignR.string.handed_out_total, formatAmount(state.sharedMsat)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.clickable(onClick = onOpenShared),
                )
            }
            ReceivedCard(state, received, waitingElsewhere = onOpenIncoming != null)
            // Nothing in the wallet yet: say how money gets in. Not while the balance is hidden, which would give it away, nor without a
            // mint, whose card already says what to do.
            if (state.status == WalletStatus.Empty && !state.balanceHidden && !state.showAddMintPrompt) {
                Text(stringResource(R.string.home_wallet_empty), textAlign = TextAlign.Center)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val soon = stringResource(R.string.home_send_soon)
                PrimaryButton(
                    stringResource(R.string.home_send),
                    onClick = { onSend?.invoke() },
                    enabled = onSend != null,
                    modifier = Modifier.weight(1f).semantics { if (onSend == null) stateDescription = soon },
                )
                PrimaryButton(stringResource(R.string.home_receive), onReceive, Modifier.weight(1f))
            }
            // What Home shows may be out of date: say why. Offline, Home updates by itself once the phone is back, so there's nothing to
            // try; a refresh that failed otherwise can be tried again.
            // Tor starting goes on by itself; Tor that didn't start is started again by a refresh.
            if (state.tor != null) TorLine(state.tor, onRetry = onRefresh.takeUnless { state.refreshing })
            else if (state.offline) Text(stringResource(R.string.home_offline), textAlign = TextAlign.Center)
            else if (state.refreshFailed) {
                Text(stringResource(R.string.home_update_failed), textAlign = TextAlign.Center)
                WalletButton(kind = ButtonKind.Text, onClick = onRefresh, enabled = !state.refreshing) {
                    Text(stringResource(DesignR.string.try_again))
                }
            }
            if (state.unresolved > 0) {
                Text(
                    pluralStringResource(R.plurals.home_unresolved, state.unresolved, state.unresolved),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(alertsHeight))
        }
    }
}

/** What [notice] says, in the user's language: what the wallet did, and what that did to the balance. */
@Composable
private fun noticeMessage(notice: MaintenanceNotice): String {
    val what =
        when (notice) {
            is MaintenanceNotice.MovedHome -> stringResource(R.string.notice_moved_home, formatAmount(notice.arrivedMsat))
            is MaintenanceNotice.Combined ->
                if (notice.into == 1) {
                    pluralStringResource(R.plurals.notice_combined_into_one, notice.notes, notice.notes, formatAmount(notice.amountMsat))
                } else {
                    pluralStringResource(R.plurals.notice_combined, notice.notes, notice.notes, notice.into)
                }
            is MaintenanceNotice.Split -> pluralStringResource(R.plurals.notice_split, notice.notes, notice.notes, notice.into)
            is MaintenanceNotice.Rearranged -> pluralStringResource(R.plurals.notice_rearranged, notice.notes, notice.notes, notice.into)
            is MaintenanceNotice.BalanceChanged -> null
        }
    val balance =
        notice.balanceChangeMsat?.let { change ->
            if (change > 0) stringResource(R.string.notice_fees_back, formatAmount(change))
            else stringResource(R.string.notice_fees_paid, formatAmount(-change))
        }
    return when {
        what == null -> balance.orEmpty()
        balance == null -> what
        else -> stringResource(R.string.notice_with_balance, what, balance)
    }
}

/** What asking again about notes a mint doesn't know found, as the short message says it. */
@Composable
private fun unknownCheckMessage(check: UnknownCheck): String =
    when (check) {
        is UnknownCheck.Back -> pluralStringResource(R.plurals.notice_unknown_back, check.notes, check.notes)
        is UnknownCheck.Still -> pluralStringResource(R.plurals.notice_unknown_still, check.notes)
        is UnknownCheck.Unreachable ->
            check.host?.let { stringResource(R.string.notice_unknown_unreachable, it) }
                ?: stringResource(R.string.notice_unknown_unreachable_unnamed)
    }

/** The kinds of History entries a user can narrow the list to. */
internal enum class HistoryFilter(val label: Int, val icon: Int) {
    Received(R.string.history_filter_received, DesignR.drawable.ic_activity_received),
    Sent(R.string.history_filter_sent, DesignR.drawable.ic_activity_sent),
    Moved(R.string.history_filter_moved, DesignR.drawable.ic_activity_moved),
    Maintenance(R.string.history_filter_maintenance, DesignR.drawable.ic_activity_combined);

    companion object {
        fun of(kind: ActivityKind): HistoryFilter =
            when (kind) {
                ActivityKind.Received,
                ActivityKind.Claimed -> Received
                ActivityKind.Sent,
                ActivityKind.SentNote -> Sent
                ActivityKind.MovedIn,
                ActivityKind.MovedOut,
                ActivityKind.MovedMint -> Moved
                ActivityKind.Split,
                ActivityKind.Combined,
                ActivityKind.Rotated -> Maintenance
            }
    }
}

/** What History shows of [HistoryView.of]'s history: the filters there are, those on, the chips and the rows. */
private data class HistoryView(
    val available: List<HistoryFilter>,
    val active: Set<HistoryFilter>,
    val chips: List<HistoryFilter>,
    val visible: List<Activity>,
) {
    companion object {
        fun of(activity: List<Activity>, option: HistoryFilterOption, selected: Set<HistoryFilter>): HistoryView {
            val available =
                when (option) {
                    HistoryFilterOption.Types -> HistoryFilter.entries.filter { f -> activity.any { HistoryFilter.of(it.kind) == f } }
                    HistoryFilterOption.Maintenance -> listOf(HistoryFilter.Maintenance).filter { activity.any { it.kind.isMaintenance } }
                    // No filters, but a message's Details shows note maintenance, until the user turns it off again.
                    HistoryFilterOption.None ->
                        listOf(HistoryFilter.Maintenance).filter { it in selected && activity.any { a -> a.kind.isMaintenance } }
                }
            // A filter whose entries are gone (or that the brand doesn't offer) doesn't hide anything.
            val active = selected.filter { it in available }.toSet()
            // Kinds to choose from: more than one, or the one maintenance switch; and always once one is on, to turn it off.
            val chips = available.takeIf { it.size > 1 || option == HistoryFilterOption.Maintenance || active.isNotEmpty() }.orEmpty()
            val visible =
                when {
                    option != HistoryFilterOption.Types && HistoryFilter.Maintenance in active -> activity
                    active.isNotEmpty() -> activity.filter { HistoryFilter.of(it.kind) in active }
                    else -> activity.filterNot { it.kind.isMaintenance }
                }
            return HistoryView(available, active, chips, visible)
        }
    }
}

/**
 * What happened to the account's money, one row per event. Note maintenance (merges, rotations) is logged too but hidden unless the user
 * asks for it, since it changes the balance by fees at most. Depending on the brand ([option]), the user narrows the list to kinds of
 * entries ([selected]; none selected: everything but maintenance), only shows or hides maintenance, or has no filter (but a message's
 * Details shows maintenance until the user turns it off).
 */
@Composable
internal fun HistoryTab(
    activity: List<Activity>,
    option: HistoryFilterOption,
    selected: Set<HistoryFilter>,
    onSelect: (Set<HistoryFilter>) -> Unit,
    onOpenNote: (String) -> Unit,
    onReceive: () -> Unit,
) {
    // Worked out once per change of the history or the filters, not on every recomposition: the history only grows.
    val (available, active, chips, visible) = remember(activity, option, selected) { HistoryView.of(activity, option, selected) }
    BrandBody(Page.History, if (activity.isEmpty()) WalletStatus.Empty else WalletStatus.Idle) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (chips.isNotEmpty()) {
                item {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        chips.forEach { filter ->
                            WalletFilterChip(
                                selected = filter in active,
                                onClick = { onSelect(if (filter in active) active - filter else active + filter) },
                                label = { Text(stringResource(filter.label)) },
                                leadingIcon =
                                    if (option == HistoryFilterOption.Types) {
                                        { Icon(painterResource(filter.icon), contentDescription = null, modifier = Modifier.size(18.dp)) }
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                }
            }
            if (visible.isEmpty()) {
                item {
                    if (activity.isEmpty()) {
                        EmptyState(stringResource(R.string.home_empty), anchor = Anchor.EmptyHistory) {
                            PrimaryButton(stringResource(R.string.home_receive), onReceive)
                        }
                    } else {
                        EmptyState(
                            stringResource(R.string.history_only_maintenance),
                            action =
                                if (HistoryFilter.Maintenance in available) {
                                    {
                                        PrimaryButton(
                                            stringResource(R.string.history_show_maintenance),
                                            { onSelect(setOf(HistoryFilter.Maintenance)) },
                                        )
                                    }
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
            items(visible, key = { it.id }) { row -> ActivityRow(row, onClick = row.sentNoteId?.let { id -> { onOpenNote(id) } }) }
        }
    }
}

@Composable
private fun ActivityRow(activity: Activity, onClick: (() -> Unit)?) {
    val maintenance = activity.kind.isMaintenance
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val title =
        when (activity.kind) {
            ActivityKind.Received ->
                activity.counterparty?.let { stringResource(R.string.activity_received_from, it) }
                    ?: stringResource(R.string.activity_received)
            ActivityKind.Claimed -> stringResource(R.string.activity_claimed)
            ActivityKind.MovedOut ->
                activity.counterparty?.let { stringResource(R.string.activity_moved_out, it) }
                    ?: stringResource(R.string.activity_moved_out_other)
            ActivityKind.MovedIn ->
                activity.counterparty?.let { stringResource(R.string.activity_moved_in, it) }
                    ?: stringResource(R.string.activity_moved_in_other)
            ActivityKind.Combined -> (activity.noteCount ?: 0).let { pluralStringResource(R.plurals.activity_combined, it, it) }
            ActivityKind.Rotated -> stringResource(R.string.activity_renewed)
            ActivityKind.Sent ->
                activity.counterparty?.let { stringResource(R.string.activity_sent_to, it) } ?: stringResource(R.string.activity_sent)
            ActivityKind.Split -> stringResource(R.string.activity_split)
            ActivityKind.SentNote -> stringResource(R.string.activity_sent_note)
            ActivityKind.MovedMint ->
                activity.counterparty?.let { stringResource(R.string.activity_moved_mint, it) }
                    ?: stringResource(R.string.activity_moved_mint_other)
        }
    val (type, direction) =
        when (activity.kind) {
            ActivityKind.Received -> ActivityType.Received to MoneyDirection.In
            ActivityKind.Claimed -> ActivityType.Claimed to MoneyDirection.In
            ActivityKind.MovedIn -> ActivityType.MovedAccounts to MoneyDirection.In
            ActivityKind.MovedOut -> ActivityType.MovedAccounts to MoneyDirection.Out
            ActivityKind.Sent -> ActivityType.Sent to MoneyDirection.Out
            ActivityKind.SentNote -> ActivityType.SentNote to MoneyDirection.Out
            ActivityKind.MovedMint -> ActivityType.MovedMints to MoneyDirection.Within
            ActivityKind.Split -> ActivityType.Split to MoneyDirection.Within
            ActivityKind.Combined -> ActivityType.Combined to MoneyDirection.Within
            ActivityKind.Rotated -> ActivityType.Renewed to MoneyDirection.Within
        }
    val outgoing = direction == MoneyDirection.Out
    val sats = formatAmount(activity.amountMsat)
    // A move between mints keeps the money in the account (less the fee), as does a note taken back: no sign.
    val amount =
        when {
            maintenance || activity.kind == ActivityKind.MovedMint || activity.status == ActivityStatus.Cancelled -> sats
            outgoing -> stringResource(R.string.activity_amount_out, sats)
            else -> stringResource(R.string.activity_amount_in, sats)
        }
    val amountColor =
        when {
            maintenance || activity.status == ActivityStatus.Failed || activity.status == ActivityStatus.Cancelled -> quiet
            activity.kind == ActivityKind.MovedMint -> MaterialTheme.colorScheme.onSurface
            outgoing -> MaterialTheme.walletColors.outgoing
            else -> MaterialTheme.walletColors.incoming
        }
    // Who did it, next to the title: the wallet by itself, or (for note maintenance, which is mostly automatic) the user.
    val by =
        when {
            activity.automatic -> stringResource(R.string.activity_automatic)
            maintenance -> stringResource(R.string.activity_manual)
            else -> null
        }
    val details = buildList {
        add(recentTime(activity.createdAtMillis))
        val sentNote = activity.kind == ActivityKind.SentNote
        when (activity.status) {
            ActivityStatus.Pending ->
                add(stringResource(if (sentNote) DesignR.string.not_claimed_yet_title else DesignR.string.waiting_for_answer))
            ActivityStatus.Failed -> add(stringResource(R.string.activity_failed))
            ActivityStatus.Cancelled -> add(stringResource(R.string.activity_note_taken_back))
            ActivityStatus.Unverified -> add(stringResource(R.string.activity_note_unverified))
            ActivityStatus.Done -> if (sentNote) add(stringResource(R.string.activity_note_spent))
        }
        if (activity.certified == false) add(stringResource(DesignR.string.uncertified))
        // A failed one kept nothing: a fee noted while it was under way isn't one.
        activity.feeMsat
            ?.takeIf { activity.status != ActivityStatus.Failed }
            ?.let { fee ->
                add(
                    if (fee < 0) stringResource(R.string.activity_fee_refunded, formatAmount(-fee))
                    else stringResource(DesignR.string.fee, formatAmount(fee))
                )
            }
    }
        .joinToString(stringResource(R.string.activity_detail_separator))
    val settled =
        activity.status == ActivityStatus.Done || (activity.kind == ActivityKind.SentNote && activity.status == ActivityStatus.Pending)
    WalletListItem(
        headlineContent = { Text(title, color = if (maintenance) quiet else Color.Unspecified) },
        overlineContent = by?.let { { Text(it) } },
        supportingContent = {
            val color = if (activity.status == ActivityStatus.Failed) MaterialTheme.colorScheme.error else Color.Unspecified
            // The user's own words first (who a handed-out note is for), then what happened.
            val comment = activity.comment
            if (comment == null) Text(details, color = color)
            else
                Column {
                    Text(comment, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(details, color = color)
                }
        },
        leadingContent = { WalletActivityIcon(type, direction, activity.automatic, settled) },
        trailingContent = { Text(amount, style = MaterialTheme.typography.titleMedium, color = amountColor) },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

/**
 * An alert about the notes or the mints, as short as the notes view's: what happened, what it means, and "Show", to the notes view's page
 * of what needs the user, where each has its full story and actions. Without a notes view ([onOpenAttention] null) the card keeps the one
 * thing to do instead: the mint's details for a changed key, "Check again" for the rest. The amount stays hidden with the balance.
 */
@Composable
private fun NotesAlert(
    alert: HomeAlert,
    state: HomeState,
    onOpenAttention: (() -> Unit)?,
    onOpenMint: (String) -> Unit,
    onRecheckUnknown: () -> Unit,
    onRefresh: () -> Unit,
) {
    val (title, line) =
        when (alert) {
            is HomeAlert.KeyChanged ->
                stringResource(R.string.home_key_changed_title, shortenedOnion(alert.host)) to
                    stringResource(DesignR.string.attention_key_changed_line)
            is HomeAlert.UnknownNotes -> {
                val n = alert.mint.unknownCount
                pluralStringResource(R.plurals.home_unknown_title, n, n, shortenedOnion(alert.mint.host)) to
                    (if (state.balanceHidden) stringResource(DesignR.string.attention_unknown_line_hidden)
                    else stringResource(DesignR.string.attention_unknown_line, formatAmount(alert.mint.unknownMsat)))
            }
            is HomeAlert.MintNotAnswering -> {
                val mint = alert.mint
                stringResource(
                    when {
                        mint.isHome && state.overTor -> R.string.home_mint_silent_title_home_tor
                        mint.isHome -> R.string.home_mint_silent_title_home
                        state.overTor -> R.string.home_mint_silent_title_tor
                        else -> R.string.home_mint_silent_title
                    },
                    shortenedOnion(mint.host),
                ) to
                    stringResource(
                        when {
                            !mint.isHome -> DesignR.string.attention_not_answering_line
                            mint.balanceMsat > 0 -> DesignR.string.attention_not_answering_home_line
                            else -> DesignR.string.attention_not_answering_home_empty_line
                        }
                    )
            }
            is HomeAlert.MintsNotAnswering ->
                pluralStringResource(
                    if (state.overTor) R.plurals.home_mints_silent_title_tor else R.plurals.home_mints_silent_title,
                    alert.mints.size,
                    alert.mints.size,
                ) to stringResource(DesignR.string.attention_not_answering_line)
            HomeAlert.AddMint,
            HomeAlert.Backup,
            HomeAlert.Scan -> return
        }
    when {
        onOpenAttention != null -> AttentionCard(title, line, stringResource(DesignR.string.attention_show), onOpenAttention)
        alert is HomeAlert.KeyChanged -> AttentionCard(title, line, stringResource(DesignR.string.details), { onOpenMint(alert.host) })
        alert is HomeAlert.UnknownNotes ->
            AttentionCard(title, line, stringResource(DesignR.string.check_again), onRecheckUnknown, enabled = !state.checkingUnknown)
        else -> AttentionCard(title, line, stringResource(DesignR.string.check_again), onRefresh, enabled = !state.refreshing)
    }
}

/** What a mint's row under the balance offers once opened, besides its page: paying from that mint, receiving on it. */
class MintRowActions(val onSend: (String) -> Unit = {}, val onReceive: (String) -> Unit = {})

/**
 * The balance per mint ([HomeState.mintRows]), then the rest as one row. Tapping a mint's row opens it in place: Send, Receive and Details
 * come in over its name while the amount stays where it is; tapping it again, or another row, closes it.
 */
@Composable
private fun BalanceByMint(state: HomeState, onOpenMint: (String) -> Unit, actions: MintRowActions, onOpenMints: () -> Unit) {
    val silent = state.mintsNotAnswering.map { it.host }.toSet()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    WalletCard(modifier = Modifier.fillMaxWidth()) {
        state.mintRows.forEach { mint ->
            MintRow(
                mint,
                answering = mint.host !in silent,
                keyChanged = mint.host in state.keyChangedHosts,
                open = open == mint.host,
                onToggle = { open = mint.host.takeIf { open != it } },
                // Leaving for one of them closes it: back on Home, the row is as it was.
                onSend = {
                        open = null
                        actions.onSend(mint.host)
                    }
                        .takeIf { mint.balanceMsat > 0 && mint.host !in state.keyChangedHosts },
                onReceive = {
                        open = null
                        actions.onReceive(mint.host)
                    }
                        .takeIf { mint.host in state.receiveHosts && mint.host !in state.keyChangedHosts },
                onDetails = {
                    open = null
                    onOpenMint(mint.host)
                },
            )
        }
        val more = state.moreMints
        if (more.isNotEmpty()) {
            WalletListItem(
                headlineContent = { Text(pluralStringResource(R.plurals.home_more_mints, more.size, more.size)) },
                trailingContent = { Text(formatAmount(more.sumOf { it.balanceMsat }), style = MaterialTheme.typography.titleMedium) },
                modifier = Modifier.clickable(onClick = onOpenMints),
            )
        }
    }
}

/** One mint's row: its name, and what it holds; opened ([open]), its actions over the name. [onSend] and [onReceive] null: not offered. */
@Composable
private fun MintRow(
    mint: AccountMint,
    answering: Boolean,
    keyChanged: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    onSend: (() -> Unit)?,
    onReceive: (() -> Unit)?,
    onDetails: () -> Unit,
) {
    val note =
        when {
            keyChanged && mint.isHome -> R.string.home_mint_is_home_key_changed
            keyChanged -> DesignR.string.key_mismatch_short
            !answering && mint.isHome -> R.string.home_mint_is_home_not_answering
            !answering -> DesignR.string.mint_not_answering_short
            mint.isHome -> R.string.home_mint_is_home
            else -> null
        }
    val nameAlpha by animateFloatAsState(if (open) 0f else 1f, label = "mint name")
    val send = stringResource(R.string.home_mint_send)
    val receive = stringResource(R.string.home_mint_receive)
    val details = stringResource(DesignR.string.details)
    val opened = stringResource(R.string.home_mint_opened)
    val openLabel = stringResource(R.string.home_mint_open)
    Box {
        WalletListItem(
            // The mark goes with the name: the row's actions slide in over both.
            leadingContent = { WalletMintMark(mint.host, mint.isHome, Modifier.alpha(nameAlpha)) },
            headlineContent = { HostText(mint.host, Modifier.alpha(nameAlpha), shortOnion = true) },
            // A signing key that doesn't match is said as everywhere: the warning, in the home row with its being home.
            supportingContent =
                note?.let {
                    {
                        if (keyChanged) MintKeyWarning(Modifier.alpha(nameAlpha), text = stringResource(it))
                        else Text(stringResource(it), Modifier.alpha(nameAlpha))
                    }
                },
            // Money that can't be spent for now: quieter than the rest.
            trailingContent = {
                Text(
                    formatAmount(mint.balanceMsat),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (answering && !keyChanged) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            modifier =
                Modifier.clickable(onClickLabel = openLabel, onClick = onToggle).semantics {
                    if (open) stateDescription = opened
                    // A screen reader reaches each without opening the row first.
                    customActions =
                        listOfNotNull(
                            onSend?.let { CustomAccessibilityAction(send) { it().let { true } } },
                            onReceive?.let { CustomAccessibilityAction(receive) { it().let { true } } },
                            CustomAccessibilityAction(details) { onDetails().let { true } },
                        )
                },
        )
        AnimatedVisibility(
            open,
            Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                onSend?.let { MintRowAction(DesignR.drawable.ic_activity_sent, send, it) }
                onReceive?.let { MintRowAction(DesignR.drawable.ic_activity_received, receive, it) }
                MintRowAction(DesignR.drawable.ic_info, details, onDetails)
            }
        }
    }
}

@Composable
private fun MintRowAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp).widthIn(min = 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(painterResource(icon), contentDescription = null, Modifier.padding(8.dp).size(20.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
    }
}

/**
 * Notes received as links that need the user (see [needsUser]), each with where it stands. One that only waits is told by the line under
 * the balance, and listed where that line leads ([waitingElsewhere], the notes view), else here too. Amounts stay hidden with the balance.
 */
@Composable
private fun ReceivedCard(state: HomeState, actions: ReceivedNoteActions, waitingElsewhere: Boolean) {
    val shown = state.received.filter { it.needsUser() || !waitingElsewhere }
    if (shown.isEmpty()) return
    WalletCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                stringResource(DesignR.string.received_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            shown.forEach {
                ReceivedNoteRow(
                    it,
                    amountHidden = state.balanceHidden,
                    actions,
                    wait = it.waitsFor(state.offline, state.notAnsweringHosts),
                )
            }
        }
    }
}

/** A mint's keys weren't looked through to the end, so the wallet may hold more than it shows: stays until a scan is through. */
@Composable
private fun ScanPrompt(onScan: () -> Unit) {
    WalletCard(tone = Tone.Warning, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_scan_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_scan_body), style = MaterialTheme.typography.bodyMedium)
            WalletButton(onClick = onScan) { Text(stringResource(R.string.home_scan_action)) }
        }
    }
}

/** A wallet without a mint can't receive: stays until one is added. */
@Composable
private fun AddMintPrompt(onAddMint: () -> Unit) {
    WalletCard(tone = Tone.Warning, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_add_mint_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_add_mint_body), style = MaterialTheme.typography.bodyMedium)
            WalletButton(onClick = onAddMint) { Text(stringResource(R.string.home_add_mint_action)) }
        }
    }
}

@Composable
private fun BackupPrompt(onBackup: () -> Unit, onLater: () -> Unit) {
    WalletCard(tone = Tone.Warning, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_backup_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_backup_body), style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WalletButton(onClick = onBackup) { Text(stringResource(R.string.home_backup_action)) }
                WalletButton(kind = ButtonKind.Text, onClick = onLater) { Text(stringResource(R.string.home_backup_later)) }
            }
        }
    }
}
