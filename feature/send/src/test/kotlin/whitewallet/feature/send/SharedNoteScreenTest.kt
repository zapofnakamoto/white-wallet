package whitewallet.feature.send

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whitewallet.brand.ProblemKind
import whitewallet.brand.WalletStatus
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.BrandComponents
import whitewallet.brand.ui.BrandDesign
import whitewallet.brand.ui.DecorationContext
import whitewallet.brand.ui.DefaultComponents
import whitewallet.brand.ui.LocalBrandDesign
import whitewallet.brand.ui.NoteFaceParams
import whitewallet.brand.ui.NoteFacePlace
import whitewallet.brand.ui.NoteStatus
import whitewallet.brand.ui.QrCodeCoverParams
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.model.ACTIVITY_COMMENT_MAX
import whitewallet.core.model.TorNote
import whitewallet.core.wallet.PayProblem
import whitewallet.core.wallet.ReclaimResult
import whitewallet.core.wallet.SharedNote
import whitewallet.core.wallet.SharedNoteState

@RunWith(RobolectricTestRunner::class)
class SharedNoteScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun note(state: SharedNoteState) =
        SharedNote(
            id = "n1",
            host = "mint.example",
            amountMsat = 1_000_000,
            certified = true,
            state = state,
            createdAtMillis = 0,
            link = if (state == SharedNoteState.Waiting) "https://mint.example/note#secret" else null,
        )

    private fun show(note: SharedNote) = compose.setContent {
        SharedNoteScreen(
            SharedNoteUiState(note = note, loading = false),
            onBack = {},
            onShare = {},
            onCopy = {},
            onAskReclaim = {},
            onDismissReclaim = {},
            onReclaim = {},
        )
    }

    /** The page of [shown] with its comment held as the view model would: what is typed shows; [saved] counts saves asked for. */
    private class Commented(note: SharedNote, comment: String = "") {
        var shown by mutableStateOf(note)
        var comment by mutableStateOf(comment)
        var saved = 0
    }

    private fun showCommented(page: Commented) = compose.setContent {
        SharedNoteScreen(
            SharedNoteUiState(note = page.shown, loading = false, comment = page.comment),
            onBack = {},
            onShare = {},
            onCopy = {},
            onAskReclaim = {},
            onDismissReclaim = {},
            onReclaim = {},
            onCommentChange = { page.comment = it },
            onCommentDone = { page.saved++ },
        )
    }

    @Test
    fun withoutACommentThePageOffersToAddOneAndShowsNoField() {
        showCommented(Commented(note(SharedNoteState.Waiting)))
        compose.onNodeWithText(text(R.string.note_comment_add)).performScrollTo().assertHasClickAction()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_comment_hint)).assertDoesNotExist()
    }

    @Test
    fun addingACommentOpensTheFieldAskingWhoItIsForThenDoneSavesAndClosesIt() {
        val page = Commented(note(SharedNoteState.Waiting))
        showCommented(page)
        compose.onNodeWithText(text(R.string.note_comment_add)).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNodeWithText(text(R.string.note_comment_placeholder), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(text(R.string.note_comment_hint)).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("for Anna")
        assertEquals("for Anna", page.comment)
        compose.onNode(hasSetTextAction()).performImeAction()
        assertTrue(page.saved >= 1)
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("for Anna").assertExists()
        compose.onNodeWithText(text(R.string.note_comment_hint)).assertDoesNotExist()
    }

    @Test
    fun theCommentFieldTakesNoMoreThanTheLimit() {
        val max = ACTIVITY_COMMENT_MAX
        val page = Commented(note(SharedNoteState.Waiting), "a".repeat(max - 2))
        showCommented(page)
        compose.onNode(hasText("a".repeat(max - 2)) and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("bcd")
        assertEquals("a".repeat(max - 2) + "bc", page.comment)
    }

    @Test
    fun theCounterShowsOnlyNearTheLimit() {
        val max = ACTIVITY_COMMENT_MAX
        val page = Commented(note(SharedNoteState.Waiting), "a".repeat(max - 21))
        showCommented(page)
        compose.onNode(hasText("a".repeat(max - 21)) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText("/$max", substring = true).assertDoesNotExist()
        page.comment = "a".repeat(max - 20)
        compose.onNodeWithText(text(R.string.note_comment_count, max - 20, max)).assertExists()
        compose.onNodeWithText(text(R.string.note_comment_hint)).assertExists()
    }

    @Test
    fun aCommentIsShownAndOpensForEditingInEveryState() {
        val page = Commented(note(SharedNoteState.Waiting), "for Anna")
        showCommented(page)
        for (state in SharedNoteState.entries) {
            page.shown = note(state)
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText(text(R.string.note_comment_add)).assertDoesNotExist()
            compose.onNode(hasText("for Anna") and hasClickAction()).performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).assertIsFocused().assert(hasText("for Anna"))
            compose.onNode(hasSetTextAction()).performImeAction()
        }
    }

    @Test
    fun aNoteNotReadYetShowsNothingOfItsComment() {
        compose.setContent {
            SharedNoteScreen(
                SharedNoteUiState(note = null, loading = true),
                onBack = {},
                onShare = {},
                onCopy = {},
                onAskReclaim = {},
                onDismissReclaim = {},
                onReclaim = {},
            )
        }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_comment_add)).assertDoesNotExist()
    }

    @Test
    fun aNoteHandedOutOfflineSaysItsMintHasntConfirmedItYet() {
        show(note(SharedNoteState.Waiting).copy(confirmed = false))
        compose.onNodeWithText(text(R.string.note_unconfirmed)).assertExists()
        compose.onNodeWithText(text(R.string.note_unknown_to_mint)).assertDoesNotExist()
    }

    @Test
    fun aWaitingNoteSaysWhenItsMintLastAnswered() {
        show(note(SharedNoteState.Waiting).copy(checkedAtMillis = System.currentTimeMillis()))
        compose.onNodeWithText("Last checked: ", substring = true).assertExists()
    }

    @Test
    fun aNoteNeverCheckedSaysNothingAboutIt() {
        show(note(SharedNoteState.Waiting).copy(confirmed = false))
        compose.onNodeWithText("Last checked", substring = true).assertDoesNotExist()
    }

    @Test
    fun aNoteItsMintDoesntKnowSaysSo() {
        show(note(SharedNoteState.Waiting).copy(unknownToMint = true))
        compose.onNodeWithText(text(R.string.note_unknown_to_mint)).assertExists()
        compose.onNodeWithText(text(R.string.note_unconfirmed)).assertDoesNotExist()
    }

    @Test
    fun aNoteToTakeBackOnceItsMintKnowsItShowsNoLinkAndSaysWhatHappens() {
        show(note(SharedNoteState.Waiting).copy(unknownToMint = true, takeBackAsked = true, link = null))
        compose.onNodeWithText(text(DesignR.string.note_take_back_when_known)).assertExists()
        compose.onNodeWithText(text(R.string.note_reclaim)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_share)).assertDoesNotExist()
    }

    @Test
    fun aNoteRemovedWhileItsMintDidntKnowItSaysItIsntKnownWhetherItWasClaimed() {
        show(note(SharedNoteState.Unverified))
        compose.onNodeWithText(text(R.string.note_unverified)).assertExists()
        compose.onNodeWithText(text(R.string.note_spent)).assertDoesNotExist()
    }

    private fun takeBack(
        result: ReclaimResult,
        note: SharedNote = note(SharedNoteState.Waiting),
        onBack: () -> Unit = {},
        onReclaim: () -> Unit = {},
        offline: Boolean = false,
        tor: TorNote? = null,
    ) = compose.setContent {
        SharedNoteScreen(
            SharedNoteUiState(note = note, loading = false, takenBack = result, offline = offline, tor = tor),
            onBack = onBack,
            onShare = {},
            onCopy = {},
            onAskReclaim = {},
            onDismissReclaim = {},
            onReclaim = onReclaim,
        )
    }

    @Test
    fun aRefusedTakeBackGivesTheMintsWordsNotCouldntConnect() {
        var again = 0
        takeBack(ReclaimResult.Failed(PayProblem.Refused, "Rate limited"), onReclaim = { again++ })
        compose.onNodeWithText(text(DesignR.string.take_back_failed)).assertExists()
        compose.onNodeWithText(text(DesignR.string.mint_message, "Rate limited")).assertExists()
        compose.onNodeWithText(text(R.string.send_problem_unreachable)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.try_again)).performClick()
        assertEquals(1, again)
    }

    @Test
    fun torStartingShowsPercent() {
        compose.setContent {
            SharedNoteScreen(
                SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false, offline = true, tor = TorNote.Connecting(25)),
                onBack = {},
                onShare = {},
                onCopy = {},
                onAskReclaim = {},
                onDismissReclaim = {},
                onReclaim = {},
            )
        }
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 25)).performScrollTo().assertExists()
        compose.onNodeWithText(text(R.string.note_reclaim_offline)).assertDoesNotExist()
    }

    @Test
    fun torFailedShowsRetry() {
        var again = 0
        takeBack(ReclaimResult.Failed(PayProblem.Unreachable), onReclaim = { again++ }, tor = TorNote.Failed)
        compose.onNodeWithText(text(DesignR.string.tor_failed)).assertExists()
        compose.onNodeWithText(text(DesignR.string.try_again)).performClick()
        assertEquals(1, again)
    }

    @Test
    fun offlineAFailedClaimSaysSoInsteadOfOfferingAnotherTry() {
        takeBack(ReclaimResult.Failed(PayProblem.Unreachable), offline = true)
        compose.onNodeWithText(text(R.string.note_reclaim_offline)).assertExists()
        compose.onNodeWithText(text(DesignR.string.try_again)).assertDoesNotExist()
    }

    @Test
    fun aRefusalWithoutTheMintsWordsStillSaysWhy() {
        takeBack(ReclaimResult.Failed(PayProblem.Refused))
        compose.onNodeWithText(text(DesignR.string.own_claim_refused)).assertExists()
    }

    @Test
    fun aNoteTakenBackEndsOnTheSuccessScreenWithItsAmount() {
        var back = 0
        takeBack(ReclaimResult.Reclaimed(1_000_000), note(SharedNoteState.Reclaimed), onBack = { back++ })
        compose.onNodeWithText(text(DesignR.string.take_back_done_title)).assertExists()
        compose.onNodeWithText("₿1,000").assertExists()
        compose.onNodeWithText(text(R.string.note_reclaimed)).assertDoesNotExist()
        compose.onNodeWithText(text(DesignR.string.done)).performClick()
        assertEquals(1, back)
    }

    @Test
    fun aNoteOpenedLongAfterItWasTakenBackSaysSoOnItsPage() {
        show(note(SharedNoteState.Reclaimed))
        compose.onNodeWithText(text(R.string.note_reclaimed)).assertExists()
        compose.onNodeWithText(text(DesignR.string.take_back_done_title)).assertDoesNotExist()
    }

    @Test
    fun aTakeBackTooLateSaysTheNoteWasSpent() {
        takeBack(ReclaimResult.AlreadySpent, note(SharedNoteState.Spent))
        compose.onNodeWithText(text(DesignR.string.own_claim_too_late)).assertExists()
        compose.onNodeWithText(text(DesignR.string.try_again)).assertDoesNotExist()
    }

    @Test
    fun aTakeBackWithoutAnAnswerWaits() {
        takeBack(ReclaimResult.Pending, note(SharedNoteState.Reclaimed))
        compose.onNodeWithText(text(DesignR.string.no_answer_title)).assertExists()
        compose.onNodeWithText(text(DesignR.string.own_claim_no_answer_hint)).assertExists()
    }

    @Test
    fun aTakeBackOfANoteItsMintDoesntKnowWaitsForTheMint() {
        takeBack(ReclaimResult.WhenKnown, note(SharedNoteState.Waiting).copy(unknownToMint = true, takeBackAsked = true, link = null))
        compose.onNodeWithText(text(DesignR.string.not_claimed_yet_title)).assertExists()
        compose.onNodeWithText(text(DesignR.string.note_take_back_when_known)).assertExists()
    }

    @Test
    fun theBrandSeesHowATakeBackEnded() {
        val seen = mutableListOf<Pair<Anchor, WalletStatus>>()
        val design =
            object : BrandDesign {
                @Composable
                override fun Decoration(anchor: Anchor, context: DecorationContext, default: @Composable () -> Unit) {
                    seen += anchor to context.status
                }
            }
        var result by mutableStateOf<ReclaimResult>(ReclaimResult.Reclaimed(1_000_000))
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides design) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Reclaimed), loading = false, takenBack = result),
                    onBack = {},
                    onShare = {},
                    onCopy = {},
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        }
        assertEquals(Anchor.NoteTakenBack to WalletStatus.Done(1_000_000), seen.last())
        result = ReclaimResult.Failed(PayProblem.Unreachable)
        compose.waitForIdle()
        assertEquals(Anchor.ClaimResult to WalletStatus.Problem(ProblemKind.Offline), seen.last())
    }

    @Test
    fun aSpentNoteDoesntClaimWhoSpentIt() {
        show(note(SharedNoteState.Spent))
        compose.onNodeWithText("Spent, usually by the recipient", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "de")
    fun germanSaysANoteHandedOutOfflineIsUnconfirmed() {
        show(note(SharedNoteState.Waiting).copy(confirmed = false))
        compose.onNodeWithText("Die Mint wurde zu diesem Schein noch nicht gefragt", substring = true).assertExists()
    }

    @Test
    fun theBrandSeesTheNoteWaitBeSpentOrComeBack() {
        val statuses = mutableListOf<WalletStatus>()
        val design =
            object : BrandDesign {
                @Composable
                override fun Decoration(anchor: Anchor, context: DecorationContext, default: @Composable () -> Unit) {
                    if (anchor == Anchor.NoteShared) {
                        statuses += context.status
                        Text("brand mark")
                    }
                }
            }
        var state by mutableStateOf(SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false))
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides design) {
                SharedNoteScreen(state, onBack = {}, onShare = {}, onCopy = {}, onAskReclaim = {}, onDismissReclaim = {}, onReclaim = {})
            }
        }
        compose.onNodeWithText("brand mark", useUnmergedTree = true).assertExists()
        assertEquals(WalletStatus.WaitingForRecipient, statuses.last())

        state = state.copy(note = note(SharedNoteState.Spent))
        compose.waitForIdle()
        assertEquals(WalletStatus.Sent(1_000_000), statuses.last())

        state = state.copy(note = note(SharedNoteState.Reclaimed))
        compose.waitForIdle()
        assertEquals(WalletStatus.Idle, statuses.last())
    }

    @Test
    fun withoutABrandDesignNothingIsAdded() {
        compose.setContent {
            SharedNoteScreen(
                SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false),
                onBack = {},
                onShare = {},
                onCopy = {},
                onAskReclaim = {},
                onDismissReclaim = {},
                onReclaim = {},
            )
        }
        compose.onNodeWithText("₿1,000").assertExists()
        compose.onNodeWithText("brand mark").assertDoesNotExist()
    }

    @Test
    fun aBrandFramesTheNoteAndTheAppKeepsTheQrCodeTheWarningAndTheActions() {
        var shared: String? = null
        var askedBack = false
        val bill =
            object : BrandDesign {
                override val components =
                    object : BrandComponents {
                        @Composable
                        override fun NoteFace(params: NoteFaceParams, modifier: Modifier) {
                            Column(modifier) {
                                Text("bill ${params.amount} ${params.status}")
                                params.qrCode?.invoke()
                            }
                        }
                    }
            }
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides bill) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false),
                    onBack = {},
                    onShare = { shared = it },
                    onCopy = {},
                    onAskReclaim = { askedBack = true },
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        }
        compose.onNodeWithText("bill ₿1,000 Waiting").assertExists()
        // The QR code is the app's, covered until a tap, and never reads the secret link out.
        compose.onNodeWithText(text(R.string.note_qr_show)).performClick()
        compose.onNodeWithContentDescription("QR code of the note").assertExists()
        compose.onNodeWithText("https://mint.example/note#secret", substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_bearer_warning), substring = true).assertExists()
        compose.onNodeWithText(text(R.string.note_share)).performScrollTo().performClick()
        assertEquals("https://mint.example/note#secret", shared)
        compose.onNodeWithText(text(R.string.note_reclaim)).performScrollTo().performClick()
        assertTrue(askedBack)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "night")
    fun printingDrawsTheBrandsNoteOnWhitePaperEvenInDarkMode() {
        val pages = mutableListOf<Bitmap>()
        val faces = mutableListOf<NoteStatus>()
        val bill =
            object : BrandDesign {
                override val components =
                    object : BrandComponents {
                        @Composable
                        override fun NoteFace(params: NoteFaceParams, modifier: Modifier) {
                            if (params.place == NoteFacePlace.Paper) faces += params.status
                            DefaultComponents.noteFace(params, modifier)
                        }
                    }
            }
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides bill) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false, canPrint = true),
                    onBack = {},
                    onShare = {},
                    onCopy = {},
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                    onPrint = { pages += it },
                )
            }
        }
        faces.clear()
        compose.onNodeWithText(text(R.string.note_print)).performScrollTo().performClick()
        // Robolectric draws only when asked; a phone draws the next frame by itself.
        compose.onRoot().captureToImage()
        compose.waitUntil(5_000) { pages.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(1, pages.size)
        val page = pages.single()
        // Laid out 360 dp wide at the print density, white around, the QR code's black inside.
        assertEquals(1440, page.width)
        assertEquals(Color.WHITE, page.getPixel(2, 2))
        assertEquals(Color.WHITE, page.getPixel(page.width - 3, page.height - 3))
        assertTrue((0 until page.height step 8).any { y -> page.getPixel(page.width / 2, y) == Color.BLACK })
        assertTrue(NoteStatus.Waiting in faces)
        // The page was only drawn for paper, QR code included though the screen still covers it.
        compose.onAllNodesWithContentDescription("QR code of the note").assertCountEquals(0)
        compose.onNodeWithText(text(R.string.note_qr_show)).assertExists()
    }

    @Test
    fun withoutPrintAmongTheNoteActionsThereIsNoPrinting() {
        compose.setContent {
            SharedNoteScreen(
                SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false, canPrint = false),
                onBack = {},
                onShare = {},
                onCopy = {},
                onAskReclaim = {},
                onDismissReclaim = {},
                onReclaim = {},
            )
        }
        compose.onNodeWithText(text(R.string.note_share)).assertExists()
        compose.onNodeWithText(text(R.string.note_print)).assertDoesNotExist()
    }

    @Test
    fun theQrCodeIsCoveredUntilATapAndAgainOnceTheAppLeaves() {
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle
                    get() = registry
            }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false),
                    onBack = {},
                    onShare = {},
                    onCopy = {},
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        }
        compose.onNodeWithContentDescription("QR code of the note").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_qr_show)).assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("QR code of the note").assertExists()
        compose.onNodeWithText(text(R.string.note_qr_show)).assertDoesNotExist()
        // Leaving the app (another app, the home screen, the screen off) covers it again.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.onNodeWithContentDescription("QR code of the note").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_qr_show)).assertExists()
    }

    private val noteLink = "lnurlw://mint.example/w?k1=ck1abc"

    /** A waiting note with a real link, recording what Share and Copy hand over; [owner] stands in for the app's lifecycle. */
    private fun showLink(handed: MutableList<String>, owner: LifecycleOwner? = null) = compose.setContent {
        val screen =
            @Composable {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Waiting).copy(link = noteLink), loading = false),
                    onBack = {},
                    onShare = { handed += "share $it" },
                    onCopy = { handed += "copy $it" },
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        if (owner == null) screen() else CompositionLocalProvider(LocalLifecycleOwner provides owner) { screen() }
    }

    @Test
    fun aWaitingNoteOffersBothFormatsAndStartsOnTheLinkAsItIs() {
        val handed = mutableListOf<String>()
        showLink(handed)
        compose.onNodeWithText(text(R.string.note_format_lnurlw)).assertExists()
        compose.onNodeWithText(text(R.string.note_format_lnurl)).assertExists()
        compose.onNodeWithText(text(R.string.note_copy)).performScrollTo().performClick()
        assertEquals(listOf("copy $noteLink"), handed)
    }

    @Test
    fun pickingLnurlChangesShareAndCopyEvenWhileTheCodeIsCovered() {
        val handed = mutableListOf<String>()
        showLink(handed)
        compose.onNodeWithText(text(R.string.note_format_lnurl)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.note_qr_show)).assertExists()
        compose.onNodeWithText(text(R.string.note_share)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.note_copy)).performScrollTo().performClick()
        val lnurl = NoteLinkFormat.Lnurl.text(noteLink)
        assertTrue(lnurl, lnurl.startsWith("lightning:LNURL1"))
        assertEquals(listOf("share $lnurl", "copy $lnurl"), handed)
    }

    @Test
    fun theFormatStaysWhenTheCodeIsCoveredAgain() {
        val owner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle
                    get() = registry
            }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        val handed = mutableListOf<String>()
        showLink(handed, owner)
        compose.onNodeWithText(text(R.string.note_format_lnurl)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.note_qr_show)).performClick()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText(text(R.string.note_qr_show)).assertExists()
        compose.onNodeWithText(text(R.string.note_copy)).performScrollTo().performClick()
        assertEquals(listOf("copy ${NoteLinkFormat.Lnurl.text(noteLink)}"), handed)
    }

    @Test
    fun aSpentNoteHasNoFormatSwitch() {
        show(note(SharedNoteState.Spent))
        compose.onNodeWithText(text(R.string.note_format_lnurl)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.note_format_lnurlw)).assertDoesNotExist()
    }

    @Test
    fun aBrandDrawsTheCoverAndTheAppKeepsTheTap() {
        val spark =
            object : BrandDesign {
                override val components =
                    object : BrandComponents {
                        @Composable
                        override fun QrCodeCover(params: QrCodeCoverParams, modifier: Modifier) {
                            Column(modifier) { Text("spark cover: ${params.label}") }
                        }
                    }
            }
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides spark) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false),
                    onBack = {},
                    onShare = {},
                    onCopy = {},
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        }
        compose.onNodeWithText("spark cover: Tap to show the QR code").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("QR code of the note").assertExists()
    }

    @Test
    fun theBrandKnowsTheNoteIsOnItsPageOrOnPaperAndWhetherTheCodeIsCovered() {
        val seen = mutableListOf<Pair<NoteFacePlace, Boolean>>()
        val card =
            object : BrandDesign {
                override val components =
                    object : BrandComponents {
                        @Composable
                        override fun NoteFace(params: NoteFaceParams, modifier: Modifier) {
                            seen += params.place to params.qrCovered
                            DefaultComponents.noteFace(params, modifier)
                        }
                    }
            }
        var state by mutableStateOf(SharedNoteUiState(note = note(SharedNoteState.Waiting), loading = false))
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides card) {
                SharedNoteScreen(state, onBack = {}, onShare = {}, onCopy = {}, onAskReclaim = {}, onDismissReclaim = {}, onReclaim = {})
            }
        }
        assertEquals(NoteFacePlace.Shared to true, seen.last())
        compose.onNodeWithText(text(R.string.note_qr_show)).performClick()
        compose.waitForIdle()
        assertEquals(NoteFacePlace.Shared to false, seen.last())
        // Once spent there is no code, so nothing is covered either.
        compose.onNodeWithText(text(R.string.note_qr_show)).assertDoesNotExist()
        state = state.copy(note = note(SharedNoteState.Spent))
        compose.waitForIdle()
        assertEquals(NoteFacePlace.Shared to false, seen.last())
    }

    @Test
    fun aClaimedNoteIsNeverCovered() {
        val seen = mutableListOf<Boolean>()
        val card =
            object : BrandDesign {
                override val components =
                    object : BrandComponents {
                        @Composable
                        override fun NoteFace(params: NoteFaceParams, modifier: Modifier) {
                            seen += params.qrCovered
                            DefaultComponents.noteFace(params, modifier)
                        }
                    }
            }
        compose.setContent {
            CompositionLocalProvider(LocalBrandDesign provides card) {
                SharedNoteScreen(
                    SharedNoteUiState(note = note(SharedNoteState.Spent), loading = false),
                    onBack = {},
                    onShare = {},
                    onCopy = {},
                    onAskReclaim = {},
                    onDismissReclaim = {},
                    onReclaim = {},
                )
            }
        }
        assertEquals(listOf(false), seen.distinct())
    }
}
