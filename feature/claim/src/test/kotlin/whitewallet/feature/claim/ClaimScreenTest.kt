package whitewallet.feature.claim

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.PublicKey
import fr.acinq.secp256k1.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import whitewallet.brand.WalletStatus
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.BrandDesign
import whitewallet.brand.ui.DecorationContext
import whitewallet.brand.ui.LocalBrandDesign
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.designsystem.formatAmount
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.TorNote
import whitewallet.core.model.UnclaimedReason
import whitewallet.core.wallet.ClaimFailure
import whitewallet.core.wallet.ClaimPreview
import whitewallet.core.wallet.ClaimResult
import whitewallet.core.wallet.FaucetState
import whitewallet.core.wallet.MeltProblem
import whitewallet.core.wallet.PayProblem
import whitewallet.core.wallet.ReclaimResult
import whitewallet.core.wallet.WithdrawLink
import whitewallet.lnurlcash.Spend
import whitewallet.lnurlcash.protocol.NoteInfo
import whitewallet.lnurlcash.protocol.NoteLink
import whitewallet.lnurlcash.protocol.RejectionKind

@RunWith(RobolectricTestRunner::class)
class ClaimScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(state: ClaimState, onCheck: () -> Unit = {}, onTakeBack: () -> Unit = {}) = compose.setContent {
        ClaimScreen(state, onBack = {}, onInputChange = {}, onCheck = onCheck, onClaim = {}, onTakeBack = onTakeBack)
    }

    private val ready =
        ClaimPreview.Ready(
            NoteLink("https://other.example/w", Spend.Bearer(ByteVector32(Hex.decode("66".repeat(32)))), 5_000_000, null),
            NoteInfo(
                "https://other.example/cb",
                5_000_000,
                PublicKey(Hex.decode("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")),
                null,
            ),
            amountMsat = 5_000_000,
            certified = true,
            isOwnMint = false,
            trusted = true,
        )

    @Test
    fun inDeveloperModeTheFaucetMakesANoteOnAnyLocalMint() {
        val asked = mutableListOf<String>()
        val mints = listOf("localhost:8111", "localhost:8112")
        var label = ""
        compose.setContent {
            label = stringResource(R.string.regtest_note, formatAmount(FAUCET_SATS * 1_000), "localhost:8112")
            ClaimScreen(
                ClaimState(faucetMints = mints),
                onBack = {},
                onInputChange = {},
                onCheck = {},
                onClaim = {},
                onFaucet = { asked += it },
            )
        }
        compose.onNodeWithText(label).performScrollTo().performClick()
        assertEquals(listOf("localhost:8112"), asked)
    }

    @Test
    fun inDeveloperModeTheFaucetMakesAWithdrawLink() {
        var asked = 0
        var label = ""
        compose.setContent {
            label = stringResource(R.string.regtest_withdraw_link, formatAmount(FAUCET_SATS * 1_000))
            ClaimScreen(
                ClaimState(faucetMints = listOf("localhost:8111")),
                onBack = {},
                onInputChange = {},
                onCheck = {},
                onClaim = {},
                onFaucetWithdraw = { asked++ },
            )
        }
        compose.onNodeWithText(label).performScrollTo().performClick()
        assertEquals(1, asked)
    }

    @Test
    fun withoutDeveloperModeThereIsNoFaucet() {
        show(ClaimState())
        compose.onNodeWithText("localhost", substring = true).assertDoesNotExist()
        compose.onNodeWithText("regtest", substring = true).assertDoesNotExist()
    }

    @Test
    fun aFaucetThatMadeNoNoteSaysWhy() {
        show(ClaimState(faucetMints = listOf("localhost:8112"), faucet = FaucetState(error = "connection refused")))
        compose.onNodeWithText(text(R.string.regtest_note_failed, "connection refused")).assertExists()
    }

    @Test
    fun aCheckedNoteHasNoFaucetButtons() {
        show(ClaimState(input = "x", preview = ready, faucetMints = listOf("localhost:8112")))
        compose.onNodeWithText("localhost:8112", substring = true).assertDoesNotExist()
    }

    @Test
    fun aCheckedNoteSaysWhereItIsAndWhetherItsMintIsTrusted() {
        show(ClaimState(input = "x", preview = ready))
        compose.onNodeWithText(text(R.string.claim_mint, "other.example")).assertExists()
        compose.onNodeWithText(text(R.string.claim_trusted)).assertExists()
        compose.onNodeWithText(text(R.string.claim_other_mint, "other.example")).assertExists()
        compose.onNodeWithText("certified", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun checkNeedsALink() {
        show(ClaimState())
        compose.onNodeWithText(text(R.string.claim_check)).assertIsNotEnabled()
        compose.onNodeWithText(text(DesignR.string.scan_qr)).assertIsEnabled()
    }

    @Test
    fun aLinkIsChecked() {
        var checked = false
        show(ClaimState(input = "lnurlw://mint.example/w?k1=00"), onCheck = { checked = true })
        compose.onNodeWithText(text(R.string.claim_check)).performClick()
        assertTrue(checked)
    }

    @Test
    fun theUsersOwnSharedNoteIsTakenBackNotClaimed() {
        var takenBack = false
        show(
            ClaimState(
                input = "x",
                preview = ClaimPreview.OwnShared("q", 5_000_000, reachable = true, certified = true, host = "mint.example"),
            ),
            onTakeBack = { takenBack = true },
        )
        compose.onNodeWithText(text(R.string.claim_own_shared)).assertExists()
        compose.onAllNodesWithText("Claim", substring = true).assertCountEquals(2) // the title and "Claim … yourself"
        compose.onNodeWithText(text(R.string.claim_keep)).assertDoesNotExist()
        compose.onNode(takeBackButton()).performScrollTo().performClick()
        assertTrue(takenBack)
    }

    /** The "Claim … yourself" button, by its string's words around the amount, in any language. */
    private fun takeBackButton() =
        text(R.string.claim_take_back, "\u0000")
            .split("\u0000")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .fold(hasClickAction()) { matcher, words ->
                matcher and hasText(words, substring = true)
            }

    @Test
    fun theUsersOwnSharedNoteItsMintDidNotAnswerForOffersNothingButToCheckAgain() {
        show(
            ClaimState(
                input = "x",
                preview = ClaimPreview.OwnShared("q", 5_000_000, reachable = false, certified = true, host = "mint.example"),
            )
        )
        compose.onNodeWithText(text(R.string.claim_own_offline)).assertExists()
        compose.onNode(takeBackButton()).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_keep)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_check)).assertIsEnabled()
    }

    @Test
    fun theUsersOwnSharedNoteOpenedOfflineBlamesTheConnectionNotTheMint() {
        show(
            ClaimState(
                input = "x",
                preview = ClaimPreview.OwnShared("q", 5_000_000, reachable = false, certified = true, host = "mint.example"),
                offline = true,
            )
        )
        compose.onNodeWithText(text(R.string.claim_own_phone_offline)).assertExists()
        compose.onNodeWithText(text(R.string.claim_own_offline)).assertDoesNotExist()
    }

    /** The anchors the screen asks the brand for, with their status. */
    private val decorated = mutableListOf<Pair<Anchor, WalletStatus>>()

    private fun showDecorated(state: ClaimState, onBack: () -> Unit = {}) = compose.setContent {
        val design =
            object : BrandDesign {
                @Composable
                override fun Decoration(anchor: Anchor, context: DecorationContext, default: @Composable () -> Unit) {
                    decorated += anchor to context.status
                }
            }
        CompositionLocalProvider(LocalBrandDesign provides design) {
            ClaimScreen(state, onBack = onBack, onInputChange = {}, onCheck = {}, onClaim = {})
        }
    }

    @Test
    fun aClaimedNoteEndsOnTheSuccessScreenAsMoneyReceived() {
        var done = 0
        showDecorated(
            ClaimState(input = "x", preview = ready, result = ClaimResult.Claimed(5_000_000, certified = true)),
            onBack = { done++ },
        )
        assertEquals(listOf(Anchor.NoteClaimed to WalletStatus.PaymentReceived(5_000_000)), decorated.distinct())
        compose.onNodeWithText(text(R.string.claim_success_title)).assertExists()
        compose.onNodeWithText(text(DesignR.string.done)).performClick()
        assertEquals(1, done)
    }

    @Test
    fun aNoteTakenBackEndsOnTheSuccessScreen() {
        showDecorated(ClaimState(takenBack = ReclaimResult.Reclaimed(5_000_000)))
        assertEquals(listOf(Anchor.NoteTakenBack to WalletStatus.Done(5_000_000)), decorated.distinct())
        compose.onNodeWithText(text(DesignR.string.take_back_done_title)).assertExists()
    }

    @Test
    fun aKeptNoteIsNoSuccess() {
        val note = ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.Waiting, null, 1, 1)
        showDecorated(ClaimState(result = ClaimResult.Kept(note)))
        assertTrue(decorated.none { it.first == Anchor.NoteClaimed })
        compose.onNodeWithText(text(R.string.claim_kept)).assertExists()
    }

    @Test
    fun aRefusalWithoutTheMintsWordsNamesNoReasonOfTheApps() {
        show(ClaimState(result = ClaimResult.Failed(RejectionKind.RateLimited, null)))
        compose.onNodeWithText(text(R.string.claim_failed_plain)).assertExists()
        compose.onNodeWithText("RateLimited", substring = true).assertDoesNotExist()
    }

    private val mintSays = "Note already spent."

    /** [title] as the heading, each of [lines], and Done: the outcome's own screen. */
    private fun showsOutcome(state: ClaimState, title: Int, vararg lines: String) {
        show(state)
        compose.onNodeWithText(text(title)).assertExists()
        lines.forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText(text(DesignR.string.done)).assertExists()
        compose.onNodeWithText(text(R.string.claim_input)).assertDoesNotExist()
    }

    @Test
    fun aNoteGoneForGoodSaysItIsSpentAndNothingWasAdded() =
        showsOutcome(
            ClaimState(result = ClaimResult.Failed(RejectionKind.AlreadyInUse, mintSays, ClaimFailure.Spent)),
            R.string.claim_spent,
            text(R.string.claim_nothing_added),
            text(DesignR.string.mint_message, mintSays),
        )

    @Test
    fun aNoteTriedAgainIsAWaitNotAFailure() =
        showsOutcome(
            ClaimState(result = ClaimResult.Failed(RejectionKind.RateLimited, "slow down", ClaimFailure.Retrying)),
            DesignR.string.not_claimed_yet_title,
            text(R.string.claim_retry_hint),
            text(DesignR.string.mint_message, "slow down"),
        )

    @Test
    fun aLinkNotReceivedOverLightningSaysNothingWasReceived() =
        showsOutcome(
            ClaimState(preview = melt(), result = ClaimResult.Failed(RejectionKind.Other, null)),
            R.string.claim_nothing_received,
        )

    @Test
    fun aKeptNoteHasAShortTitleAndSaysWhy() {
        val note = ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.Waiting, null, 1, 1)
        showsOutcome(
            ClaimState(result = ClaimResult.Kept(note)),
            R.string.claim_kept_title,
            text(R.string.claim_kept),
            text(R.string.claim_kept_hint),
        )
    }

    @Test
    fun noAnswerYetIsAWait() =
        showsOutcome(ClaimState(result = ClaimResult.Pending), DesignR.string.no_answer_title, text(DesignR.string.no_answer_hint))

    @Test
    fun aTakeBackForLaterIsAWait() =
        showsOutcome(
            ClaimState(takenBack = ReclaimResult.WhenKnown),
            DesignR.string.not_claimed_yet_title,
            text(DesignR.string.note_take_back_when_known),
        )

    @Test
    fun theCheckedLinkIsOneLineAndTheEmptyFieldThree() {
        var state by mutableStateOf(ClaimState())
        compose.setContent { ClaimScreen(state, onBack = {}, onInputChange = {}, onCheck = {}, onClaim = {}) }
        val empty = compose.onNodeWithText(text(R.string.claim_input)).fetchSemanticsNode().boundsInRoot.height
        val link = "lnurlw://other.example/w?k1=" + "66".repeat(32) + "&c=cs1" + "q".repeat(120)
        state = ClaimState(input = link, preview = ready)
        compose.waitForIdle()
        val checked = compose.onNodeWithText(link).fetchSemanticsNode().boundsInRoot.height
        assertTrue("one line ($checked) is less than three ($empty)", checked < empty)
    }

    @Test
    fun takingBackSaysHowItWent() {
        show(ClaimState(takenBack = ReclaimResult.AlreadySpent))
        compose.onNodeWithText(text(DesignR.string.own_claim_too_late)).assertExists()
        compose.onNodeWithText(text(DesignR.string.done)).assertExists()
    }

    @Test
    fun claimingOnesOwnNoteRefusedWithoutTheMintsWordsStillSaysWhy() {
        show(ClaimState(takenBack = ReclaimResult.Failed(PayProblem.Refused)))
        compose.onNodeWithText(text(DesignR.string.own_claim_refused)).assertExists()
    }

    @Test
    fun claimingOnesOwnNoteWithoutAnAnswerDoesNotPointAtHistory() {
        show(ClaimState(takenBack = ReclaimResult.Pending))
        compose.onNodeWithText(text(DesignR.string.own_claim_no_answer_hint)).assertExists()
        compose.onNodeWithText(text(DesignR.string.no_answer_hint)).assertDoesNotExist()
    }

    @Test
    fun aSpentNoteSaysSo() {
        show(ClaimState(input = "lnurlw://mint.example/w?k1=00", preview = ClaimPreview.AlreadySpent))
        compose.onNodeWithText(text(R.string.claim_spent)).assertExists()
    }

    @Test
    fun aNoteItsMintRefusesIsNotCalledSpentAndShowsTheMintsAnswer() {
        show(ClaimState(input = "lnurlw://mint.example/w?k1=00", preview = ClaimPreview.MintRefused("Note already spent.")))
        compose.onNodeWithText(text(DesignR.string.mint_message, "Note already spent."), substring = true).assertExists()
        compose.onNodeWithText(text(R.string.claim_spent)).assertDoesNotExist()
    }

    @Test
    fun aNoteItsMintRefusesWithoutAReasonSaysSo() {
        show(ClaimState(input = "lnurlw://mint.example/w?k1=00", preview = ClaimPreview.MintRefused(null)))
        compose.onNodeWithText(text(R.string.claim_mint_refused)).assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun germanIsComplete() {
        show(ClaimState(input = "x", preview = ClaimPreview.AlreadyInWallet))
        compose.onNodeWithText("Schein einlösen").assertExists()
        compose.onNodeWithText("Dieser Schein ist bereits in deiner Wallet.").assertExists()
    }

    private val link = ready.link

    private fun showKeep(preview: ClaimPreview, onKeep: () -> Unit = {}, offline: Boolean = false, tor: TorNote? = null) =
        compose.setContent {
            ClaimScreen(
                ClaimState(input = "x", preview = preview, offline = offline, tor = tor),
                onBack = {},
                onInputChange = {},
                onCheck = {},
                onClaim = {},
                onKeep = onKeep,
            )
        }

    @Test
    fun aNoteOpenedOfflineCanBeKept() {
        var kept = false
        showKeep(ClaimPreview.Offline(link, 5_000_000, 5_000_000), onKeep = { kept = true }, offline = true)
        compose.onNodeWithText(text(R.string.claim_offline)).assertExists()
        // A certified amount is shown plainly, without a word about it.
        compose.onNodeWithText("certified", substring = true, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_kept_hint)).assertExists()
        compose.onNodeWithText(text(R.string.claim_keep)).performScrollTo().performClick()
        assertTrue(kept)
    }

    @Test
    fun aNoteWhoseMintCouldNotBeReachedOnlineDoesNotSayOffline() {
        showKeep(ClaimPreview.Offline(link, 5_000_000, 5_000_000))
        compose.onNodeWithText(text(R.string.claim_unreachable)).assertExists()
        compose.onNodeWithText(text(R.string.claim_offline)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_keep)).assertExists()
    }

    @Test
    fun anAmountOnlyTheLinkStatesIsNotChecked() {
        showKeep(ClaimPreview.Offline(link, 5_000_000, null))
        compose.onNodeWithText("as the link says; not checked yet", substring = true).assertExists()
    }

    @Test
    fun aLockedNoteSaysUntilWhenOrForHowLong() {
        showKeep(ClaimPreview.Locked(link, null, 2 * 86_400L, 5_000_000))
        compose.onNodeWithText(text(R.string.claim_locked_for, "2 days")).assertExists()
    }

    @Test
    fun aWaitUnderAnHourIsInMinutes() {
        showKeep(ClaimPreview.Locked(link, null, 512, null))
        compose.onNodeWithText("Locked for up to 9 minutes", substring = true).assertExists()
    }

    @Test
    fun aLockByDateNamesTheDate() {
        showKeep(ClaimPreview.Locked(link, 1_893_456_000_000, null, 5_000_000))
        compose.onNodeWithText("Locked until ", substring = true).assertExists()
    }

    @Test
    fun aNoteOnAMintWhoseKeyChangedCanBeKeptUntilTheUserDecides() {
        var kept = false
        showKeep(ClaimPreview.KeyChanged(link, "other.example", 5_000_000), onKeep = { kept = true })
        compose.onNodeWithText("The signing key of other.example doesn't match the one your wallet knows", substring = true).assertExists()
        compose.onNodeWithText(text(R.string.claim_keep)).performScrollTo().performClick()
        assertTrue(kept)
    }

    @Test
    fun aNoteKeptForAChangedKeySaysWhatClaimsIt() {
        val note =
            ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.KeyChanged, null, 1, 1)
        show(ClaimState(result = ClaimResult.Kept(note)))
        compose.onNodeWithText(text(R.string.claim_kept_key_changed)).assertExists()
    }

    @Test
    fun aLinkThatDoesntUnlockItsNoteSaysSo() {
        show(ClaimState(input = "x", preview = ClaimPreview.NotSpendable))
        compose.onNodeWithText(text(R.string.claim_not_spendable)).assertExists()
    }

    @Test
    fun aNoteWithOtherPathsWarns() {
        show(ClaimState(input = "x", preview = ready.copy(hasOtherPaths = true)))
        compose.onNodeWithText(text(R.string.claim_other_paths)).assertExists()
    }

    @Test
    fun aKeptNoteSaysWhenItIsClaimed() {
        val note = ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.Waiting, null, 1, 1)
        show(ClaimState(result = ClaimResult.Kept(note)))
        compose.onNodeWithText(text(R.string.claim_kept)).assertExists()
        compose.onNodeWithText(text(R.string.claim_kept_hint)).assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun germanIsCompleteForKeptNotes() {
        showKeep(ClaimPreview.Locked(link, null, 3_600, null))
        compose.onNodeWithText("Bis zu 1 Stunde gesperrt. Behalte ihn, und deine Wallet löst ihn ein, sobald er frei ist.").assertExists()
        compose.onNodeWithText("Behalten und später einlösen").assertExists()
    }

    @Test
    fun untilTheFaucetsMintsAreKnownNothingIsDrawn() {
        show(ClaimState(loaded = false))
        compose.onNodeWithText(text(R.string.claim_check)).assertDoesNotExist()
    }

    private fun melt(
        reason: UnclaimedReason? = null,
        target: String? = "home.example",
        amountMsat: Long? = 5_000_000,
        expectedMsat: Long? = 4_999_000,
        problem: MeltProblem? = null,
        mints: List<String> = listOf("home.example"),
    ) =
        ClaimPreview.Melt(
            WithdrawLink(
                "lnbits.example",
                "https://lnbits.example/w",
                "https://lnbits.example/cb",
                "tok",
                1_000,
                5_000_000,
                null,
            ),
            reason,
            target,
            mints,
            amountMsat,
            expectedMsat,
            problem,
            acceptMinMsat = 2_000,
            acceptMaxMsat = 1_000_000,
        )

    /** The amounts these tests name, as the screen writes them. */
    private val amounts = mutableMapOf<Long, String>()

    private fun amount(msat: Long) = amounts.getValue(msat)

    private fun showMelt(preview: ClaimPreview.Melt, actions: MeltActions = MeltActions(), state: ClaimState = ClaimState()) =
        compose.setContent {
            for (msat in listOf(2_000L, 1_000_000L, 4_999_000L, 5_000_000L)) amounts[msat] = formatAmount(msat)
            ClaimScreen(
                state.copy(input = "x", preview = preview),
                onBack = {},
                onInputChange = {},
                onCheck = {},
                onClaim = {},
                melt = actions,
            )
        }

    @Test
    fun aLinkReceivedOverLightningHasItsOwnTitleAndSaysItWasReceived() {
        showMelt(melt(), state = ClaimState(result = ClaimResult.Claimed(4_999_000, certified = false)))
        compose.onNodeWithText(text(R.string.claim_title_lightning)).assertExists()
        compose.onNodeWithText(text(R.string.claim_title)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_received_title)).assertExists()
        compose.onNodeWithText(text(R.string.claim_success_title)).assertDoesNotExist()
    }

    @Test
    fun aWithdrawLinkSaysWhatArrivesAndWhereAfterOneConfirm() {
        var melted = 0
        showMelt(melt(), MeltActions(melt = { melted++ }), ClaimState(home = "home.example"))
        compose.onNodeWithText(text(R.string.claim_melt_plain, "lnbits.example")).assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_pays, "lnbits.example", amount(5_000_000), amount(4_999_000))).assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_into_home, "home.example")).assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_action, amount(4_999_000))).performScrollTo().performClick()
        assertEquals(1, melted)
    }

    @Test
    fun aNoteAtAMintWithoutASigningKeySaysWhyItIsReceivedOverLightning() {
        showMelt(melt(UnclaimedReason.NoSigningKey))
        compose.onNodeWithText(text(R.string.claim_melt_no_signing_key, "lnbits.example")).assertExists()
    }

    @Test
    fun aLinkNotAskedYetIsOnlyShownToItsServiceWhenTheUserAsks() {
        var asked = 0
        showMelt(melt(UnclaimedReason.NotANote, amountMsat = null, expectedMsat = null), MeltActions(ask = { asked++ }))
        compose.onNodeWithText(text(R.string.claim_melt_ask_hint, "lnbits.example")).assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_action, "").trim(), substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.claim_melt_ask, "lnbits.example")).performScrollTo().performClick()
        assertEquals(1, asked)
    }

    @Test
    fun anAccountWithoutAHomeMintPicksOneForThisLink() {
        val picked = mutableListOf<String>()
        showMelt(melt(target = null, mints = listOf("a.example", "b.example")), MeltActions(into = { picked += it }))
        compose.onNodeWithText(text(R.string.claim_melt_pick)).assertExists()
        compose.onNodeWithText("b.example").performScrollTo().performClick()
        assertEquals(listOf("b.example"), picked)
    }

    @Test
    fun withoutAHomeMintThePickerOpensAtOnce() {
        showMelt(melt(target = null, mints = listOf("a.example", "b.example")))
        compose.onNodeWithText(text(R.string.claim_melt_into_title)).assertExists()
    }

    @Test
    fun notAnsweringOverTorWording() {
        showMelt(melt(problem = MeltProblem.MintUnreachable), state = ClaimState(overTor = true))
        compose.onNodeWithText(text(DesignR.string.mint_no_answer_over_tor, "home.example")).performScrollTo().assertExists()
        compose.onNodeWithText(text(DesignR.string.mint_not_answering, "home.example")).assertDoesNotExist()
    }

    @Test
    fun claimWaitsForTorWithItsPercent() {
        show(ClaimState(input = "x", busy = true, tor = TorNote.Connecting(45)))
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 45)).assertExists()
    }

    @Test
    fun torStartingShowsPercent() {
        // The note waits for Tor, not for the phone's connection.
        showKeep(ClaimPreview.Offline(link, 5_000_000, 5_000_000), onKeep = {}, offline = true, tor = TorNote.Connecting(60))
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 60)).assertExists()
        compose.onNodeWithText(text(R.string.claim_offline)).assertDoesNotExist()
    }

    @Test
    fun torFailedShowsRetry() {
        // Checking again is the way to try again: it starts Tor again.
        show(ClaimState(input = "x", preview = ClaimPreview.OfflineLink, tor = TorNote.Failed))
        compose.onNodeWithText(text(DesignR.string.tor_failed)).assertExists()
        compose.onNodeWithText(text(R.string.claim_check)).performScrollTo().assertIsEnabled()
    }

    @Test
    fun theMintALinkGoesIntoCanBeChanged() {
        val picked = mutableListOf<String>()
        showMelt(
            melt(mints = listOf("home.example", "other.example")),
            MeltActions(into = { picked += it }),
            ClaimState(home = "home.example", silent = setOf("other.example")),
        )
        compose.onNodeWithText(text(R.string.claim_melt_into_title)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.mint_choice_change)).performScrollTo().performClick()
        compose.onNodeWithText(text(DesignR.string.mint_not_answering_short)).assertExists()
        compose.onNodeWithText("other.example").performClick()
        assertEquals(listOf("other.example"), picked)
    }

    @Test
    fun withOneMintThereIsNothingToChange() {
        showMelt(melt(), state = ClaimState(home = "home.example"))
        compose.onNodeWithText(text(R.string.claim_melt_into_home, "home.example")).assertExists()
        compose.onNodeWithText(text(DesignR.string.mint_choice_change)).assertDoesNotExist()
    }

    @Test
    fun aMintWhoseKeyChangedCannotBeReceivedInto() {
        val picked = mutableListOf<String>()
        showMelt(
            melt(target = null, mints = listOf("a.example", "b.example")),
            MeltActions(into = { picked += it }),
            ClaimState(keyChanged = setOf("b.example")),
        )
        compose.onNodeWithText("b.example").performClick()
        assertEquals(emptyList<String>(), picked)
    }

    @Test
    fun withoutAnyMintTheLinkCanOnlyBeKeptIfItIsANote() {
        showMelt(melt(target = null, mints = emptyList(), problem = MeltProblem.NoMint))
        compose.onNodeWithText(text(R.string.claim_melt_no_mint)).assertExists()
        compose.onNodeWithText(text(R.string.claim_keep_for_later)).assertDoesNotExist()
    }

    @Test
    fun anAmountTheMintDoesntTakeIsRefusedWithWhatItTakes() {
        showMelt(melt(problem = MeltProblem.OutOfRange, expectedMsat = null))
        compose
            .onNodeWithText(
                text(
                    R.string.claim_melt_out_of_range,
                    amount(5_000_000),
                    "home.example",
                    amount(2_000),
                    amount(1_000_000),
                )
            )
            .assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_action, amount(5_000_000))).assertDoesNotExist()
    }

    @Test
    fun aLinkFromOutsideBeingAskedWhatItIsShowsOnlyThat() {
        show(ClaimState(input = "LNURL1", opening = true, busy = true))
        compose.onNodeWithText(text(R.string.claim_opening)).assertExists()
        compose.onNodeWithText(text(R.string.claim_input)).assertDoesNotExist()
    }

    @Test
    fun anOfflineLinkWithoutANoteIsNotKept() {
        show(ClaimState(input = "x", preview = ClaimPreview.OfflineLink))
        compose.onNodeWithText(text(R.string.claim_offline_link)).assertExists()
        compose.onNodeWithText(text(R.string.claim_keep)).assertDoesNotExist()
    }

    @Test
    fun aNoteItsMintWontKeepOffersTheLightningWay() {
        var checked = 0
        val note =
            ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.LightningOnly, null, 1, 1)
                .copy(unclaimedReason = UnclaimedReason.NoSigningKey)
        show(ClaimState(result = ClaimResult.Kept(note)), onCheck = { checked++ })
        compose.onNodeWithText(text(R.string.claim_melt_no_signing_key, "mint.example")).assertExists()
        compose.onNodeWithText(text(R.string.claim_melt_receive)).performClick()
        assertEquals(1, checked)
    }

    @Test
    fun aMeltKeptForLaterSaysSoWhateverWhyItIsReceivedOverLightning() {
        val kept =
            ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.LightningOnly, null, 1, 1)
        var reason by mutableStateOf(UnclaimedReason.NoSigningKey)
        compose.setContent {
            ClaimScreen(
                ClaimState(
                    input = "x",
                    preview = melt(problem = MeltProblem.NoMint, target = null, mints = emptyList()),
                    result = ClaimResult.Kept(kept.copy(unclaimedReason = reason)),
                ),
                onBack = {},
                onInputChange = {},
                onCheck = {},
                onClaim = {},
            )
        }
        for (each in listOf(UnclaimedReason.NoSigningKey, UnclaimedReason.NotANote)) {
            reason = each
            compose.onNodeWithText(text(R.string.claim_kept_for_lightning)).assertExists()
            compose.onNodeWithText(text(R.string.claim_melt_no_signing_key, "mint.example")).assertDoesNotExist()
            // The title says it too; only the button is gone.
            compose.onNode(hasText(text(R.string.claim_melt_receive)) and hasClickAction()).assertDoesNotExist()
        }
    }

    @Test
    fun aClaimTurnedDownSaysWhyItCanOnlyBeReceivedOverLightning() {
        val note =
            ReceivedNote("q", "acc", "mint.example", "w", "k1", null, null, 5_000_000, null, null, ReceivedState.LightningOnly, null, 1, 1)
                .copy(unclaimedReason = UnclaimedReason.NotANote)
        show(ClaimState(result = ClaimResult.Kept(note)))
        compose.onNodeWithText(text(R.string.claim_melt_not_a_note, "mint.example")).assertExists()
        compose.onNode(hasText(text(R.string.claim_melt_receive)) and hasClickAction()).assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun germanIsCompleteForLinksReceivedOverLightning() {
        showMelt(melt())
        compose.onNodeWithText("Ein Auszahlungslink von lnbits.example: Er zahlt über Lightning aus.").assertExists()
    }
}
