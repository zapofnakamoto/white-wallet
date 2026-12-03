package whitewallet.feature.home

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import whitewallet.brand.MaintenanceStep
import whitewallet.brand.ReleaseStage
import whitewallet.brand.WalletStatus
import whitewallet.brand.WalletTask
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.BrandDesign
import whitewallet.brand.ui.DecorationContext
import whitewallet.brand.ui.LocalBrandDesign
import whitewallet.brand.ui.Page
import whitewallet.core.designsystem.AccountActions
import whitewallet.core.designsystem.LocalBuildLabel
import whitewallet.core.designsystem.LocalReleaseStage
import whitewallet.core.designsystem.MINT_KEY_WARNING_TAG
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.ReceivedNoteActions
import whitewallet.core.model.Account
import whitewallet.core.model.AccountSummary
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.TorNote
import whitewallet.core.model.TorStatus
import whitewallet.core.wallet.AccountMint
import whitewallet.core.wallet.HistoryFilterOption
import whitewallet.core.wallet.MaintenanceNotice

@RunWith(RobolectricTestRunner::class)
class HomeScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        state: HomeState,
        history: List<Activity> = emptyList(),
        onOpenMint: (String) -> Unit = {},
        onToggle: () -> Unit = {},
        onRefresh: () -> Unit = {},
        withNotesTab: Boolean = false,
        received: ReceivedNoteActions = ReceivedNoteActions(),
        onOpenTor: () -> Unit = {},
    ) = compose.setContent {
        HomeScreen(
            "Wallet",
            state,
            history = { history },
            onSend = {},
            onReceive = {},
            onRefresh = onRefresh,
            onSettings = {},
            onBackup = {},
            onDismissBackup = {},
            accountActions = AccountActions({}, {}, {}),
            onToggleBalance = onToggle,
            onOpenMint = onOpenMint,
            received = received,
            notesTab = if (withNotesTab) NotesTabSlot(refreshing = false, onRefresh = {}, content = { Text("the notes") }) else null,
            onOpenTor = onOpenTor,
        )
    }

    @Test
    fun homeOffersToScanAnyQrCode() {
        var scans = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(balanceMsat = 845_000),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onScan = { scans++ },
            )
        }
        compose.onNodeWithContentDescription(text(R.string.home_scan)).performClick()
        assertEquals(1, scans)
        // Only the wallet tab offers it.
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithContentDescription(text(R.string.home_scan)).assertDoesNotExist()
    }

    @Test
    fun aWalletWithoutAMintAsksForOneUntilItHasOne() {
        var added = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(activeAccountId = "a", showAddMintPrompt = true),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onAddMint = { added++ },
            )
        }
        compose.onNodeWithText(text(R.string.home_add_mint_title)).assertExists()
        // Without a mint there is no address to share: the card says what to do instead.
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
        // No way to put it off: only adding a mint takes it away.
        compose.onNodeWithText(text(R.string.home_backup_later)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_add_mint_action)).performClick()
        assertEquals(1, added)
    }

    @Test
    fun severalAlertsShowTheMostImportantAndCountTheOthers() {
        show(HomeState(activeAccountId = "a", showAddMintPrompt = true, showBackupPrompt = true, showScanPrompt = true))
        compose.onNodeWithText(text(R.string.home_add_mint_title)).assertExists()
        compose.onNodeWithText(text(R.string.home_backup_title)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_scan_title)).assertDoesNotExist()
        // The others open in a sheet over Home.
        compose.onNodeWithText(plural(R.plurals.home_alerts_more, 2, 2)).performClick()
        compose.onNodeWithText(text(R.string.home_backup_title)).assertExists()
        compose.onNodeWithText(text(R.string.home_scan_title)).assertExists()
    }

    @Test
    fun theSheetOfOtherAlertsClosesOnceOnlyOneIsLeft() {
        var state by mutableStateOf(HomeState(activeAccountId = "a", showAddMintPrompt = true, showBackupPrompt = true))
        compose.setContent {
            HomeScreen(
                "Wallet",
                state,
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
            )
        }
        compose.onNodeWithText(plural(R.plurals.home_alerts_more, 1, 1)).performClick()
        compose.onNodeWithText(text(R.string.home_backup_title)).assertExists()
        // Put off: adding a mint is the only alert left, on Home, and the sheet is gone.
        state = state.copy(showBackupPrompt = false)
        compose.onNodeWithText(text(R.string.home_backup_title)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_add_mint_title)).assertExists()
        // Another alert later is counted again, not opened by itself.
        state = state.copy(showScanPrompt = true)
        compose.onNodeWithText(plural(R.plurals.home_alerts_more, 1, 1)).assertExists()
        compose.onNodeWithText(text(R.string.home_scan_title)).assertDoesNotExist()
    }

    @Test
    fun oneAlertIsNotCounted() {
        show(HomeState(activeAccountId = "a", showBackupPrompt = true))
        compose.onNodeWithText(text(R.string.home_backup_title)).assertExists()
        compose.onNodeWithText(plural(R.plurals.home_alerts_more, 1, 1)).assertDoesNotExist()
    }

    @Test
    fun aWalletWhoseScanIsNotFinishedOffersItUntilItIs() {
        var scans = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(activeAccountId = "a", showScanPrompt = true),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onScanMints = { scans++ },
            )
        }
        compose.onNodeWithText(text(R.string.home_scan_title)).assertExists()
        compose.onNodeWithText(text(R.string.home_scan_body)).assertExists()
        compose.onNodeWithText(text(R.string.home_scan_action)).performClick()
        assertEquals(1, scans)
    }

    @Test
    fun withoutAScanHomeShowsNoScanButton() {
        show(HomeState(balanceMsat = 845_000))
        compose.onNodeWithContentDescription(text(R.string.home_scan)).assertDoesNotExist()
    }

    @Test
    fun tappingTheBalanceHidesIt() {
        compose.setContent {
            var hidden by remember { mutableStateOf(false) }
            HomeScreen(
                "Wallet",
                HomeState(balanceMsat = 845_000, balanceHidden = hidden),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onToggleBalance = { hidden = !hidden },
            )
        }
        compose.onNodeWithText("₿845").performClick()
        compose.onNodeWithText("₿845").assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.amount_hidden)).assertExists()
    }

    @Test
    fun anEmptyWalletSaysHowMoneyGetsIn() {
        show(HomeState(activeAccountId = "a"))
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertExists()
    }

    @Test
    fun anEmptyHistorySaysWhatShowsUpThereAndLeadsToReceive() {
        var receiving = 0
        val bodies = mutableListOf<Pair<Page, WalletStatus>>()
        val design =
            object : BrandDesign {
                @Composable
                override fun Body(page: Page, context: DecorationContext, content: @Composable () -> Unit) {
                    bodies += page to context.status
                    content()
                }
            }
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides design) {
                HomeScreen(
                    "Wallet",
                    HomeState(activeAccountId = "a"),
                    history = { emptyList() },
                    onSend = {},
                    onReceive = { receiving++ },
                    onRefresh = {},
                    onSettings = {},
                    onBackup = {},
                    onDismissBackup = {},
                    accountActions = AccountActions({}, {}, {}),
                )
            }
        }
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.home_empty)).assertExists()
        assertEquals(listOf(Page.History to WalletStatus.Empty), bodies.distinct())
        // The empty history's way forward; the wallet tab's own Receive is not on this tab.
        compose.onNodeWithText(text(R.string.home_receive)).performClick()
        assertEquals(1, receiving)
    }

    @Test
    fun aWalletWithMoneyHasNoEmptyHint() {
        show(HomeState(activeAccountId = "a", balanceMsat = 845_000))
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
    }

    @Test
    fun aHiddenBalanceDoesNotGiveAwayAnEmptyWallet() {
        show(HomeState(activeAccountId = "a", balanceHidden = true))
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
    }

    @Test
    fun aBetaCarriesItsBadgeInTheTitle() {
        compose.setContent {
            CompositionLocalProvider(LocalReleaseStage provides ReleaseStage.Beta) {
                HomeScreen(
                    "Wallet",
                    HomeState(),
                    history = { emptyList() },
                    onSend = {},
                    onReceive = {},
                    onRefresh = {},
                    onSettings = {},
                    onBackup = {},
                    onDismissBackup = {},
                    accountActions = AccountActions({}, {}, {}),
                    onToggleBalance = {},
                )
            }
        }
        compose.onNodeWithText(text(DesignR.string.release_stage_beta)).assertExists()
    }

    @Test
    fun aDebugBuildNamesItselfInTheTitleBesideTheBadge() {
        compose.setContent {
            CompositionLocalProvider(LocalReleaseStage provides ReleaseStage.Beta, LocalBuildLabel provides "v0.3.0-21-gb1593f9-dirty") {
                HomeScreen(
                    "Wallet",
                    HomeState(),
                    history = { emptyList() },
                    onSend = {},
                    onReceive = {},
                    onRefresh = {},
                    onSettings = {},
                    onBackup = {},
                    onDismissBackup = {},
                    accountActions = AccountActions({}, {}, {}),
                    onToggleBalance = {},
                )
            }
        }
        compose.onNodeWithText(text(DesignR.string.release_stage_beta)).assertExists()
        compose.onNodeWithText("v0.3.0-21-gb1593f9-dirty").assertExists()
    }

    @Test
    fun aStableDebugBuildStillNamesItself() {
        compose.setContent {
            CompositionLocalProvider(LocalBuildLabel provides "v1.0.0") {
                HomeScreen(
                    "Wallet",
                    HomeState(),
                    history = { emptyList() },
                    onSend = {},
                    onReceive = {},
                    onRefresh = {},
                    onSettings = {},
                    onBackup = {},
                    onDismissBackup = {},
                    accountActions = AccountActions({}, {}, {}),
                    onToggleBalance = {},
                )
            }
        }
        compose.onNodeWithText(text(DesignR.string.release_stage_beta)).assertDoesNotExist()
        compose.onNodeWithText("v1.0.0").assertExists()
    }

    @Test
    fun aStableReleaseHasNoBadgeInTheTitle() {
        show(HomeState())
        compose.onNodeWithText(text(DesignR.string.release_stage_beta)).assertDoesNotExist()
    }

    @Test
    fun aSingleAccountBrandShowsNoAccounts() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        show(HomeState(accounts = listOf(main), activeAccountId = "a", showAccounts = false))
        compose.onNodeWithText("Main").assertDoesNotExist()
        compose.onNodeWithContentDescription("Main").assertDoesNotExist()
    }

    @Test
    fun theSwitcherSwitchesAndLinksToWhereWalletsAreManaged() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        val savings = AccountSummary(Account("b", "Savings", 1, walletId = "a", index = 1), 0)
        show(HomeState(accounts = listOf(main, savings), activeAccountId = "a"))
        // One wallet: the mark in the top bar is all there is of the account, read out by its name.
        compose.onNodeWithText("Main").assertDoesNotExist()
        compose.onNodeWithContentDescription("Main").performClick()
        compose.onNodeWithText("Savings").assertExists()
        compose.onNodeWithText(text(DesignR.string.accounts_manage)).assertExists()
    }

    @Test
    fun theAccountMarkIsOnEveryTab() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        val savings = AccountSummary(Account("b", "Savings", 1, walletId = "a", index = 1), 0)
        show(HomeState(accounts = listOf(main, savings), activeAccountId = "b"))
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithContentDescription("Savings").assertExists()
    }

    @Test
    fun withSeveralWalletsTheWalletIsNamedWithTheAccount() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        val other = AccountSummary(Account("c", "Main", 2), 0)
        show(HomeState(accounts = listOf(main, other), activeAccountId = "c", walletNames = mapOf("a" to "Family")))
        val name = text(DesignR.string.account_in_wallet, text(DesignR.string.accounts_wallet, 2), "Main")
        compose.onNodeWithContentDescription(name).assertExists()
        compose.onNodeWithText(name).performClick()
        // The switcher: the wallet in use, the other one a step away.
        compose.onNodeWithText(plural(DesignR.plurals.accounts_other_wallets, 1, 1)).assertExists()
    }

    @Test
    fun aNamedWalletGoesByItsName() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        val other = AccountSummary(Account("c", "Main", 2), 0)
        show(HomeState(accounts = listOf(main, other), activeAccountId = "a", walletNames = mapOf("a" to "Family")))
        compose.onNodeWithText(text(DesignR.string.account_in_wallet, "Family", "Main")).assertExists()
    }

    @Test
    fun refreshingIsAPullAndAnActionForWhoCannotPull() {
        var refreshed = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(balanceMsat = 845_000),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = { refreshed++ },
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
            )
        }
        val actions = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode()
        val refresh = actions.config[SemanticsActions.CustomActions].single { it.label == text(DesignR.string.refresh) }
        refresh.action()
        assertEquals(1, refreshed)
    }

    @Test
    fun aChangedSigningKeyLeadsToTheDetails() {
        var opened: String? = null
        show(HomeState(keyChangedHost = "mint.example"), onOpenMint = { opened = it })
        compose.onNodeWithText(text(R.string.home_key_changed_title, "mint.example")).assertExists()
        compose.onNodeWithText(text(DesignR.string.details)).performClick()
        assertEquals("mint.example", opened)
    }

    private fun mint(host: String, msat: Long, home: Boolean = false, answering: Boolean = true) =
        AccountMint(host, home, msat, 1, 0, trusted = true, answering = answering)

    @Test
    fun aHomeMintThatDoesNotAnswerIsNamedWithWhatItStopsAndCanBeCheckedAgain() {
        var refreshed = 0
        show(
            HomeState(activeAccountId = "a", mints = listOf(mint("home.example", 5_000, home = true, answering = false))),
            onRefresh = { refreshed++ },
        )
        compose.onNodeWithText(text(R.string.home_mint_silent_title_home, "home.example")).assertExists()
        compose.onNodeWithText(text(DesignR.string.attention_not_answering_home_line)).assertExists()
        compose.onNodeWithText(text(DesignR.string.check_again)).performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun theTorMarkSaysTorsStateAndOpensWhereItIsSwitched() {
        var opened = 0
        val states =
            mapOf(
                TorStatus.Off to R.string.home_tor_mark_off,
                TorStatus.Starting(40) to R.string.home_tor_mark_starting,
                TorStatus.Ready to R.string.home_tor_mark_ready,
                TorStatus.Failed to R.string.home_tor_mark_failed,
            )
        var mark by mutableStateOf<TorStatus?>(TorStatus.Off)
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(activeAccountId = "a", overTor = true, torMark = mark),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onOpenTor = { opened++ },
            )
        }
        for ((status, description) in states) {
            mark = status
            compose.waitForIdle()
            compose.onNodeWithContentDescription(text(description)).assertExists()
        }
        compose.onNodeWithContentDescription(text(R.string.home_tor_mark_failed)).performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theTorMarkSaysWhenOnlyTorOnlyMintsUseTor() {
        show(HomeState(activeAccountId = "a", overTor = false, torMark = TorStatus.Ready))
        val label = text(R.string.home_tor_mark_mints_only, text(R.string.home_tor_mark_ready))
        compose.onNodeWithContentDescription(label).assertExists()
    }

    @Test
    fun noTorMarkWhileTheWalletDoesNotUseTor() {
        show(HomeState(activeAccountId = "a", torMark = null))
        for (description in
            listOf(
                R.string.home_tor_mark_off,
                R.string.home_tor_mark_starting,
                R.string.home_tor_mark_ready,
                R.string.home_tor_mark_failed,
            )) compose.onNodeWithContentDescription(text(description)).assertDoesNotExist()
    }

    @Test
    fun withEverythingThroughTorAMintIsSaidNotToAnswerOverTor() {
        val onion = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"
        show(HomeState(activeAccountId = "a", overTor = true, mints = listOf(mint(onion, 5_000, home = true, answering = false))))
        // Its onion name short, as everywhere the mint is the wallet's own.
        compose.onNodeWithText(text(R.string.home_mint_silent_title_home_tor, "2gzyxa5ihm\u2026wid.onion")).assertExists()
    }

    @Test
    fun withEverythingThroughTorOtherMintsAreSaidNotToAnswerOverTor() {
        show(
            HomeState(
                activeAccountId = "a",
                overTor = true,
                mints = listOf(mint("home.example", 5_000, home = true), mint("other.example", 2_000, answering = false)),
            )
        )
        compose.onNodeWithText(text(R.string.home_mint_silent_title_tor, "other.example")).assertExists()
    }

    @Test
    fun withEverythingThroughTorSeveralMintsAreSaidNotToAnswerOverTor() {
        show(
            HomeState(
                activeAccountId = "a",
                overTor = true,
                mints =
                    listOf(
                        mint("home.example", 5_000, home = true),
                        mint("b.example", 2_000, answering = false),
                        mint("c.example", 1_000, answering = false),
                    ),
            )
        )
        compose.onNodeWithText(plural(R.plurals.home_mints_silent_title_tor, 2, 2)).assertExists()
    }

    @Test
    fun anotherMintThatDoesNotAnswerIsMarkedUnderTheBalanceToo() {
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 7_000,
                mints = listOf(mint("home.example", 5_000, home = true), mint("other.example", 2_000, answering = false)),
            )
        )
        compose.onNodeWithText(text(R.string.home_mint_silent_title, "other.example")).assertExists()
        compose.onNodeWithText(text(DesignR.string.attention_not_answering_line)).assertExists()
        compose.onNodeWithText(text(DesignR.string.mint_not_answering_short)).assertExists()
        compose.onNodeWithText(text(R.string.home_mint_is_home)).assertExists()
    }

    @Test
    fun severalOtherMintsThatDoNotAnswerShareOneCardWithOneCheckAgain() {
        var refreshed = 0
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 8_000,
                mints =
                    listOf(
                        mint("home.example", 5_000, home = true),
                        mint("b.example", 2_000, answering = false),
                        mint("c.example", 1_000, answering = false),
                    ),
            ),
            onRefresh = { refreshed++ },
        )
        compose.onNodeWithText(plural(R.plurals.home_mints_silent_title, 2, 2)).assertExists()
        compose.onNodeWithText(text(DesignR.string.attention_not_answering_line)).assertExists()
        compose.onAllNodesWithText(text(R.string.home_mint_silent_title, "b.example")).assertCountEquals(0)
        compose.onAllNodesWithText(text(DesignR.string.mint_not_answering_short)).assertCountEquals(2)
        compose.onNodeWithText(text(DesignR.string.check_again)).performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun offlineHomeSaysSoWithNothingToTryInsteadOfBlamingAMint() {
        show(
            HomeState(
                activeAccountId = "a",
                offline = true,
                mints =
                    listOf(mint("home.example", 5_000, home = true, answering = false), mint("other.example", 2_000, answering = false)),
            )
        )
        compose.onNodeWithText(text(R.string.home_offline)).assertExists()
        compose.onAllNodesWithText(text(R.string.home_mint_silent_title_home, "home.example")).assertCountEquals(0)
        compose.onAllNodesWithText(text(DesignR.string.mint_not_answering_short)).assertCountEquals(0)
        compose.onNodeWithText(text(R.string.home_mint_is_home)).assertExists()
        // Home updates by itself once the phone is back: nothing to try now.
        compose.onAllNodesWithText(text(DesignR.string.try_again)).assertCountEquals(0)
    }

    @Test
    fun aFailedUpdateOffersToTryAgain() {
        var refreshed = 0
        show(HomeState(activeAccountId = "a", refreshFailed = true), onRefresh = { refreshed++ })
        compose.onNodeWithText(text(R.string.home_update_failed)).assertExists()
        compose.onNodeWithText(text(DesignR.string.try_again)).performScrollTo().performClick()
        assertEquals(1, refreshed)
    }

    private fun combined(feeMsat: Long) =
        Activity(
            "op:1",
            "a",
            ActivityKind.Combined,
            1_701_000,
            feeMsat,
            "mint.example",
            null,
            true,
            2,
            automatic = true,
            status = ActivityStatus.Done,
            journalId = "1",
            createdAtMillis = 0,
        )

    @Test
    fun theHistoryIsAskedForOnlyOnItsTabAndShowsNothingUntilRead() {
        var asked = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(),
                history = {
                    asked++
                    null
                },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
            )
        }
        assertEquals("not on the wallet tab", 0, asked)
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.runOnIdle { assertTrue("asked once History is shown", asked > 0) }
        compose.onNodeWithText(text(R.string.home_empty)).assertDoesNotExist()
    }

    @Test
    fun aFeeTheMintPaidBackShowsAsARefund() {
        show(HomeState(), history = listOf(combined(-1_000)))
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.history_show_maintenance)).performClick()
        compose.onNodeWithText(text(R.string.activity_fee_refunded, "₿1"), substring = true).assertExists()
        compose.onNodeWithText(text(DesignR.string.fee, "₿"), substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "de")
    fun aRefundInGerman() {
        show(HomeState(), history = listOf(combined(-1_000)))
        compose.onNodeWithText("Verlauf").performClick()
        compose.onNodeWithText("Pflege der Scheine anzeigen").performClick()
        compose.onNodeWithText("Gebühr erstattet: 1 ₿", substring = true).assertExists()
    }

    private fun row(id: String, kind: ActivityKind, automatic: Boolean = false, counterparty: String? = null) =
        Activity(
            id,
            "a",
            kind,
            1_000_000,
            null,
            "mint.example",
            counterparty,
            true,
            2,
            automatic = automatic,
            status = ActivityStatus.Done,
            journalId = id,
            createdAtMillis = 0,
        )

    private val mixed =
        listOf(
            row("r", ActivityKind.Received),
            row("s", ActivityKind.Sent, counterparty = "bob@mint.example"),
            row("n", ActivityKind.SentNote),
            row("m", ActivityKind.MovedMint, automatic = true, counterparty = "home.example"),
            row("c", ActivityKind.Combined, automatic = true),
            row("x", ActivityKind.Split),
        )

    @Test
    fun whoDidAnEntryShowsNextToItsTitle() {
        show(HomeState(), history = mixed)
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.history_filter_maintenance)).performClick()
        compose.onAllNodesWithText(text(R.string.activity_automatic)).assertCountEquals(1)
        compose.onAllNodesWithText(text(R.string.activity_manual)).assertCountEquals(1)
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertDoesNotExist()
        // A move home that collecting did by itself is automatic too; a payment the user made says nothing.
        compose.onNodeWithText(text(R.string.history_filter_moved)).performClick()
        compose.onAllNodesWithText(text(R.string.activity_automatic)).assertCountEquals(2)
    }

    @Test
    fun aHandedOutNotesCommentShowsOnItsHistoryRow() {
        show(HomeState(), history = listOf(row("n", ActivityKind.SentNote).copy(comment = "for Anna"), row("r", ActivityKind.Received)))
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText("for Anna").assertExists()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
    }

    @Test
    fun aPaymentFromAWithdrawLinkNamesItsService() {
        show(
            HomeState(),
            history = listOf(row("r", ActivityKind.Received), row("w", ActivityKind.Received, counterparty = "lnbits.example")),
        )
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.activity_received_from, "lnbits.example")).assertExists()
        compose.onNodeWithText(text(R.string.activity_received)).assertExists()
    }

    @Test
    fun theHistoryNarrowsToAKindOfEntry() {
        show(HomeState(), history = mixed)
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.activity_split)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.activity_sent_to, "bob@mint.example")).assertExists()

        compose.onNodeWithText(text(R.string.history_filter_sent)).performClick()
        compose.onNodeWithText(text(R.string.activity_sent_to, "bob@mint.example")).assertExists()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
        compose.onNodeWithText(text(R.string.activity_moved_mint, "home.example")).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.history_filter_moved)).performClick()
        compose.onNodeWithText(text(R.string.activity_moved_mint, "home.example")).assertExists()
        compose.onNodeWithText(text(R.string.activity_split)).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.history_filter_sent)).performClick()
        compose.onNodeWithText(text(R.string.history_filter_moved)).performClick()
        compose.onNodeWithText(text(R.string.activity_split)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
    }

    @Test
    fun aBrandCanOfferOnlyTheMaintenanceSwitchOrNoFilter() {
        show(
            HomeState(historyFilter = HistoryFilterOption.Maintenance),
            history = listOf(row("n", ActivityKind.SentNote), row("m", ActivityKind.MovedMint), row("x", ActivityKind.Split)),
        )
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.history_filter_moved)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.history_filter_maintenance)).performClick()
        compose.onNodeWithText(text(R.string.activity_split)).assertExists()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
    }

    @Test
    fun withoutFiltersMaintenanceStaysHidden() {
        show(HomeState(historyFilter = HistoryFilterOption.None), history = mixed)
        compose.onNodeWithText(text(R.string.home_tab_history)).performClick()
        compose.onNodeWithText(text(R.string.history_filter_maintenance)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.activity_split)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun theFiltersInGerman() {
        show(HomeState(), history = mixed)
        compose.onNodeWithText("Verlauf").performClick()
        compose.onNodeWithText("Verschoben").performClick()
        compose.onNodeWithText("Automatisch").assertExists()
        compose.onNodeWithText("Gesendet").assertExists()
    }

    @Test
    fun aMessageSaysWhatTheWalletDidAndWhatItDidToTheBalance() {
        show(HomeState(notice = MaintenanceNotice.Combined(notes = 2, into = 1, amountMsat = 63_000, balanceChangeMsat = 1_000)))
        compose.onNodeWithText("Combined 2 notes into one of ₿63. You got ₿1 in fees back.").assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun theMessagesInGerman() {
        show(HomeState(notice = MaintenanceNotice.Split(notes = 3, into = 6, balanceChangeMsat = null)))
        compose.onNodeWithText("3 Scheine in 6 aufgeteilt").assertExists()
    }

    private fun unknown(askedAtMillis: Long = 0, graceEndsAtMillis: Long = System.currentTimeMillis() + 60 * 60_000) =
        AccountMint(
            "mint.example",
            true,
            0,
            0,
            0,
            trusted = true,
            unknownCount = 2,
            unknownMsat = 5_000,
            unknownAskedAtMillis = askedAtMillis,
            unknownGraceEndsAtMillis = graceEndsAtMillis,
        )

    @Test
    fun askingAgainAlwaysHasAnAnswer() {
        show(HomeState(unknownNotes = listOf(unknown()), unknownCheck = UnknownCheck.Still(2)))
        compose.onNodeWithText(plural(R.plurals.notice_unknown_still, 2)).assertExists()
    }

    @Test
    fun aMintThatDidNotAnswerIsNamed() {
        show(HomeState(unknownCheck = UnknownCheck.Unreachable("mint.example")))
        compose.onNodeWithText(text(R.string.notice_unknown_unreachable, "mint.example")).assertExists()
    }

    @Test
    fun aMintThatDidNotAnswerIsNotNamedWhenItIsNotKnownWhich() {
        show(HomeState(unknownCheck = UnknownCheck.Unreachable(null)))
        compose.onNodeWithText(text(R.string.notice_unknown_unreachable_unnamed)).assertExists()
    }

    @Test
    fun notesBackInTheBalanceAreTold() {
        show(HomeState(unknownCheck = UnknownCheck.Back(1)))
        compose.onNodeWithText(plural(R.plurals.notice_unknown_back, 1, 1)).assertExists()
    }

    @Test
    fun theUnknownNotesCardSaysWhatIsOutOfTheBalance() {
        show(HomeState(unknownNotes = listOf(unknown())))
        compose.onNodeWithText(text(DesignR.string.attention_unknown_line, "₿5")).assertExists()
    }

    @Test
    fun aHiddenBalanceHidesTheUnknownNotesAmountToo() {
        show(HomeState(unknownNotes = listOf(unknown()), balanceHidden = true))
        compose.onNodeWithText(text(DesignR.string.attention_unknown_line_hidden)).assertExists()
        compose.onNodeWithText("₿5", substring = true).assertDoesNotExist()
    }

    @Test
    fun withATabEveryNotesAlertShowsItsPageInTheTab() {
        var opened = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(unknownNotes = listOf(unknown())),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                notesTab =
                    NotesTabSlot(refreshing = false, onRefresh = {}, content = { Text("the notes") }, onOpenAttention = { opened++ }),
            )
        }
        compose.onNodeWithText(text(DesignR.string.check_again)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.attention_show)).performClick()
        compose.onNodeWithText("the notes").assertExists()
        assertEquals(1, opened)
    }

    @Test
    fun withTheNotesOnAPageOfTheirOwnAKeyChangeShowsThatPage() {
        var opened = 0
        var details = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(keyChangedHost = "mint.example"),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onOpenMint = { details++ },
                onOpenNotesAttention = { opened++ },
            )
        }
        compose.onNodeWithText(text(DesignR.string.attention_key_changed_line)).assertExists()
        compose.onNodeWithText(text(DesignR.string.details)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.attention_show)).performClick()
        assertEquals(1, opened)
        assertEquals(0, details)
    }

    @Test
    fun withoutANotesViewTheUnknownNotesCardOnlyAsksAgain() {
        var asked = 0
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(unknownNotes = listOf(unknown())),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onRecheckUnknown = { asked++ },
            )
        }
        compose.onNodeWithText(text(DesignR.string.attention_show)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.check_again)).performClick()
        assertEquals(1, asked)
    }

    @Test
    fun withoutNotesOnlyTheBalanceIsTold() {
        show(HomeState(notice = MaintenanceNotice.BalanceChanged(-1_000)))
        compose.onNodeWithText(text(R.string.notice_fees_paid, "₿1")).assertExists()
    }

    @Test
    fun detailsShowNoteMaintenanceInTheHistoryEvenWithoutFilters() {
        var shown = false
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(
                    historyFilter = HistoryFilterOption.None,
                    notice = MaintenanceNotice.Split(1, 2, -1_000),
                ),
                history = { listOf(row("x", ActivityKind.Split), row("n", ActivityKind.SentNote)) },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onNoticeShown = { shown = true },
            )
        }
        compose.onNodeWithText(text(DesignR.string.details)).performClick()
        compose.onNodeWithText(text(R.string.activity_split)).assertExists()
        compose.onNodeWithText(text(R.string.activity_sent_note)).assertExists()
        assertEquals(true, shown)
        // Turned off, maintenance is hidden again, and so is its switch.
        compose.onNodeWithText(text(R.string.history_filter_maintenance)).performClick()
        compose.onNodeWithText(text(R.string.activity_split)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.history_filter_maintenance)).assertDoesNotExist()
    }

    /** Home with [state], changeable by the test while it is shown. */
    private fun showLive(initial: HomeState): (HomeState) -> Unit {
        var state by mutableStateOf(initial)
        compose.setContent {
            HomeScreen(
                "Wallet",
                state,
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
            )
        }
        return {
            state = it
            // A write from the test is seen by the next frame, as one from the app is.
            Snapshot.sendApplyNotifications()
        }
    }

    @Test
    fun aBalanceNotReadYetIsNotShownAsNothing() {
        show(HomeState(loaded = false, activeAccountId = "a"))
        compose.onNodeWithText("₿0").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
    }

    @Test
    fun aBalanceShownBeforeTheLoadingScreenCountsOnToTheNewOne() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 2_000_000))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("₿2,000").assertExists()

        // The refresh found a payment, and the note maintenance it starts covers the balance right after.
        set(HomeState(activeAccountId = "a", balanceMsat = 7_000_000))
        compose.mainClock.advanceTimeByFrame()
        set(HomeState(activeAccountId = "a", balanceMsat = 7_000_000, task = WalletTask.Updating))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertExists()

        // Back from under the loading screen, the balance counts on from the figure seen before.
        set(HomeState(activeAccountId = "a", balanceMsat = 7_000_000))
        compose.mainClock.advanceTimeBy(SHOWN_AT_LEAST)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertDoesNotExist()
        compose.onNodeWithText("₿7,000").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("₿7,000").assertExists()
    }

    @Test
    fun workThatTakesAWhileShowsTheLoadingScreenInsteadOfTheBalance() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 845_000, task = WalletTask.Updating))
        compose.mainClock.advanceTimeByFrame()
        // Never shown yet: not shown stale either.
        compose.onNodeWithText("₿845").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_working_updating)).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertExists()
        compose.onNodeWithText("₿845").assertDoesNotExist()

        set(HomeState(activeAccountId = "a", balanceMsat = 900_000, task = WalletTask.Maintaining(MaintenanceStep.Combining, "single")))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.home_working_combining)).assertExists()

        // The work ended just after the loading screen came up: it stays for its shortest time rather than blinking.
        set(HomeState(activeAccountId = "a", balanceMsat = 900_000))
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.home_working_combining)).assertExists()
        compose.onNodeWithText("₿900").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(SHOWN_AT_LEAST)
        compose.onNodeWithText(text(R.string.home_working_combining)).assertDoesNotExist()
        compose.onNodeWithText("₿900").assertExists()
    }

    @Test
    fun figuresThatTakeAWhileToReadShowTheLoadingIndicator() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 845_000, loaded = false))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER / 2)
        compose.onNodeWithContentDescription(text(DesignR.string.loading)).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(SHOWN_AFTER)
        compose.onNodeWithContentDescription(text(DesignR.string.loading)).assertExists()
        compose.onNodeWithText("₿845").assertDoesNotExist()
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000))
        compose.mainClock.advanceTimeBy(SHOWN_AT_LEAST)
        compose.onNodeWithContentDescription(text(DesignR.string.loading)).assertDoesNotExist()
        compose.onNodeWithText("₿845").assertExists()
    }

    @Test
    fun aSlowStartIsOneWaitThroughTheRefreshAlreadyRunning() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 845_000, loaded = false))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + SHOWN_AT_LEAST + 100)
        compose.onNodeWithContentDescription(text(DesignR.string.loading)).assertExists()
        // The figures are read while the first refresh runs: they don't show between the two waits.
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000, refreshing = true))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER / 2)
        compose.onNodeWithText("₿845").assertDoesNotExist()
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000, refreshing = true, task = WalletTask.Updating))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER / 2)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertExists()
        compose.onNodeWithText("₿845").assertDoesNotExist()
        set(HomeState(activeAccountId = "a", balanceMsat = 900_000))
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("₿900").assertExists()
    }

    @Test
    fun aQuickStartShowsTheBalanceAtOnceWhileItRefreshes() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 845_000, loaded = false))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER / 2)
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000, refreshing = true))
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("₿845").assertExists()
    }

    @Test
    fun quickWorkLeavesTheBalanceOnScreen() {
        compose.mainClock.autoAdvance = false
        val set = showLive(HomeState(activeAccountId = "a", balanceMsat = 845_000))
        compose.mainClock.advanceTimeByFrame()
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000, task = WalletTask.Updating))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER / 2)
        compose.onNodeWithText("₿845").assertExists()
        set(HomeState(activeAccountId = "a", balanceMsat = 845_000))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertDoesNotExist()
        compose.onNodeWithText("₿845").assertExists()
    }

    @Test
    fun checkingTheNotesCountsThemOff() {
        compose.mainClock.autoAdvance = false
        @Suppress("IgnoredReturnValue") // The setter isn't needed: the page stays as first drawn.
        showLive(HomeState(task = WalletTask.CheckingNotes(2, 5)))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText("Checking note 3 of 5…").assertExists()
    }

    @Test
    fun aStrategyNamesItsOwnSteps() {
        compose.mainClock.autoAdvance = false
        @Suppress("IgnoredReturnValue") // The setter isn't needed: the page stays as first drawn.
        showLive(HomeState(task = WalletTask.Maintaining(MaintenanceStep.Splitting, "small"), strategyText = R.string.home_send))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText(text(R.string.home_send)).assertExists()
        compose.onNodeWithText(text(R.string.home_working_splitting)).assertDoesNotExist()
    }

    @Test
    fun withoutNotesMaintenanceIsUpdatingTheBalance() {
        compose.mainClock.autoAdvance = false
        show(HomeState(task = WalletTask.Maintaining(MaintenanceStep.Combining, "single"), notesVisible = false))
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText(text(R.string.home_working_updating)).assertExists()
    }

    @Test
    fun aBrandDrawsTheLoadingScreenKnowingTheTask() {
        val design =
            object : BrandDesign {
                @Composable
                override fun Decoration(anchor: Anchor, context: DecorationContext, default: @Composable () -> Unit) {
                    if (anchor == Anchor.Loading) Text("brand: ${context.status}") else default()
                }
            }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides design) {
                HomeScreen(
                    "Wallet",
                    HomeState(task = WalletTask.Updating),
                    history = { emptyList() },
                    onSend = {},
                    onReceive = {},
                    onRefresh = {},
                    onSettings = {},
                    onBackup = {},
                    onDismissBackup = {},
                    accountActions = AccountActions({}, {}, {}),
                )
            }
        }
        compose.mainClock.advanceTimeBy(SHOWN_AFTER + 100)
        compose.onNodeWithText("brand: ${WalletStatus.Working(WalletTask.Updating)}", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(text(R.string.home_working_updating)).assertExists()
    }

    private fun received(
        id: String,
        state: ReceivedState,
        amountMsat: Long? = 2_000_000,
        declaredMsat: Long? = null,
        lockedUntil: Long? = null,
    ) =
        ReceivedNote(
            id.padEnd(64, '0'),
            "a",
            "mint.example",
            "w",
            "k1",
            null,
            declaredMsat,
            amountMsat,
            lockedUntil,
            null,
            state,
            null,
            1,
            1,
        )

    @Test
    fun aLockedNotePastItsDateNeedsYouOnHomeAsInTheNotesView() {
        show(
            HomeState(activeAccountId = "a", received = listOf(received("r1", ReceivedState.Locked, lockedUntil = 1))),
            withNotesTab = true,
        )
        compose.onNodeWithText(text(DesignR.string.received_title)).assertExists()
    }

    @Test
    fun aNoteNotClaimedYetIsOneLineNextToTheBalanceNotInIt() {
        show(
            HomeState(
                activeAccountId = "a",
                received =
                    listOf(
                        received("r1", ReceivedState.Waiting),
                        received("r2", ReceivedState.Locked, null, 1_000_000, lockedUntil = Long.MAX_VALUE),
                    ),
            ),
            withNotesTab = true,
        )
        compose.onNodeWithText("₿0").assertExists()
        compose.onNodeWithText(text(DesignR.string.received_total, "₿3,000")).assertExists()
        // Only waiting: the notes view lists them, Home says nothing more.
        compose.onNodeWithText(text(DesignR.string.received_title)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.received_waiting)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.received_hint)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
    }

    @Test
    fun withANotesTabANoteThatNeedsYouStillGetsTheCard() {
        show(HomeState(activeAccountId = "a", received = listOf(received("r1", ReceivedState.KeyChanged))), withNotesTab = true)
        compose.onNodeWithText(text(DesignR.string.received_title)).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_hint)).assertDoesNotExist()
    }

    @Test
    fun withoutANotesTabWaitingNotesStayOnHome() {
        show(
            HomeState(
                activeAccountId = "a",
                received = listOf(received("r1", ReceivedState.Waiting), received("r2", ReceivedState.Locked, null, 1_000_000)),
            )
        )
        compose.onNodeWithText(text(DesignR.string.received_title)).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_waiting)).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_unconfirmed, "₿1,000")).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_locked)).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_hint)).assertDoesNotExist()
    }

    @Test
    fun torStartingShowsPercent() {
        show(
            HomeState(
                activeAccountId = "a",
                offline = true,
                tor = TorNote.Connecting(40),
                mints = listOf(mint("home.example", 5_000, home = true)),
            )
        )
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 40)).assertExists()
        compose.onNodeWithText(text(R.string.home_offline)).assertDoesNotExist()
        compose.onAllNodesWithText(text(DesignR.string.try_again)).assertCountEquals(0)
    }

    @Test
    fun torFailedShowsRetry() {
        var refreshed = 0
        show(
            HomeState(activeAccountId = "a", tor = TorNote.Failed, mints = listOf(mint("home.example", 5_000, home = true))),
            onRefresh = { refreshed++ },
        )
        compose.onNodeWithText(text(DesignR.string.tor_failed)).assertExists()
        compose.onNodeWithText(text(DesignR.string.try_again)).performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun offlineAWaitingNoteSaysItIsClaimedWhenBackOnline() {
        show(HomeState(activeAccountId = "a", offline = true, received = listOf(received("r1", ReceivedState.Waiting))))
        compose.onNodeWithText(text(DesignR.string.received_waiting_offline)).assertExists()
        compose.onNodeWithText(text(R.string.home_offline)).assertExists()
    }

    @Test
    fun aWaitingNoteOnASilentMintTheAccountHoldsNothingOnSaysSo() {
        show(
            HomeState(
                activeAccountId = "a",
                notAnsweringHosts = setOf("mint.example"),
                received = listOf(received("r1", ReceivedState.Waiting)),
            )
        )
        compose.onNodeWithText(text(DesignR.string.received_waiting_mint, "mint.example")).assertExists()
    }

    @Test
    fun notesHandedOutAndNotClaimedYetAreShownUnderTheBalanceAndLeadToHistoryWithoutANotesTab() {
        show(HomeState(activeAccountId = "a", balanceMsat = 5_000_000, sharedMsat = 3_000_000))
        compose.onNodeWithText("₿5,000").assertExists()
        compose.onNodeWithText(text(R.string.home_wallet_empty)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.handed_out_total, "₿3,000")).performClick()
        compose.onNodeWithText(text(DesignR.string.handed_out_total, "₿3,000")).assertDoesNotExist()
        compose.onAllNodesWithText(text(R.string.home_tab_history)).assertCountEquals(2)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aBalanceOnSeveralMintsIsShownPerMintAndEachLeadsToItsPage() {
        var opened: String? = null
        val mints = listOf(AccountMint("a.example", true, 6_000_000, 1, 0, true), AccountMint("b.example", false, 2_000_000, 2, 0, true))
        show(HomeState(activeAccountId = "a", balanceMsat = 8_000_000, mints = mints), onOpenMint = { opened = it })
        compose.onNodeWithText("₿8,000").assertExists()
        compose.onNodeWithText("₿6,000").assertExists()
        compose.onNodeWithText(text(R.string.home_mint_is_home)).assertExists()
        // A tap opens the row; its page is one of what it offers.
        compose.onNodeWithText("b.example").performClick()
        assertEquals(null, opened)
        compose
            .onNodeWithText("b.example")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.home_mint_opened)))
        compose.onNodeWithText("b.example").performCustomAccessibilityActionWithLabel(text(DesignR.string.details))
        assertEquals("b.example", opened)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aMintsRowPaysFromItOrReceivesOnIt() {
        val sent = mutableListOf<String>()
        val received = mutableListOf<String>()
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(
                    activeAccountId = "a",
                    balanceMsat = 8_000_000,
                    mints = listOf(mint("a.example", 6_000_000, home = true), mint("b.example", 2_000_000)),
                    receiveHosts = setOf("a.example", "b.example"),
                ),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                mintRow = MintRowActions(onSend = { sent += it }, onReceive = { received += it }),
            )
        }
        compose.onNodeWithText("b.example").performClick()
        // The row's Send, above Home's own.
        compose.onAllNodesWithText(text(R.string.home_mint_send)).onFirst().performClick()
        compose.onNodeWithText("a.example").performCustomAccessibilityActionWithLabel(text(R.string.home_mint_receive))
        assertEquals(listOf("b.example"), sent)
        assertEquals(listOf("a.example"), received)
    }

    @Test
    fun aMintsRowOffersOnlyWhatCanBeDoneThere() {
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 2_000_000,
                mints = listOf(mint("a.example", 0, home = true), mint("b.example", 2_000_000)),
                // The brand doesn't let b.example hold money: nothing is received there.
                receiveHosts = setOf("a.example"),
            )
        )
        val send = text(R.string.home_mint_send)
        val receive = text(R.string.home_mint_receive)
        compose.onNodeWithText("a.example").assert(offers(listOf(receive, text(DesignR.string.details))))
        compose.onNodeWithText("b.example").assert(offers(listOf(send, text(DesignR.string.details))))
    }

    @Test
    fun aMintWhoseKeyChangedOffersOnlyItsDetails() {
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 2_000_000,
                mints = listOf(mint("a.example", 0, home = true), mint("b.example", 2_000_000)),
                receiveHosts = setOf("a.example", "b.example"),
                keyChangedHosts = setOf("b.example"),
            )
        )
        compose.onNodeWithText("b.example").assert(offers(listOf(text(DesignR.string.details))))
    }

    @Test
    fun moneyOnAMintWhoseKeyChangedIsSaidUnderTheTotalOnItsRowAndInTheCard() {
        var opened: String? = null
        val state =
            HomeState(
                activeAccountId = "a",
                balanceMsat = 2_298_000,
                mints = listOf(mint("a.example", 2_000_000, home = true), mint("b.example", 298_000)),
                keyChangedHosts = setOf("b.example"),
            )
        show(state, onOpenMint = { opened = it })
        compose.onNodeWithText(text(R.string.home_key_changed_title, "b.example")).assertExists()
        compose.onNodeWithText(text(DesignR.string.key_mismatch_short)).assertExists()
        compose.onNodeWithText(text(R.string.home_key_changed_part, "₿298")).performClick()
        assertEquals("b.example", opened)
    }

    @Test
    fun withTheBalanceHiddenTheLineUnderItNamesNoAmount() {
        val state =
            HomeState(
                activeAccountId = "a",
                balanceMsat = 298_000,
                balanceHidden = true,
                mints = listOf(mint("a.example", 298_000, home = true)),
                keyChangedHosts = setOf("a.example"),
            )
        show(state)
        compose.onNodeWithText(text(R.string.home_key_changed_part_title)).assertExists()
        compose.onNodeWithText(text(R.string.home_key_changed_part, "₿298")).assertDoesNotExist()
    }

    @Test
    fun anotherMintsRowWithAChangedKeyShowsTheWarning() {
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 2_298_000,
                mints = listOf(mint("a.example", 2_000_000, home = true), mint("b.example", 298_000)),
                keyChangedHosts = setOf("b.example"),
            )
        )
        assertEquals(1, shownWarnings())
    }

    @Test
    fun theHomeRowWithAChangedKeyShowsTheWarningAndStillSaysItIsHome() {
        show(
            HomeState(
                activeAccountId = "a",
                balanceMsat = 2_000_000,
                mints = listOf(mint("a.example", 2_000_000, home = true), mint("b.example", 0)),
                keyChangedHosts = setOf("a.example"),
            )
        )
        assertEquals(1, shownWarnings())
        compose.onNodeWithText(text(R.string.home_mint_is_home_key_changed)).assertExists()
    }

    @Test
    fun rowsWithMatchingKeysShowNoWarning() {
        show(HomeState(activeAccountId = "a", balanceMsat = 2_000, mints = listOf(mint("a.example", 2_000, home = true))))
        assertEquals(0, shownWarnings())
    }

    /** Key warnings drawn on the screen; a list row may also lay one out at no size, to measure it. */
    private fun shownWarnings() =
        compose.onAllNodes(hasTestTag(MINT_KEY_WARNING_TAG), useUnmergedTree = true).fetchSemanticsNodes().count { it.size.width > 0 }

    private fun offers(labels: List<String>) =
        SemanticsMatcher("offers $labels") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }?.map { it.label } == labels
        }

    @Test
    fun manyMintsShareALastRowThatLeadsToTheAccountsMints() {
        var opened = 0
        val mints =
            listOf(AccountMint("home.example", true, 0, 0, 0, true)) +
                (1..5).map { AccountMint("m$it.example", false, 1_000_000L * (6 - it), 1, 0, true) }
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(activeAccountId = "a", balanceMsat = 15_000_000, mints = mints),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                onOpenMints = { opened++ },
            )
        }
        // The home mint has its row though empty, then the two largest; the other three share a row.
        compose.onNodeWithText("home.example").assertExists()
        compose.onNodeWithText("m2.example").assertExists()
        compose.onNodeWithText("m3.example").assertDoesNotExist()
        compose.onNodeWithText("₿6,000").assertExists()
        compose.onNodeWithText(plural(R.plurals.home_more_mints, 3, 3)).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun theAccountMarkHasTheRefreshButtonsPlace() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        val savings = AccountSummary(Account("b", "Savings", 1, walletId = "a", index = 1), 0)
        show(HomeState(accounts = listOf(main, savings), activeAccountId = "a"))
        compose.onNodeWithContentDescription(text(DesignR.string.refresh)).assertDoesNotExist()
    }

    @Test
    fun anAppOfOneAccountKeepsTheRefreshButton() {
        val main = AccountSummary(Account("a", "Main", 0), 0)
        show(HomeState(accounts = listOf(main), activeAccountId = "a", showAccounts = false))
        compose.onNodeWithContentDescription(text(DesignR.string.refresh)).assertExists()
    }

    @Test
    fun aBalanceOnOneMintIsTheTotalAlone() {
        show(
            HomeState(activeAccountId = "a", balanceMsat = 6_000_000, mints = listOf(AccountMint("a.example", true, 6_000_000, 1, 0, true)))
        )
        compose.onNodeWithText("a.example").assertDoesNotExist()
    }

    @Test
    fun nothingHandedOutSaysNothingAndAHiddenBalanceHidesItsAmount() {
        show(HomeState(activeAccountId = "a", balanceMsat = 5_000_000, balanceHidden = true, sharedMsat = 3_000_000))
        compose.onNodeWithText("₿3,000", substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.handed_out_title)).assertExists()
    }

    @Test
    fun aLockedNoteCanBeArchivedOnlyOnceItsLockHasPassed() {
        var archived: String? = null
        // Still locked (2100): it only waits. Past its lock (1970) and still not claimed: the mint keeps refusing it, the user may put it
        // aside.
        val waiting = received("r1", ReceivedState.Locked, lockedUntil = 4_102_444_800_000)
        val stuck = received("r2", ReceivedState.Locked, lockedUntil = 1_000)
        show(
            HomeState(activeAccountId = "a", received = listOf(waiting, stuck)),
            received = ReceivedNoteActions(archive = { archived = it }),
        )
        compose.onAllNodesWithText(text(DesignR.string.received_archive)).assertCountEquals(1)
        compose.onNodeWithText(text(DesignR.string.received_archive)).performScrollTo().performClick()
        assertEquals(stuck.id, archived)
    }

    @Test
    fun aHiddenBalanceHidesWhatIsIncomingToo() {
        show(HomeState(activeAccountId = "a", balanceHidden = true, received = listOf(received("r1", ReceivedState.Waiting))))
        compose.onNodeWithText("₿5", substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.received_waiting)).assertExists()
    }

    @Test
    fun aHiddenBalanceStillSaysSomethingIsIncomingInOneLineWithANotesTab() {
        show(
            HomeState(activeAccountId = "a", balanceHidden = true, received = listOf(received("r1", ReceivedState.Waiting))),
            withNotesTab = true,
        )
        compose.onNodeWithText("₿5", substring = true).assertDoesNotExist()
        // The line under the balance, without its amount; no card repeats it.
        compose.onAllNodesWithText(text(DesignR.string.received_title)).assertCountEquals(1)
        compose.onNodeWithText(text(DesignR.string.received_waiting)).assertDoesNotExist()
    }

    @Test
    fun aNoteSomeoneElseSpentCanBeRemoved() {
        var dismissed: String? = null
        val gone = received("r1", ReceivedState.Gone)
        compose.setContent {
            HomeScreen(
                "Wallet",
                HomeState(activeAccountId = "a", received = listOf(gone)),
                history = { emptyList() },
                onSend = {},
                onReceive = {},
                onRefresh = {},
                onSettings = {},
                onBackup = {},
                onDismissBackup = {},
                accountActions = AccountActions({}, {}, {}),
                received = ReceivedNoteActions(remove = { dismissed = it }),
            )
        }
        compose.onNodeWithText(text(DesignR.string.received_gone)).assertExists()
        compose.onNodeWithText("received, not claimed yet", substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.received_dismiss)).performClick()
        assertEquals(gone.id, dismissed)
    }

    @Test
    fun aNoteKeptForAChangedKeyLeadsToTheMintsDetails() {
        var opened: String? = null
        show(HomeState(activeAccountId = "a", received = listOf(received("r1", ReceivedState.KeyChanged))), onOpenMint = { opened = it })
        compose.onNodeWithText(text(R.string.home_key_changed_title, "mint.example")).assertExists()
        compose.onNodeWithText("The signing key of its mint doesn't match the one your wallet knows", substring = true).assertExists()
        compose.onNodeWithText(text(DesignR.string.received_total, "₿2,000")).assertExists()
        compose.onNodeWithText(text(DesignR.string.details)).performClick()
        assertEquals("mint.example", opened)
    }

    @Test
    fun onlyANoteThatNeedsYouCanBeArchived() {
        var archived: String? = null
        val waiting = received("r1", ReceivedState.Waiting)
        val changed = received("r2", ReceivedState.KeyChanged)
        show(
            HomeState(activeAccountId = "a", received = listOf(waiting, changed)),
            received = ReceivedNoteActions(archive = { archived = it }),
        )
        // The one that only waits offers nothing: the wallet claims it. The one whose mint's key changed can be put aside.
        compose.onAllNodesWithText(text(DesignR.string.received_archive)).assertCountEquals(1)
        compose.onNodeWithText(text(DesignR.string.received_archive)).performScrollTo().performClick()
        assertEquals(changed.id, archived)
    }

    private companion object {
        /** The loading times a test gets (LocalLoadingTimes). */
        const val SHOWN_AFTER = 400L
        const val SHOWN_AT_LEAST = 500L
    }
}
