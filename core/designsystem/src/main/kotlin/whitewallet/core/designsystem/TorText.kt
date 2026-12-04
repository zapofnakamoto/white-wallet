package whitewallet.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import whitewallet.brand.ui.ButtonKind
import whitewallet.core.model.TorNote
import whitewallet.lnurl.Lnurl

/** What a screen says about Tor: one phrasing on every screen ("Tor" is a name, never translated). */
@Composable
fun torText(note: TorNote): String =
    when (note) {
        is TorNote.Connecting -> stringResource(R.string.tor_connecting, note.percent)
        TorNote.Failed -> stringResource(R.string.tor_failed)
    }

/**
 * Tor's line where a screen says the phone is offline, or while an action waits for Tor. Starting, it says how far, and what waits goes on
 * by itself; failed, the screen's own [onRetry] starts it again (none where the screen tries again by itself).
 */
@Composable
fun TorLine(note: TorNote, onRetry: (() -> Unit)?) {
    Text(torText(note), textAlign = TextAlign.Center)
    if (note == TorNote.Failed && onRetry != null) {
        WalletButton(kind = ButtonKind.Text, onClick = onRetry) { Text(stringResource(R.string.try_again)) }
    }
}

/**
 * Whether [hostOrAddress] (a host, or `name@host`) is at a Tor-only host: where [TorOnlyAddressWarning] stands, nothing beside it says that
 * anyone can pay there.
 */
fun torOnly(hostOrAddress: String): Boolean = Lnurl.isOnion(hostOrAddress.substringAfterLast('@'))

/**
 * Under a home mint being chosen, or a Lightning address being shared, at a Tor-only host ([hostOrAddress]: a host, or `name@host`): most
 * payers' wallets can't reach it. Nothing for any other host.
 */
@Composable
fun TorOnlyAddressWarning(hostOrAddress: String, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Center) {
    if (!torOnly(hostOrAddress)) return
    Text(
        stringResource(R.string.home_tor_only_warning),
        modifier,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        textAlign = textAlign,
    )
}
