package whitewallet.core.designsystem

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import whitewallet.brand.ui.LocalReduceMotion
import whitewallet.brand.ui.walletColors
import whitewallet.core.model.TorStatus

/** Faded: Tor connecting (where motion is reduced) or not connected. */
private const val FADED = 0.5f

/** The lowest point of the connecting pulse. */
private const val PULSE_LOW = 0.3f

/** One way of the connecting pulse: slow, a breath rather than a blink. */
private const val PULSE_MILLIS = 900

/** The onion's colour for a state: connected in the success colour, couldn't connect in the error colour, otherwise faded. */
@Composable
private fun torColor(status: TorStatus): Color =
    when (status) {
        TorStatus.Ready -> MaterialTheme.walletColors.success
        TorStatus.Failed -> MaterialTheme.colorScheme.error
        is TorStatus.Starting,
        TorStatus.Off -> LocalContentColor.current.copy(alpha = FADED)
    }

/**
 * Tor's state at a glance, the same on every screen: the onion green when connected, red when it couldn't connect, faded when not
 * connected, and gently pulsing while it connects (still and faded where the phone reduces motion).
 */
@Composable
fun TorStatusIcon(status: TorStatus, contentDescription: String?, modifier: Modifier = Modifier) {
    val pulse =
        if (status is TorStatus.Starting && !LocalReduceMotion.current) {
            rememberInfiniteTransition("tor")
                .animateFloat(
                    initialValue = 1f,
                    targetValue = PULSE_LOW,
                    animationSpec = infiniteRepeatable(tween(PULSE_MILLIS), RepeatMode.Reverse),
                    label = "connecting",
                )
        } else {
            null
        }
    val tint = if (pulse != null) LocalContentColor.current else torColor(status)
    Icon(
        painterResource(R.drawable.ic_tor),
        contentDescription,
        modifier.graphicsLayer { pulse?.let { alpha = it.value } },
        tint = tint,
    )
}

/** Tor's state in words, the same wherever it is said or read aloud. */
@Composable
fun torStatusText(status: TorStatus): String =
    when (status) {
        is TorStatus.Starting -> stringResource(R.string.tor_connecting, status.percent)
        TorStatus.Ready -> stringResource(R.string.tor_connected)
        TorStatus.Failed -> stringResource(R.string.tor_failed)
        TorStatus.Off -> stringResource(R.string.tor_not_connected)
    }

/**
 * Tor's state as a line of its own under a Tor switch: the onion as on Home and what it means in words. Connecting says how far; the words
 * keep a readable colour (couldn't connect in the error colour), the onion carries the state's colour.
 */
@Composable
fun TorStatusLine(status: TorStatus, modifier: Modifier = Modifier) {
    val text = torStatusText(status)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TorStatusIcon(status, contentDescription = null, Modifier.size(20.dp))
        Text(
            text,
            color = if (status == TorStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
