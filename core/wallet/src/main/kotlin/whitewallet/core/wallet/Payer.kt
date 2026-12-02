package whitewallet.core.wallet

import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.flow.first
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.lnurl.Bolt11
import whitewallet.lnurl.Bolt11Invoice
import whitewallet.lnurl.Lnurl
import whitewallet.lnurl.LnurlResponse
import whitewallet.lnurl.string
import whitewallet.lnurlcash.protocol.ProtocolViolation
import whitewallet.lnurlcash.protocol.RejectionKind

/** Where a payment goes. */
sealed interface PayDestination {
    data class Invoice(val invoice: Bolt11Invoice) : PayDestination

    /**
     * A LUD-06 pay link (a Lightning address, `lnurlp://` or bech32 LNURL). [internalTransfer] when the payee is on a mint this account
     * holds notes on: then a whole note goes to the payee's pay callback (LUD-26 internal transfer), without Lightning, and the mint picks
     * the payee's key.
     */
    data class PayLink(
        val url: String,
        val callback: String,
        val metadata: String,
        val minMsat: Long,
        val maxMsat: Long,
        val commentAllowed: Int,
        val internalTransfer: Boolean,
    ) : PayDestination
}

/** Why a payment can't be made (or wasn't). Every case maps to a full string in the app. */
enum class PayProblem {
    /** Not an invoice, Lightning address or pay link. */
    NotRecognized,

    /** A withdraw link: something to receive, which Claim takes. */
    WithdrawLink,

    /** An invoice that leaves the amount open (a note pays an exact amount). */
    NoAmount,
    Expired,

    /** The pay link or service couldn't be reached, or the phone is offline. */
    Unreachable,

    /** The mint the money is at didn't answer ([PayResult.Failed.host]), and no other mint could pay instead: nothing was paid. */
    MintNotAnswering,

    /** The signing key of the mint the money is at doesn't match the pinned one: nothing was sent (see [Pinning]). */
    KeyChanged,

    /** The payee's service refused (e.g. an unknown address). */
    PayeeRefused,

    /** The payee's invoice doesn't match what was asked for (amount or description hash). */
    InvoiceMismatch,

    /** The account's own address. */
    OwnAddress,

    /** Nothing to pay with. */
    NoFunds,

    /** More than the notes can pay. */
    TooMuch,

    /** The notes can't make exactly this amount (see [PayQuote.Unreachable]). */
    NotExact,

    /**
     * The amount has a fraction of a sat, and no note (or all of a mint's, merged) is worth exactly it: a note worth it can't be split off,
     * as a split's amount is whole sats. Only an invoice asks for such an amount.
     */
    NotWholeSats,
    BelowMinimum,
    AboveMaximum,

    /** The mint refused the payment; nothing was paid. */
    Refused,

    /** The invoice is the mint's own: it can't pay itself over Lightning. */
    OwnMintInvoice,

    /** An earlier payment used the invoice, whether it went through or not: only a new one can be paid. */
    InvoiceUsed,

    /** The mint tried and the payment failed: nothing was paid, and the money stays in the wallet. */
    PaymentFailed,
}

sealed interface PayPreview {
    data class Ready(
        val destination: PayDestination,
        /** The invoice's amount; null when the payer chooses it (within [minMsat]..[maxMsat]). */
        val fixedAmountMsat: Long?,
        val minMsat: Long,
        val maxMsat: Long,
        /** 0 when no comment can be sent (an invoice, or an internal transfer, which carries none). */
        val commentMaxLength: Int,
        /** Who is paid: the Lightning address or pay link identifier; null for a bare invoice. */
        val payee: String?,
        /** What the payee says the payment is for. */
        val description: String?,
        /** The most this account can pay to this destination. */
        val availableMsat: Long,
        /** The mint the user chose to pay from; null lets the wallet choose (see [Wallet.payOrder]). */
        val from: String? = null,
    ) : PayPreview {
        val internal: Boolean
            get() = (destination as? PayDestination.PayLink)?.internalTransfer == true
    }

    data class Invalid(val problem: PayProblem) : PayPreview
}

sealed interface PayQuote {
    /** Payable from [host]'s notes; the balance drops by the amount plus [feeMsat] (0 when merge refunds cover the split fee). */
    data class Ok(val amountMsat: Long, val feeMsat: Long, val host: String) : PayQuote

    /**
     * The notes can't make exactly this amount: one split needs change worth more than the base fee. Up to [maxWithChangeMsat], or exactly
     * [allMsat] (everything merged), works.
     */
    data class Unreachable(val maxWithChangeMsat: Long, val allMsat: Long) : PayQuote

    data class Invalid(val problem: PayProblem, val limitMsat: Long? = null) : PayQuote
}

sealed interface PayResult {
    data class Paid(val amountMsat: Long, val feeMsat: Long) : PayResult

    /** Sent; the payment's outcome isn't known yet. A later refresh settles it (see [Reconciler]). */
    data class Pending(val amountMsat: Long) : PayResult

    data class Failed(
        val problem: PayProblem,
        /** The mint's own words for a refusal the wallet doesn't recognize: its text, in its language, never the app's. */
        val mintMessage: String? = null,
        /** The mint that didn't answer ([PayProblem.MintNotAnswering]). */
        val host: String? = null,
    ) : PayResult
}

/**
 * Pays an invoice, Lightning address or pay link from the active account's notes. A note pays exactly one amount, so the notes are first
 * merged and split into one worth exactly that (see [PayPlanner]); then either that note is melted into the invoice (LUD-25), or, for a
 * payee on the same mint, it is spent to the payee's pay callback (LUD-26 internal transfer). Every step is journaled; a melt or transfer
 * is never retried.
 */
internal class Payer(private val wallet: Wallet) {
    private val mutator = NoteMutator(wallet)
    internal val log = ActivityLog(wallet)
    private val melter = Melter(wallet)

    /** Reads [input]; with [from], only that mint's notes pay it. */
    suspend fun preview(input: String, from: String? = null): PayPreview {
        val text = input.trim().let(::unwrapBip21)
        Bolt11.decode(text)?.let {
            return previewInvoice(it, from)
        }
        val url = Lnurl.resolve(text) ?: return PayPreview.Invalid(PayProblem.NotRecognized)
        // A k1 is a withdraw link's (maybe a note's spend): never sent from here.
        if (Lnurl.queryParams(url).any { it.first.equals("k1", ignoreCase = true) }) return PayPreview.Invalid(PayProblem.WithdrawLink)
        val response =
            try {
                wallet.client.get(url)
            } catch (e: IOException) {
                return PayPreview.Invalid(PayProblem.Unreachable)
            } catch (e: ProtocolViolation) {
                return PayPreview.Invalid(PayProblem.Unreachable)
            }
        val pay =
            when (response) {
                is LnurlResponse.PayRequest -> response
                is LnurlResponse.Error -> return PayPreview.Invalid(PayProblem.PayeeRefused)
                is LnurlResponse.WithdrawRequest -> return PayPreview.Invalid(PayProblem.WithdrawLink)
                is LnurlResponse.Ok,
                is LnurlResponse.Unrecognized -> return PayPreview.Invalid(PayProblem.NotRecognized)
            }
        val accountId = wallet.activeId()
        val payeeHost = Lnurl.host(url)?.lowercase()
        // Within a mint whose signing key doesn't match nothing moves: the payment goes over Lightning from another, if any.
        val holdsNotes = payeeHost != null && payable(accountId).any { it.host == payeeHost }
        // Paid from another mint, it goes over Lightning: a transfer only moves a note within its mint.
        val transfer = holdsNotes && (from == null || from == payeeHost) && sharesMint(accountId, pay, payeeHost)
        // One of the account's own addresses.
        if (wallet.store.addresses(accountId).first().any { Lnurl.lightningAddressUrl(it.address) == url }) {
            return PayPreview.Invalid(PayProblem.OwnAddress)
        }
        val destination =
            PayDestination.PayLink(url, pay.callback, pay.metadata, pay.minSendable, pay.maxSendable, pay.commentAllowed ?: 0, transfer)
        val identifier = pay.metadataEntries.firstOrNull { it.first == "text/identifier" || it.first == "text/email" }?.second
        val available = available(accountId, from ?: payeeHost.takeIf { transfer })
        if (available == 0L) return PayPreview.Invalid(nothingToPay(accountId, from ?: payeeHost.takeIf { transfer }))
        return PayPreview.Ready(
            destination,
            fixedAmountMsat = pay.minSendable.takeIf { it == pay.maxSendable },
            minMsat = pay.minSendable,
            maxMsat = pay.maxSendable,
            commentMaxLength = if (transfer) 0 else pay.commentAllowed ?: 0,
            payee = lightningAddress(text) ?: identifier ?: payeeHost,
            description = pay.metadataEntries.firstOrNull { it.first == "text/plain" }?.second,
            availableMsat = available,
            from = from,
        )
    }

    private suspend fun previewInvoice(invoice: Bolt11Invoice, from: String?): PayPreview {
        val amount = invoice.amountMsat ?: return PayPreview.Invalid(PayProblem.NoAmount)
        if (invoice.isExpired(wallet.now())) return PayPreview.Invalid(PayProblem.Expired)
        val available = available(wallet.activeId(), from)
        if (available == 0L) return PayPreview.Invalid(nothingToPay(wallet.activeId(), from))
        return PayPreview.Ready(PayDestination.Invoice(invoice), amount, amount, amount, 0, null, invoice.description, available, from)
    }

    suspend fun quote(preview: PayPreview.Ready, amountMsat: Long): PayQuote {
        if (amountMsat <= 0 || amountMsat < preview.minMsat) return PayQuote.Invalid(PayProblem.BelowMinimum, preview.minMsat)
        if (amountMsat > preview.maxMsat) return PayQuote.Invalid(PayProblem.AboveMaximum, preview.maxMsat)
        val accountId = wallet.activeId()
        val choice = choose(accountId, preview, amountMsat)
        if (choice != null) return PayQuote.Ok(amountMsat, choice.second.feeMsat.coerceAtLeast(0), choice.first)
        // No plan anywhere: too much for every mint, or an amount the notes can't make exactly.
        val (host, notes) =
            candidates(accountId, preview).maxByOrNull { (h, n) -> PayPlanner.max(n, baseFee(accountId, h)) }
                ?: return PayQuote.Invalid(nothingToPay(accountId, preview.from))
        return PayPlanner.noPlan(notes, amountMsat, baseFee(accountId, host))
    }

    suspend fun pay(preview: PayPreview.Ready, amountMsat: Long, comment: String?): PayResult {
        // A note the mint turned out not to know was set aside (see UnknownNotes): plan again without it.
        repeat(wallet.settings.paymentMaxRetriesAfterUnknownNote) {
            attempt(preview, amountMsat, comment)?.let {
                return it
            }
        }
        return attempt(preview, amountMsat, comment) ?: PayResult.Failed(PayProblem.Refused)
    }

    /** One try at paying; null when a note was set aside before anything was paid. */
    private suspend fun attempt(preview: PayPreview.Ready, amountMsat: Long, comment: String?): PayResult? {
        when (val quote = quote(preview, amountMsat)) {
            is PayQuote.Ok -> Unit
            is PayQuote.Unreachable -> return PayResult.Failed(PayProblem.NotExact)
            is PayQuote.Invalid -> return PayResult.Failed(quote.problem)
        }
        val accountId = wallet.activeId()
        var (host, plan) = choose(accountId, preview, amountMsat) ?: return PayResult.Failed(PayProblem.TooMuch)
        val destination = preview.destination
        // Who was paid; an invoice's description isn't a recipient, so a bare invoice has none.
        val counterparty = preview.payee

        // Melt: get the invoice first, so nothing is split for a payee that refuses. A transfer needs none.
        val transferTo = (destination as? PayDestination.PayLink)?.takeIf { it.internalTransfer }?.callback
        val invoice =
            when (destination) {
                is PayDestination.Invoice -> destination.invoice
                is PayDestination.PayLink if transferTo != null -> null
                is PayDestination.PayLink ->
                    when (val fetched = fetchInvoice(destination, amountMsat, comment)) {
                        is Fetched.Ok -> fetched.invoice
                        is Fetched.Problem -> return PayResult.Failed(fetched.problem)
                    }
            }
        if (invoice?.isExpired(wallet.now()) == true) return PayResult.Failed(PayProblem.Expired)
        // A mint that doesn't answer, or turns out to present another signing key, before anything is sent: the next one that can pay, if
        // any, pays instead.
        val silent = mutableSetOf<String>()
        while (true) {
            val result = payFrom(accountId, host, plan, amountMsat, invoice, transferTo, counterparty)
            if (result !is PayResult.Failed || result.problem !in GO_AROUND) return result
            silent += host
            choose(accountId, preview, amountMsat, skip = silent)?.let { (next, nextPlan) ->
                host = next
                plan = nextPlan
            } ?: return result
        }
    }

    /** Pays from [host]'s notes as [plan] says: melts into [invoice], or transfers to [transferTo]. Null as for [attempt]. */
    private suspend fun payFrom(
        accountId: String,
        host: String,
        plan: PayPlan,
        amountMsat: Long,
        invoice: Bolt11Invoice?,
        transferTo: String?,
        counterparty: String?,
    ): PayResult? {
        val note =
            when (val made = exact(accountId, host, plan, amountMsat)) {
                is MutationResult.Done -> made.outputs.first()
                // Nothing is paid; the merge or split itself is settled by reconciliation on a later refresh.
                is MutationResult.Pending -> return PayResult.Failed(PayProblem.Unreachable)
                is MutationResult.Refused -> return if (made.setAside.isNotEmpty()) null else made.toFailure()
                is MutationResult.Unreachable if !made.keyChanged -> return notAnswering(host)
                is MutationResult.Unreachable -> return made.toFailure()
            }
        val amount = note.amountMsat.takeIf { it > 0 } ?: invoice?.amountMsat ?: amountMsat
        return send(accountId, host, amount, plan.feeMsat, counterparty) { record ->
            if (invoice != null) melter.melt(accountId, host, note, invoice.raw, record)
            else melter.transfer(accountId, host, note, checkNotNull(transferTo), record)
        }
    }

    /** [host] didn't answer before anything was sent; offline, or over an unverified network, that says nothing about the mint. */
    private fun notAnswering(host: String): PayResult.Failed =
        if (wallet.silenceCounts(host)) {
            wallet.heardFrom(host, answered = false)
            PayResult.Failed(PayProblem.MintNotAnswering, host = host)
        } else PayResult.Failed(PayProblem.Unreachable)

    /** Whether the payee's pay link is on [host]'s mint, the one whose keys are pinned here: a note may go to its callback then. */
    private suspend fun sharesMint(accountId: String, pay: LnurlResponse.PayRequest, host: String): Boolean {
        val withdrawUrl = wallet.mintOf(accountId, host)?.withdrawUrl ?: return false
        return pay.raw.string("withdrawLink")?.let(Lnurl::resolve) == withdrawUrl
    }

    private sealed interface Fetched {
        data class Ok(val invoice: Bolt11Invoice) : Fetched

        data class Problem(val problem: PayProblem) : Fetched
    }

    /** LUD-06 step 2: asks the payee's service for an invoice and checks it is for this amount. */
    private suspend fun fetchInvoice(link: PayDestination.PayLink, amountMsat: Long, comment: String?): Fetched {
        val params =
            listOf("amount" to amountMsat.toString()) +
                listOfNotNull(
                    comment
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && link.commentAllowed > 0 }
                        ?.take(link.commentAllowed)
                        ?.let { "comment" to it }
                )
        val response =
            try {
                wallet.client.get(Lnurl.withQuery(link.callback, params))
            } catch (e: IOException) {
                return Fetched.Problem(PayProblem.Unreachable)
            } catch (e: ProtocolViolation) {
                return Fetched.Problem(PayProblem.Unreachable)
            }
        if (response is LnurlResponse.Error) return Fetched.Problem(PayProblem.PayeeRefused)
        val invoice = response.raw.string("pr")?.let(Bolt11::decode) ?: return Fetched.Problem(PayProblem.InvoiceMismatch)
        // The invoice must be for what was asked. LUD-06 dropped the check of its description hash against the metadata.
        if (invoice.amountMsat != amountMsat) return Fetched.Problem(PayProblem.InvoiceMismatch)
        return Fetched.Ok(invoice)
    }

    /**
     * Turns [plan]'s inputs into one note of exactly [amountMsat] on the account's wallet chain: used as is, merged, split, or merged then
     * split. Returns the last mutation (whose first output is that note), or the input itself when no mutation is needed.
     */
    internal suspend fun exact(accountId: String, host: String, plan: PayPlan, amountMsat: Long): MutationResult {
        var inputs = plan.inputs
        val target = OutputSpec(accountId, KeySet.Wallet)
        if (!plan.merge && !plan.split) return MutationResult.Done(inputs, journalId = "")
        if (plan.merge) {
            val merged = mutator.merge(accountId, host, inputs, target)
            if (!plan.split || merged !is MutationResult.Done) return merged
            inputs = merged.outputs
        }
        return mutator.split(
            fromId = accountId,
            host,
            inputs,
            outputs = listOf(target, OutputSpec(accountId, KeySet.Change)),
            splitMsat = amountMsat,
        )
    }

    /** Spends a note with [spend] (see [Melter]) and records the payment in History. */
    private suspend fun send(
        accountId: String,
        host: String,
        amount: Long,
        feeMsat: Long,
        counterparty: String?,
        spend: suspend (record: suspend (journalId: String) -> Unit) -> MeltOutcome,
    ): PayResult? {
        val outcome = spend { journalId ->
            log.record(
                id = "pay:$journalId",
                accountId,
                kind = ActivityKind.Sent,
                amountMsat = amount,
                host,
                status = ActivityStatus.Pending,
                feeMsat = feeMsat.takeIf { it > 0 },
                counterparty,
                journalId = journalId,
            )
        }
        if (outcome != MeltOutcome.Unreachable) wallet.heardFrom(host)
        return when (outcome) {
            is MeltOutcome.Paid -> PayResult.Paid(amount, feeMsat.coerceAtLeast(0))
            is MeltOutcome.Pending -> PayResult.Pending(amount)
            is MeltOutcome.PaymentFailed -> PayResult.Failed(PayProblem.PaymentFailed)
            is MeltOutcome.Refused -> refused(outcome.reason)
            MeltOutcome.Unreachable -> notAnswering(host)
            MeltOutcome.KeyChanged -> PayResult.Failed(PayProblem.KeyChanged)
            MeltOutcome.NoteGone -> null
        }
    }

    /** The mint and plan to pay [amountMsat] with: the home mint first, then the others (or the other way round, see [Wallet.payOrder]). */
    private suspend fun choose(
        accountId: String,
        preview: PayPreview.Ready,
        amountMsat: Long,
        skip: Set<String> = emptySet(),
    ): Pair<String, PayPlan>? =
        candidates(accountId, preview)
            .filter { it.first !in skip }
            .firstNotNullOfOrNull { (host, notes) ->
                PayPlanner.plan(notes, amountMsat, baseFee(accountId, host))?.let { host to it }
            }

    private suspend fun candidates(accountId: String, preview: PayPreview.Ready): List<Pair<String, List<Note>>> {
        val transferHost =
            (preview.destination as? PayDestination.PayLink)?.takeIf { it.internalTransfer }?.url?.let(Lnurl::host)?.lowercase()
        val order = wallet.payOrder(accountId)
        // A mint that didn't answer the last time is tried last: asking it first would wait for nothing.
        val silent = wallet.mintsNotAnswering.first()
        return payable(accountId)
            .groupBy { it.host }
            .filterKeys { (transferHost == null || it == transferHost) && (preview.from == null || it == preview.from) }
            .entries
            .sortedWith(compareBy({ it.key in silent }, { order(it.key) }))
            .map { it.key to it.value }
    }

    /**
     * The most one payment can be from each mint's notes, by host; mints without notes that can pay aren't in it, nor those whose signing
     * key doesn't match ([Wallet.mintsWithChangedKey]).
     */
    suspend fun availableByMint(): Map<String, Long> {
        val accountId = wallet.activeId()
        return payable(accountId).groupBy { it.host }.mapValues { (host, notes) -> PayPlanner.max(notes, baseFee(accountId, host)) }
    }

    private suspend fun available(accountId: String, onlyHost: String?): Long =
        payable(accountId)
            .groupBy { it.host }
            .filterKeys { onlyHost == null || it == onlyHost }
            .maxOfOrNull { (host, notes) -> PayPlanner.max(notes, baseFee(accountId, host)) } ?: 0

    private suspend fun baseFee(accountId: String, host: String): Long = wallet.mintOf(accountId, host)?.feeBaseMsat ?: 0

    /** What can pay now: [outstanding], but not on a mint whose signing key doesn't match: nothing is sent there. */
    private suspend fun payable(accountId: String): List<Note> {
        val changed = wallet.mintsWithChangedKey.first()
        return outstanding(accountId).filter { it.host !in changed }
    }

    /** Why nothing can pay (from [onlyHost], if given): money there only on a mint whose signing key doesn't match, or none at all. */
    private suspend fun nothingToPay(accountId: String, onlyHost: String?): PayProblem {
        val changed = wallet.mintsWithChangedKey.first()
        val held = outstanding(accountId).any { it.host in changed && (onlyHost == null || it.host == onlyHost) }
        return if (held) PayProblem.KeyChanged else PayProblem.NoFunds
    }

    /** What can pay: notes on the wallet's own keys, so every spend is a `ck1`. A note held as a link is claimed onto them first. */
    private suspend fun outstanding(accountId: String): List<Note> =
        wallet.store.notes(accountId, setOf(NoteState.Outstanding)).first().filter {
            it.kind == NoteKind.KeyPath && it.index != null && it.isPickable()
        }

    private fun refused(reason: String?): PayResult.Failed =
        when (RejectionKind.fromReason(reason)) {
            RejectionKind.OwnInvoice -> PayResult.Failed(PayProblem.OwnMintInvoice)
            RejectionKind.InvoiceUsed -> PayResult.Failed(PayProblem.InvoiceUsed)
            RejectionKind.Pending,
            RejectionKind.Spent,
            RejectionKind.NoteUnknown,
            RejectionKind.AlreadyInUse,
            RejectionKind.RateLimited,
            RejectionKind.InsufficientValue,
            RejectionKind.TooManyK1,
            RejectionKind.Other ->
                PayResult.Failed(PayProblem.Refused, mintMessage(reason, wallet.settings.paymentMintMessageMaxCharacters))
        }

    internal fun MutationResult.toFailure(): PayResult.Failed =
        when (this) {
            is MutationResult.Refused ->
                if (kind == RejectionKind.InsufficientValue) PayResult.Failed(PayProblem.TooMuch) else refused(reason)
            is MutationResult.Unreachable if keyChanged -> PayResult.Failed(PayProblem.KeyChanged)
            is MutationResult.Done,
            is MutationResult.Pending,
            is MutationResult.Unreachable -> PayResult.Failed(PayProblem.Unreachable)
        }

    companion object {
        /** Why a mint didn't pay with nothing sent, so another that can pays instead (see [attempt]). */
        private val GO_AROUND = setOf(PayProblem.MintNotAnswering, PayProblem.KeyChanged)

        /** A mint's refusal as one line of plain text of at most [max] characters: a mint can write anything. */
        internal fun mintMessage(reason: String?, max: Int): String? =
            reason
                ?.filterNot { Character.getType(it) == Character.FORMAT.toInt() }
                ?.replace(Regex("\\p{Cntrl}+"), " ")
                ?.trim()
                ?.take(max)
                ?.takeIf { it.isNotEmpty() }

        /** `bitcoin:<address>?lightning=<invoice>` (BIP-21 with a Lightning fallback) to the invoice. */
        fun unwrapBip21(text: String): String {
            if (!text.startsWith("bitcoin:", ignoreCase = true)) return text
            return Lnurl.queryParams("bitcoin://x" + text.substringAfter(':').let { if ('?' in it) "?" + it.substringAfter('?') else "" })
                .firstOrNull { it.first.equals("lightning", ignoreCase = true) }
                ?.second ?: text
        }

        private fun lightningAddress(text: String): String? =
            text.removePrefix("lightning:").removePrefix("LIGHTNING:").trim().takeIf { Lnurl.lightningAddressUrl(it) != null }?.lowercase()

        fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
