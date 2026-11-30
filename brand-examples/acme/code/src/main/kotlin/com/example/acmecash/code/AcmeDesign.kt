package com.example.acmecash.code

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import whitewallet.brand.WalletStatus
import whitewallet.brand.ui.ActivityIconParams
import whitewallet.brand.ui.Anchor
import whitewallet.brand.ui.BrandComponents
import whitewallet.brand.ui.BrandDesign
import whitewallet.brand.ui.ButtonKind
import whitewallet.brand.ui.ButtonParams
import whitewallet.brand.ui.DecorationContext
import whitewallet.brand.ui.DefaultComponents
import whitewallet.brand.ui.MoneyDirection
import whitewallet.brand.ui.NoteFaceParams
import whitewallet.brand.ui.NoteFacePlace
import whitewallet.brand.ui.NoteFaceSize
import whitewallet.brand.ui.Tone
import whitewallet.brand.ui.inBalance
import whitewallet.brand.ui.walletColors

/**
 * Acme's design in code, on top of its resources (palette, corners): squarer primary buttons, square History icons, a status light above
 * the balance and in every loading spinner, and notes as banknotes (digital cash). Everything else is the app's default.
 */
object AcmeDesign : BrandDesign {
    override val components: BrandComponents = AcmeComponents

    @Composable
    override fun Decoration(anchor: Anchor, context: DecorationContext, default: @Composable () -> Unit) {
        when (anchor) {
            Anchor.HomeHeader -> StatusLight(context.status)
            // The light sits in the spinner, on Home's loading screen and on any page that takes a while to load.
            Anchor.Loading,
            Anchor.PageLoading ->
                Box(contentAlignment = Alignment.Center) {
                    default()
                    StatusLight(context.status)
                }
            else -> default()
        }
    }
}

private object AcmeComponents : BrandComponents {
    /** Primary actions are squarer than Material's pill; the rest stays as it is. */
    @Composable
    override fun Button(params: ButtonParams, modifier: Modifier) {
        if (params.kind != ButtonKind.Primary || params.tone != Tone.Neutral) return DefaultComponents.button(params, modifier)
        Button(params.onClick, modifier, enabled = params.enabled && !params.busy, shape = RoundedCornerShape(6.dp)) {
            if (params.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else params.content(this)
        }
    }

    /** History icons on a rounded square instead of a circle; an automatic entry's square is outlined, not filled. */
    @Composable
    override fun ActivityIcon(params: ActivityIconParams, modifier: Modifier) {
        val color =
            when {
                !params.settled || params.direction == MoneyDirection.Within -> MaterialTheme.colorScheme.onSurfaceVariant
                params.direction == MoneyDirection.In -> MaterialTheme.walletColors.incoming
                else -> MaterialTheme.walletColors.outgoing
            }
        val shape = RoundedCornerShape(8.dp)
        val frame = if (params.automatic) Modifier.border(1.5.dp, color, shape) else Modifier.background(color.copy(alpha = 0.12f), shape)
        Box(modifier.size(40.dp).then(frame), contentAlignment = Alignment.Center) {
            Icon(params.icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        }
    }

    /**
     * A banknote: in the list a small bill beside the amount, on a note's own page the whole bill, with the provider as its issuer, the
     * amount as its denomination and the QR code (drawn by the app) in its middle. A bill out of the balance (being paid, unclear, set
     * aside, handed out) is printed faded; a handed-out one's row names its provider, as it has no heading above it. A certified bill's
     * seals are filled. All bills share one palette and one design ([NoteFaceParams.colors] and [NoteFaceParams.pattern] are left unused):
     * Acme's provider is the issuer of every note. Its mints keep the default mark beside their names. The app's texts are drawn as `Text`.
     */
    @Composable
    override fun NoteFace(params: NoteFaceParams, modifier: Modifier) {
        when (params.size) {
            NoteFaceSize.Row ->
                Row(
                    modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    params.selected?.let { Checkbox(it, onCheckedChange = null, enabled = params.enabled) }
                    Bill(
                        Modifier.size(width = 44.dp, height = 28.dp),
                        corner = 4.dp,
                        seal = 5.dp,
                        certified = params.certified,
                        faded = params.outOfBalance,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(params.amount, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        params.statusText?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        params.mint
                            ?.takeIf { params.place == NoteFacePlace.Shared }
                            ?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        params.comment?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    params.age?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            NoteFaceSize.Large ->
                Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Bill(
                        Modifier.matchParentSize(),
                        corner = 12.dp,
                        seal = 14.dp,
                        certified = params.certified,
                        faded = params.qrCode == null && params.outOfBalance,
                    )
                    Column(
                        Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        params.mint?.let {
                            Text(
                                it.uppercase(),
                                style = MaterialTheme.typography.labelMedium,
                                letterSpacing = 2.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            params.amount,
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        // The QR code stays exactly as the app draws it: white and unfaded, on a plain margin of its own.
                        params.qrCode?.let { qr -> Box(Modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(8.dp)) { qr() } }
                    }
                }
        }
    }
}

/** Not in the balance, as the app draws it greyed out: its status says so, or it was handed out. */
private val NoteFaceParams.outOfBalance: Boolean
    get() = !status.inBalance || place == NoteFacePlace.Shared

/** The paper of a bill: tinted, a double border and a round seal in each corner, filled when [certified]. Decorative. */
@Composable
private fun Bill(modifier: Modifier, corner: Dp, seal: Dp, certified: Boolean, faded: Boolean) {
    val ink = MaterialTheme.colorScheme.primary.copy(alpha = if (faded) 0.35f else 1f)
    val paper = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (faded) 0.25f else 0.6f)
    val shape = RoundedCornerShape(corner)
    Canvas(
        modifier
            .background(paper, shape)
            .border(1.5.dp, ink, shape)
            .padding(3.dp)
            .border(0.75.dp, ink.copy(alpha = ink.alpha * 0.6f), RoundedCornerShape(corner - 1.dp))
    ) {
        val r = seal.toPx() / 2
        val inset = r + 4.dp.toPx()
        for (x in listOf(inset, size.width - inset)) for (y in listOf(inset, size.height - inset)) {
            if (certified) drawCircle(ink, r, Offset(x, y)) else drawCircle(ink, r, Offset(x, y), style = Stroke(1.dp.toPx()))
        }
    }
}

/** A small light: green with money, amber while the wallet works, grey when empty, red when something is wrong. */
@Composable
private fun StatusLight(status: WalletStatus) {
    val target =
        when (status) {
            WalletStatus.Idle,
            is WalletStatus.PaymentReceived -> MaterialTheme.walletColors.success
            is WalletStatus.Problem -> MaterialTheme.colorScheme.error
            is WalletStatus.Working -> MaterialTheme.walletColors.warning
            else -> MaterialTheme.colorScheme.outline
        }
    val color by animateColorAsState(target)
    Canvas(Modifier.size(12.dp)) { drawCircle(color) }
}
