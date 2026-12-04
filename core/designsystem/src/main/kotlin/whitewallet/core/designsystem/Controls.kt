package whitewallet.core.designsystem

import android.icu.text.BreakIterator
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import whitewallet.brand.ReleaseStage
import whitewallet.brand.ui.AccountMarkParams
import whitewallet.brand.ui.ActivityIconParams
import whitewallet.brand.ui.ActivityType
import whitewallet.brand.ui.ButtonKind
import whitewallet.brand.ui.ButtonParams
import whitewallet.brand.ui.CardParams
import whitewallet.brand.ui.ChipKind
import whitewallet.brand.ui.ChipParams
import whitewallet.brand.ui.DialogParams
import whitewallet.brand.ui.ListIconParams
import whitewallet.brand.ui.ListIconSize
import whitewallet.brand.ui.ListRowParams
import whitewallet.brand.ui.LocalBrandDesign
import whitewallet.brand.ui.MintMarkParams
import whitewallet.brand.ui.MintPattern
import whitewallet.brand.ui.MoneyDirection
import whitewallet.brand.ui.NavigationBarParams
import whitewallet.brand.ui.NavigationItem
import whitewallet.brand.ui.NoteColors
import whitewallet.brand.ui.NoteFaceParams
import whitewallet.brand.ui.NoteFacePlace
import whitewallet.brand.ui.NoteFaceSize
import whitewallet.brand.ui.NoteGroupParams
import whitewallet.brand.ui.NotePileParams
import whitewallet.brand.ui.NoteStatus
import whitewallet.brand.ui.ProgressKind
import whitewallet.brand.ui.ProgressParams
import whitewallet.brand.ui.ReleaseBadgeParams
import whitewallet.brand.ui.SheetParams
import whitewallet.brand.ui.SnackbarParams
import whitewallet.brand.ui.TextFieldParams
import whitewallet.brand.ui.ToggleKind
import whitewallet.brand.ui.ToggleParams
import whitewallet.brand.ui.Tone
import whitewallet.brand.ui.walletColors

// The controls feature screens are built from. Each draws through the brand's components (whitewallet.brand.ui,
// docs/WHITE_LABEL.md "Design"), so a brand restyles every screen at once; features never use Material's directly
// (dev/check-design.sh).

/**
 * A button of the brand. At work ([busy]) it is locked at once and keeps its label and its look; that it works shows beside the label by
 * the one rule for loading ([showsWorking]): not for work over in a moment, and then for its shortest time, through which it stays locked.
 */
@Composable
fun WalletButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    tone: Tone = Tone.Neutral,
    enabled: Boolean = true,
    busy: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val working = showsWorking(busy)
    val locked = busy || working
    LocalBrandDesign.current.components.Button(
        ButtonParams(if (locked) NoTap else onClick, kind, tone, enabled, working, content),
        // It looks as it did, so a screen reader is told what a sighted user learns from a tap that does nothing.
        if (locked) modifier.semantics { disabled() } else modifier,
    )
}

private val NoTap: () -> Unit = {}

@Composable
fun WalletTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle? = null,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    focusSelected: Boolean = false,
    maxLength: Int? = null,
) {
    LocalBrandDesign.current.components.TextField(
        TextFieldParams(
            value,
            onValueChange,
            label,
            placeholder,
            supportingText,
            leadingIcon,
            trailingIcon,
            prefix,
            suffix,
            isError,
            enabled,
            readOnly,
            singleLine,
            minLines,
            maxLines,
            textStyle,
            keyboardOptions,
            keyboardActions,
            visualTransformation,
            focusSelected,
            maxLength,
        ),
        modifier,
    )
}

@Composable
fun WalletListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    overlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    LocalBrandDesign.current.components.ListRow(
        ListRowParams(
            headline = headlineContent,
            overline = overlineContent,
            supporting = supportingContent,
            leading = leadingContent,
            trailing = trailingContent,
        ),
        modifier,
    )
}

/** A history entry's mark, drawn by the brand ([whitewallet.brand.ui.BrandComponents.ActivityIcon]) with the type's icon. */
@Composable
fun WalletActivityIcon(type: ActivityType, direction: MoneyDirection, automatic: Boolean, settled: Boolean, modifier: Modifier = Modifier) {
    val icon =
        when (type) {
            ActivityType.Received -> R.drawable.ic_activity_received
            ActivityType.Claimed -> R.drawable.ic_activity_claimed
            ActivityType.Sent -> R.drawable.ic_activity_sent
            ActivityType.SentNote -> R.drawable.ic_activity_sent_note
            ActivityType.MovedAccounts -> R.drawable.ic_activity_moved
            ActivityType.MovedMints -> R.drawable.ic_activity_moved_mint
            ActivityType.Split -> R.drawable.ic_activity_split
            ActivityType.Combined -> R.drawable.ic_activity_combined
            ActivityType.Renewed -> R.drawable.ic_activity_rotated
        }
    LocalBrandDesign.current.components.ActivityIcon(
        ActivityIconParams(
            type,
            direction,
            automatic,
            settled,
            icon = painterResource(icon),
            automaticBadge = painterResource(R.drawable.ic_activity_automatic),
        ),
        modifier,
    )
}

/**
 * An account's mark ([whitewallet.brand.ui.BrandComponents.AccountMark]): the first letter of [name] on the colour of its [index] among the
 * accounts (oldest first). Decorative: the name is always shown beside it.
 */
@Composable
fun WalletAccountMark(name: String, index: Int, modifier: Modifier = Modifier, active: Boolean = false, size: Dp = 40.dp) {
    val locale = LocalConfiguration.current.locales[0]
    val letter = remember(name, locale) { firstLetter(name, locale) }
    LocalBrandDesign.current.components.AccountMark(
        AccountMarkParams(
            letter,
            index,
            active,
            size,
            fallback = painterResource(R.drawable.ic_account),
            activeBadge = painterResource(R.drawable.ic_check_circle),
        ),
        modifier,
    )
}

/** The first grapheme of [name] (a letter with its accents, a whole emoji), upper case where its script has case. */
internal fun firstLetter(name: String, locale: Locale): String? {
    val trimmed =
        name.trim().ifEmpty {
            return null
        }
    val breaks = BreakIterator.getCharacterInstance(locale).apply { setText(trimmed) }
    return trimmed.substring(0, breaks.next()).uppercase(locale)
}

/**
 * A note as the brand draws it ([whitewallet.brand.ui.BrandComponents.NoteFace]). [modifier] carries what the app does with it (taps,
 * selection); [NoteFaceSize.Large] is read out by its amount, like [AmountText].
 */
@Composable
fun WalletNoteFace(
    size: NoteFaceSize,
    amountMsat: Long,
    modifier: Modifier = Modifier,
    status: NoteStatus = NoteStatus.Ready,
    statusText: String? = null,
    @DrawableRes statusIcon: Int? = null,
    age: String? = null,
    mint: String? = null,
    trusted: Boolean = false,
    selected: Boolean? = null,
    enabled: Boolean = true,
    qrCode: (@Composable () -> Unit)? = null,
    place: NoteFacePlace = NoteFacePlace.Wallet,
    qrCovered: Boolean = false,
    colors: NoteColors? = null,
    certified: Boolean,
    host: String,
    /** The user's comment on a handed-out note, drawn in its row ([NoteFaceParams.comment]). */
    comment: String? = null,
) {
    val spoken = if (size == NoteFaceSize.Large) spokenAmount(amountMsat) else null
    val pattern = remember(host) { MintPattern.of(host) }
    LocalBrandDesign.current.components.NoteFace(
        NoteFaceParams(
            size,
            amount = formatAmount(amountMsat),
            amountMsat,
            status,
            statusText,
            statusIcon = statusIcon?.let { painterResource(it) },
            age,
            mint,
            trusted,
            selected,
            enabled,
            qrCode,
            place,
            qrCovered,
            colors,
            certified,
            pattern,
            comment,
        ),
        if (spoken != null) modifier.semantics { contentDescription = spoken } else modifier,
    )
}

/**
 * The heading of the page of the mint at [host] ([whitewallet.brand.ui.BrandComponents.NoteGroupHeader]): its name, total and labels; a
 * heading for screen readers. [totalMsat]: what counts in the balance, or with [outsideBalance] what is held up out of it; null for none.
 */
@Composable
fun WalletNoteGroupHeader(
    host: String,
    totalMsat: Long?,
    home: Boolean,
    trusted: Boolean,
    labels: String?,
    outsideBalance: String?,
    modifier: Modifier = Modifier,
) {
    val pattern = remember(host) { MintPattern.of(host) }
    LocalBrandDesign.current.components.NoteGroupHeader(
        NoteGroupParams(
            mint = shortenedOnion(host),
            total = totalMsat?.let { formatAmount(it) },
            totalMsat ?: 0,
            home,
            trusted,
            labels,
            outsideBalance,
            pattern,
            colors = MaterialTheme.walletColors.note(home),
        ),
        modifier.semantics(mergeDescendants = true) { heading() },
    )
}

/**
 * One mint's notes as a pile of bills ([whitewallet.brand.ui.BrandComponents.NotePile]): [bills] are the amounts of its notes, those in the
 * balance first, then those out of it ([statuses]), each the biggest first, drawn to the scale of [largestMsat] (the biggest on any mint).
 * [labelLines]: the same on every mint's card. [totalMsat]: what counts in the balance, or with [outsideBalance] what is held up out of it;
 * null for none. [frontIcon]: the front bill's status mark when it is out of the balance. Read out as one: the mint (at [host]), its
 * labels, total and range or [outsideBalance].
 */
@Composable
fun WalletNotePile(
    host: String,
    labels: String,
    labelLines: Int,
    totalMsat: Long?,
    range: String?,
    outsideBalance: String?,
    bills: List<Long>,
    certified: List<Boolean>,
    statuses: List<NoteStatus>,
    @DrawableRes frontIcon: Int?,
    largestMsat: Long,
    colors: NoteColors,
    home: Boolean,
    trusted: Boolean,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
) {
    val shown = bills.take(7)
    val pattern = remember(host) { MintPattern.of(host) }
    LocalBrandDesign.current.components.NotePile(
        NotePileParams(
            mint = shortenedOnion(host),
            labels,
            labelLines,
            total = totalMsat?.let { formatAmount(it) },
            totalMsat ?: 0,
            range,
            outsideBalance,
            bills = shown.map { formatAmount(it) },
            billsMsat = shown,
            billsCertified = certified.take(shown.size),
            billsStatus = statuses.take(shown.size),
            frontIcon = frontIcon?.let { painterResource(it) },
            largestMsat = largestMsat,
            colors,
            home,
            trusted,
            openIcon = painterResource(R.drawable.ic_chevron_end),
            onClick,
            onClickLabel,
            pattern,
        ),
        modifier.semantics(mergeDescendants = true) {},
    )
}

/**
 * The mark of the mint at [host] ([whitewallet.brand.ui.BrandComponents.MintMark]) beside its name: its seal, drawn from its host alone, in
 * the [home] mint's or the other mints' colours. Decorative: the name says which mint it is.
 */
@Composable
fun WalletMintMark(host: String, home: Boolean, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    val pattern = remember(host) { MintPattern.of(host) }
    LocalBrandDesign.current.components.MintMark(MintMarkParams(pattern, MaterialTheme.walletColors.note(home), home, size), modifier)
}

/**
 * A list row's leading mark ([whitewallet.brand.ui.BrandComponents.ListIcon]); decorative, the row says it in words. [active]: the wallet
 * in use, marked as [WalletAccountMark] marks the account in use.
 */
@Composable
fun WalletListIcon(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    size: ListIconSize = ListIconSize.Row,
    active: Boolean = false,
) {
    val badge = if (active) painterResource(R.drawable.ic_check_circle) else null
    LocalBrandDesign.current.components.ListIcon(ListIconParams(painterResource(icon), tone, size, badge), modifier)
}

/** A wallet's name: the user's, or its number among the wallets. */
@Composable fun walletName(name: String?, number: Int): String = name ?: stringResource(R.string.wallet_numbered, number)

/** The release stage's badge ([whitewallet.brand.ui.BrandComponents.ReleaseBadge]); nothing for a stable release. */
@Composable
fun WalletReleaseBadge(modifier: Modifier = Modifier) {
    val stage = LocalReleaseStage.current
    val label =
        when (stage) {
            ReleaseStage.Alpha -> stringResource(R.string.release_stage_alpha)
            ReleaseStage.Beta -> stringResource(R.string.release_stage_beta)
            ReleaseStage.Stable -> return
        }
    LocalBrandDesign.current.components.ReleaseBadge(ReleaseBadgeParams(stage, label), modifier)
}

/** What the release stage means for the user, as a sentence; null for a stable release. */
@Composable
fun releaseNotice(): String? =
    when (LocalReleaseStage.current) {
        ReleaseStage.Alpha -> stringResource(R.string.release_notice_alpha)
        ReleaseStage.Beta -> stringResource(R.string.release_notice_beta)
        ReleaseStage.Stable -> null
    }

@Composable
fun WalletCard(modifier: Modifier = Modifier, tone: Tone = Tone.Neutral, content: @Composable ColumnScope.() -> Unit) {
    LocalBrandDesign.current.components.Card(CardParams(tone, content), modifier)
}

@Composable
fun WalletDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    LocalBrandDesign.current.components.Dialog(DialogParams(onDismissRequest, confirmButton, dismissButton, icon, title, text))
}

@Composable
fun WalletSheet(onDismissRequest: () -> Unit, openFully: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    LocalBrandDesign.current.components.Sheet(SheetParams(onDismissRequest, content, openFully))
}

/**
 * Where [WalletSnackbarHost]'s messages appear: Material's [SnackbarHost] with each message drawn by the brand. A message's action label is
 * its button; [SnackbarHostState.showSnackbar] says whether it was tapped. A swipe to either side dismisses it.
 */
@Composable
fun WalletSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        // A fresh swipe for each message.
        key(data) {
            val swipe = rememberSwipeToDismissBoxState()
            LaunchedEffect(swipe.currentValue) { if (swipe.currentValue != SwipeToDismissBoxValue.Settled) data.dismiss() }
            SwipeToDismissBox(swipe, backgroundContent = {}) {
                LocalBrandDesign.current.components.Snackbar(
                    SnackbarParams(data.visuals.message, data.visuals.actionLabel, data::performAction),
                    Modifier,
                )
            }
        }
    }
}

@Composable
fun WalletSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    LocalBrandDesign.current.components.Toggle(ToggleParams(ToggleKind.Switch, checked, onCheckedChange, enabled), modifier)
}

@Composable
fun WalletCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    LocalBrandDesign.current.components.Toggle(ToggleParams(ToggleKind.Checkbox, checked, onCheckedChange, enabled), modifier)
}

@Composable
fun WalletRadioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    LocalBrandDesign.current.components.Toggle(
        ToggleParams(ToggleKind.Radio, selected, onClick?.let { { _: Boolean -> it() } }, enabled),
        modifier,
    )
}

@Composable
fun WalletFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    LocalBrandDesign.current.components.Chip(
        ChipParams(kind = ChipKind.Filter, onClick, label, selected, enabled, leadingIcon, trailingIcon),
        modifier,
    )
}

@Composable
fun WalletAssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    LocalBrandDesign.current.components.Chip(
        ChipParams(kind = ChipKind.Assist, onClick, label, selected = false, enabled, leadingIcon, trailingIcon),
        modifier,
    )
}

@Composable
fun WalletSuggestionChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    LocalBrandDesign.current.components.Chip(ChipParams(ChipKind.Suggestion, onClick, label, enabled = enabled), modifier)
}

/** Progress along a line: indeterminate without [progress]. */
@Composable
fun WalletLinearProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    // An indeterminate one redraws every frame: in a layer of its own, that repaints it alone, not the whole page around it.
    LocalBrandDesign.current.components.Progress(ProgressParams(ProgressKind.Linear, progress), modifier.graphicsLayer())
}

/** A spinner: indeterminate without [progress]. */
@Composable
fun WalletCircularProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    // In a layer of its own, as WalletLinearProgress.
    LocalBrandDesign.current.components.Progress(ProgressParams(ProgressKind.Circular, progress), modifier.graphicsLayer())
}

@Composable
fun WalletNavigationBar(items: List<NavigationItem>, modifier: Modifier = Modifier) {
    LocalBrandDesign.current.components.NavigationBar(NavigationBarParams(items), modifier)
}
