package whitewallet.core.wallet

import fr.acinq.bitcoin.ByteVector32
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.lnurl.Bolt11
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.protocol.MintFee
import whitewallet.lnurlcash.protocol.MintingPayRequest
import whitewallet.lnurlcash.protocol.NoteLookupError
import whitewallet.lnurlcash.protocol.ProtocolViolation
import whitewallet.lnurlcash.protocol.RejectionKind
import whitewallet.lnurlcash.protocol.Requests

/** Why a note action can't be done (or wasn't). Every case maps to a full string in the app. */
enum class NoteProblem {
    /** A selected note isn't an outstanding note of this account (any more). */
    NotFound,

    /** The selected notes are on different mints; combine or move one mint's notes at a time. */
    DifferentMints,

    /** Combining needs at least two notes. */
    TooFewNotes,

    /** A split amount must leave change worth more than the split fee (see [NoteManager.splitLimits]). */
    InvalidAmount,

    /** The notes are already on that mint. */
    SameMint,

    /** The target isn't a usable LNURLcash mint. */
    MintInvalid,
    Unreachable,

    /** A mint's signing key doesn't match the pinned one: nothing was sent there (see [Pinning]). */
    KeyChanged,

    /** The target accepts less (or more) than the notes are worth. */
    BelowMinimum,
    AboveMaximum,

    /** The target's invoice doesn't match what was asked for. */
    InvoiceMismatch,

    /** A mint refused; nothing changed. */
    Refused,

    /** The payment to the target failed: nothing was paid, and the money stays in the wallet. */
    PaymentFailed,

    /** Not moved: the quote wasn't accepted (an automatic move over the fee cap). Nothing was sent. */
    Declined,
}

sealed interface NoteActionResult {
    data class Done(val notes: List<Note>) : NoteActionResult

    /** Sent, outcome unknown; a later refresh settles it. */
    data object Pending : NoteActionResult

    data class Failed(val problem: NoteProblem) : NoteActionResult
}

/**
 * The amounts a note can be split into: [minMsat]..[maxMsat] for the first part, in whole sats, the rest minus [feeMsat] as change (at
 * least 1 msat).
 */
/**
 * What can be split off a note: from [minMsat] to [maxMsat], in whole sats, at the mint's [feeMsat]. [afterFeeMsat] is what the two notes
 * are worth together, the note less the fee: the change is that less the amount split off.
 */
data class SplitLimits(val minMsat: Long, val maxMsat: Long, val feeMsat: Long, val afterFeeMsat: Long)

sealed interface MintMoveQuote {
    data class Ready(
        val fromHost: String,
        val toHost: String,
        /** What leaves [fromHost]: the notes' value, merged into one. */
        val amountMsat: Long,
        /** What should arrive on [toHost], after its mint fee; the new note's certified value is authoritative. */
        val expectedMsat: Long,
    ) : MintMoveQuote {
        val feeMsat: Long
            get() = amountMsat - expectedMsat
    }

    data class Invalid(val problem: NoteProblem, val limitMsat: Long? = null) : MintMoveQuote
}

sealed interface MintMoveResult {
    /** [feeMsat]: the notes moved less what arrived; negative when the mints paid back more than they kept. */
    data class Moved(val arrivedMsat: Long, val feeMsat: Long) : MintMoveResult

    /** Paid, but the new note hasn't shown up yet (or the payment is still in flight); a later refresh settles it. */
    data object Pending : MintMoveResult

    /** Nothing was paid. [limitMsat]: the target's minimum or maximum, for [NoteProblem.BelowMinimum]/[NoteProblem.AboveMaximum]. */
    data class Failed(val problem: NoteProblem, val limitMsat: Long? = null) : MintMoveResult
}

/**
 * What the notes page does with notes: combine (merge) and split them on their mint, and move them to another mint. A move melts the notes
 * (merged into one first) into an invoice from the target's own minting payRequest whose comment names a fresh key of this account there
 * (LUD-25 minting), so the target mints the note to us. Both sides are journaled: the melt, and a [OperationType.Mint] entry for the note
 * expected on the target, linked by its detail to the melt and settled by [MintReconciler].
 */
internal class NoteManager(private val wallet: Wallet) {
    private val mutator = NoteMutator(wallet)
    private val guard = IndexGuard(wallet)
    private val log = ActivityLog(wallet)
    private val melter = Melter(wallet)
    private val onboarding = Onboarding(wallet)

    suspend fun combine(ids: Collection<String>): NoteActionResult {
        val accountId = wallet.activeId()
        val notes =
            when (val selected = select(accountId, ids)) {
                is Selected.Ok -> selected.notes
                is Selected.Problem -> return NoteActionResult.Failed(selected.problem)
            }
        if (notes.size < 2) return NoteActionResult.Failed(NoteProblem.TooFewNotes)
        val host = notes.first().host
        val result = mutator.merge(accountId, host, notes, OutputSpec(accountId, KeySet.Wallet))
        val inputs = notes.sumOf { it.amountMsat }
        when (result) {
            is MutationResult.Done ->
                result.outputs.single().let { out ->
                    log.record(
                        id = "op:${result.journalId}",
                        accountId,
                        kind = ActivityKind.Combined,
                        amountMsat = out.amountMsat.takeIf { it > 0 } ?: inputs,
                        host,
                        feeMsat = ActivityLog.fee(inputs, result.outputs),
                        noteCount = notes.size,
                        journalId = result.journalId,
                    )
                }
            is MutationResult.Pending ->
                log.record(
                    id = "op:${result.journalId}",
                    accountId,
                    kind = ActivityKind.Combined,
                    amountMsat = inputs,
                    host,
                    status = ActivityStatus.Pending,
                    noteCount = notes.size,
                    journalId = result.journalId,
                )
            is MutationResult.Refused,
            is MutationResult.Unreachable -> Unit
        }
        return result.toAction()
    }

    suspend fun splitLimits(id: String): SplitLimits? {
        val note = select(wallet.activeId(), listOf(id)).let { (it as? Selected.Ok)?.notes?.single() } ?: return null
        val fee = baseFee(note.accountId, note.host)
        val max = note.amountMsat - fee - 1
        return SplitLimits(1_000, max - max % 1_000, fee, note.amountMsat - fee).takeIf { it.maxMsat >= it.minMsat }
    }

    suspend fun split(id: String, amountMsat: Long): NoteActionResult {
        val accountId = wallet.activeId()
        val note =
            when (val selected = select(accountId, listOf(id))) {
                is Selected.Ok -> selected.notes.single()
                is Selected.Problem -> return NoteActionResult.Failed(selected.problem)
            }
        val limits = splitLimits(id) ?: return NoteActionResult.Failed(NoteProblem.InvalidAmount)
        if (amountMsat !in limits.minMsat..limits.maxMsat || !Requests.isWholeSats(amountMsat)) {
            return NoteActionResult.Failed(NoteProblem.InvalidAmount)
        }
        val outputs = listOf(OutputSpec(accountId, KeySet.Wallet), OutputSpec(accountId, KeySet.Change))
        val result =
            mutator.split(
                fromId = accountId,
                note.host,
                inputs = listOf(note),
                outputs,
                splitMsat = amountMsat,
            )
        when (result) {
            is MutationResult.Done ->
                log.record(
                    id = "op:${result.journalId}",
                    accountId,
                    kind = ActivityKind.Split,
                    note.amountMsat,
                    note.host,
                    feeMsat = limits.feeMsat.takeIf { it > 0 },
                    noteCount = 2,
                    journalId = result.journalId,
                )
            is MutationResult.Pending ->
                log.record(
                    id = "op:${result.journalId}",
                    accountId,
                    kind = ActivityKind.Split,
                    note.amountMsat,
                    note.host,
                    status = ActivityStatus.Pending,
                    noteCount = 2,
                    journalId = result.journalId,
                )
            is MutationResult.Refused,
            is MutationResult.Unreachable -> Unit
        }
        return result.toAction()
    }

    suspend fun quoteMove(ids: Collection<String>, toHost: String): MintMoveQuote =
        when (val q = prepareMove(wallet.activeId(), ids, toHost)) {
            is PreparedMove.Ready -> q.quote
            is PreparedMove.Problem -> MintMoveQuote.Invalid(q.problem, q.limitMsat)
        }

    suspend fun move(ids: Collection<String>, toHost: String): MintMoveResult =
        move(wallet.activeId(), ids, toHost, automatic = false) { _, _ -> true }

    /**
     * Moves [ids] of [accountId] to [toHost] if [accept] agrees with the quote (asked once, before anything is sent; a refusal returns
     * [MintMoveResult.Failed] with [NoteProblem.Declined]). [automatic] marks the History row as done by the note policies.
     */
    suspend fun move(
        accountId: String,
        ids: Collection<String>,
        toHost: String,
        automatic: Boolean,
        accept: (quote: MintMoveQuote.Ready, notesMsat: Long) -> Boolean,
    ): MintMoveResult {
        val prepared =
            when (val q = prepareMove(accountId, ids, toHost)) {
                is PreparedMove.Ready -> q
                is PreparedMove.Problem -> return MintMoveResult.Failed(q.problem, q.limitMsat)
            }
        if (!accept(prepared.quote, prepared.notes.sumOf { it.amountMsat })) return MintMoveResult.Failed(NoteProblem.Declined)
        val quote = prepared.quote
        var notes = prepared.notes
        // The fee is measured from the notes as the user saw them, as the quote is: a merge's refund lowers it, never hides in it.
        val notesMsat = notes.sumOf { it.amountMsat }

        // One note pays one invoice: merge first. If anything later fails, the notes are just combined.
        if (notes.size > 1) {
            when (val merged = mutator.merge(accountId, quote.fromHost, notes, OutputSpec(accountId, KeySet.Wallet))) {
                is MutationResult.Done -> notes = merged.outputs
                is MutationResult.Pending -> return MintMoveResult.Pending
                is MutationResult.Refused -> return MintMoveResult.Failed(NoteProblem.Refused)
                is MutationResult.Unreachable -> return MintMoveResult.Failed(merged.problem)
            }
        }
        val note = notes.single()
        val amount = note.amountMsat.takeIf { it > 0 } ?: quote.amountMsat

        // The target mints to a fresh key of ours: reserve it (persist before disclose), then ask for its invoice.
        val fetched = MintInvoice.forFreshKey(wallet, guard, accountId, quote.toHost, prepared.pay, amount)
        val output = fetched.output
        val invoice =
            when (val answer = fetched.answer) {
                is MintInvoice.Ok -> answer.invoice
                MintInvoice.Unreachable -> return MintMoveResult.Failed(NoteProblem.Unreachable)
                MintInvoice.InUse,
                MintInvoice.Refused -> return MintMoveResult.Failed(NoteProblem.Refused)
                MintInvoice.Mismatch -> return MintMoveResult.Failed(NoteProblem.InvoiceMismatch)
            }

        val target = wallet.mintOf(accountId, quote.toHost) ?: return MintMoveResult.Failed(NoteProblem.MintInvalid)
        val mintId = UUID.randomUUID().toString()
        val expected = quote.expectedMsat
        val melted =
            melter.melt(accountId, quote.fromHost, note, invoice) { meltId ->
                MintInvoice.journal(wallet, mintId, accountId, target, output, invoice, detail = meltId)
                log.record(
                    id = "mint:$mintId",
                    accountId,
                    kind = ActivityKind.MovedMint,
                    amountMsat = expected,
                    host = quote.fromHost,
                    status = ActivityStatus.Pending,
                    feeMsat = (notesMsat - expected).takeIf { it > 0 },
                    counterparty = quote.toHost,
                    automatic = automatic,
                    journalId = mintId,
                )
            }
        val mints = MintReconciler(wallet)
        return when (melted) {
            is MeltOutcome.Paid -> awaitMint(mints, mintId, output.ref.q, notesMsat, expected)
            is MeltOutcome.Pending -> MintMoveResult.Pending
            is MeltOutcome.PaymentFailed,
            is MeltOutcome.Refused -> {
                mints.entry(mintId)?.let { mints.reconcile(it) }
                MintMoveResult.Failed(if (melted is MeltOutcome.Refused) NoteProblem.Refused else NoteProblem.PaymentFailed)
            }
            MeltOutcome.Unreachable -> MintMoveResult.Failed(NoteProblem.Unreachable)
            MeltOutcome.KeyChanged -> MintMoveResult.Failed(NoteProblem.KeyChanged)
            MeltOutcome.NoteGone -> MintMoveResult.Failed(NoteProblem.Refused)
        }
    }

    /** The target mints once it sees the payment; give it a moment. */
    private suspend fun awaitMint(mints: MintReconciler, mintId: String, q: String, notesMsat: Long, expected: Long): MintMoveResult {
        var wait = 250L
        val deadline = wallet.now() + wallet.payWaitMillis
        while (true) {
            val entry = mints.entry(mintId) ?: return MintMoveResult.Pending
            if (mints.reconcile(entry) == JournalStatus.Confirmed) {
                val arrived = wallet.store.note(q)?.amountMsat ?: expected
                return MintMoveResult.Moved(arrived, notesMsat - arrived)
            }
            if (wallet.now() >= deadline) return MintMoveResult.Pending
            delay(wait)
            wait = (wait * 2).coerceAtMost(2_000)
        }
    }

    private sealed interface PreparedMove {
        data class Ready(val quote: MintMoveQuote.Ready, val notes: List<Note>, val pay: MintingPayRequest) : PreparedMove

        data class Problem(val problem: NoteProblem, val limitMsat: Long? = null) : PreparedMove
    }

    private suspend fun prepareMove(accountId: String, ids: Collection<String>, toHost: String): PreparedMove {
        val notes =
            when (val selected = select(accountId, ids)) {
                is Selected.Ok -> selected.notes
                is Selected.Problem -> return PreparedMove.Problem(selected.problem)
            }
        val fromHost = notes.first().host
        val host = Onboarding.normalizeHost(toHost) ?: return PreparedMove.Problem(NoteProblem.MintInvalid)
        if (host == fromHost) return PreparedMove.Problem(NoteProblem.SameMint)
        // Notes claimed from a mint before its record was kept: paying out of it needs the record.
        if (wallet.mintOf(accountId, fromHost) == null) {
            when (val source = onboarding.connectMint(wallet.walletOf(accountId), fromHost)) {
                is ConnectResult.Connected -> Unit
                is ConnectResult.Failed -> return PreparedMove.Problem(source.problem)
            }
        }
        val pay =
            try {
                wallet.client.servicePayRequest(host)
            } catch (e: ProtocolViolation) {
                return PreparedMove.Problem(NoteProblem.MintInvalid)
            } catch (e: IOException) {
                return PreparedMove.Problem(NoteProblem.Unreachable)
            }
        // Pins the target's signing key and stores it as one of the account's mints.
        when (val connected = onboarding.connectMint(wallet.walletOf(accountId), host)) {
            is ConnectResult.Connected -> Unit
            is ConnectResult.Failed -> return PreparedMove.Problem(connected.problem)
        }
        val amount = PayPlanner.max(notes, baseFee(accountId, fromHost))
        if (amount < pay.pay.minSendable) return PreparedMove.Problem(NoteProblem.BelowMinimum, pay.pay.minSendable)
        if (amount > pay.pay.maxSendable) return PreparedMove.Problem(NoteProblem.AboveMaximum, pay.pay.maxSendable)
        val expected = MintFee.expectedNoteMsat(pay.fee, amount)
        if (expected <= 0) return PreparedMove.Problem(NoteProblem.BelowMinimum, pay.pay.minSendable)
        return PreparedMove.Ready(MintMoveQuote.Ready(fromHost, host, amount, expected), notes, pay)
    }

    private sealed interface Selected {
        data class Ok(val notes: List<Note>) : Selected

        data class Problem(val problem: NoteProblem) : Selected
    }

    /** The account's outstanding key-path notes with [ids], all on one mint. */
    private suspend fun select(accountId: String, ids: Collection<String>): Selected {
        if (ids.isEmpty()) return Selected.Problem(NoteProblem.NotFound)
        val byId =
            wallet.store
                .notes(accountId, setOf(NoteState.Outstanding))
                .first()
                .filter { it.kind == NoteKind.KeyPath && it.index != null }
                .associateBy { it.id }
        val notes = ids.distinct().map { byId[it] ?: return Selected.Problem(NoteProblem.NotFound) }
        if (notes.map { it.host }.distinct().size > 1) return Selected.Problem(NoteProblem.DifferentMints)
        return Selected.Ok(notes.sortedByDescending { it.amountMsat })
    }

    private suspend fun baseFee(accountId: String, host: String): Long = wallet.mintOf(accountId, host)?.feeBaseMsat ?: 0

    private fun MutationResult.toAction(): NoteActionResult =
        when (this) {
            is MutationResult.Done -> NoteActionResult.Done(outputs)
            is MutationResult.Pending -> NoteActionResult.Pending
            is MutationResult.Refused ->
                NoteActionResult.Failed(if (kind == RejectionKind.InsufficientValue) NoteProblem.InvalidAmount else NoteProblem.Refused)
            is MutationResult.Unreachable -> NoteActionResult.Failed(problem)
        }

    private val ConnectResult.Failed.problem
        get() =
            when (val r = result) {
                is OnboardResult.NetworkError -> NoteProblem.Unreachable
                is OnboardResult.MintInvalid if r.refusal == MintRefusal.KeyChanged -> NoteProblem.KeyChanged
                is OnboardResult.AwaitingFee,
                is OnboardResult.FeeRefused,
                is OnboardResult.LimitReached,
                is OnboardResult.MintInvalid,
                is OnboardResult.Ready,
                is OnboardResult.RegistrationFailed,
                OnboardResult.UsernameInvalid,
                is OnboardResult.UsernameTaken -> NoteProblem.MintInvalid
            }

    private val MutationResult.Unreachable.problem
        get() = if (keyChanged) NoteProblem.KeyChanged else NoteProblem.Unreachable
}

/**
 * Settles the receiving side of a move between mints: the note expected at one of our keys on the target. Found (by `p`) means it arrived;
 * if the linked melt failed, nothing will arrive; otherwise keep waiting.
 */
internal class MintReconciler(private val wallet: Wallet) {
    private val log = ActivityLog(wallet)

    suspend fun entry(id: String): JournalEntry? = wallet.store.journalEntry(id)

    suspend fun reconcile(entry: JournalEntry): JournalStatus {
        if (entry.status == JournalStatus.Confirmed || entry.status == JournalStatus.Rejected) return entry.status
        val output = entry.outputs.single()
        val q = ByteVector32(output.q)
        try {
            val info = Pinning.settling(wallet, output.accountId, entry.host, entry.withdrawUrl, q)
            val cert = info.certificate?.takeIf { certifies(it, entry.host, q, wallet.pinnedKey(output.accountId, entry.host)) }
            if (wallet.store.note(output.q) == null) {
                wallet.store.upsertNotes(
                    listOf(
                        Note(
                            id = output.q,
                            output.accountId,
                            entry.host,
                            kind = NoteKind.KeyPath,
                            output.purpose,
                            output.index,
                            amountMsat = info.maxWithdrawableMsat,
                            certificate = cert?.encode(),
                            state = NoteState.Outstanding,
                            updatedAtMillis = wallet.now(),
                            share = output.share,
                        )
                    )
                )
                // An invoice of this wallet that was paid (a move's mint has its own row, settled below).
                if (entry.detail == null) {
                    // A mint's request is the invoice it paid: no spend in it.
                    @OptIn(RevealsNoteSecret::class) val paid = Bolt11.decode(entry.requestUrl)?.amountMsat
                    // A withdraw link's service that paid it, as the waiting row named it.
                    val from = wallet.store.activity(activityId(entry.id))?.counterparty
                    log.record(
                        activityId(entry.id),
                        output.accountId,
                        ActivityKind.Received,
                        info.maxWithdrawableMsat,
                        entry.host,
                        feeMsat = paid?.let { it - info.maxWithdrawableMsat }?.takeIf { it > 0 },
                        counterparty = from,
                        certified = cert != null,
                        journalId = entry.id,
                    )
                }
            }
            return finish(entry, JournalStatus.Confirmed)
        } catch (e: NoteLookupError) {
            if (e.kind != RejectionKind.NoteUnknown) return JournalStatus.Unknown
        } catch (e: MintKeyChangedException) {
            return JournalStatus.Unknown
        } catch (e: IOException) {
            return JournalStatus.Unknown
        } catch (e: ProtocolViolation) {
            return JournalStatus.Unknown
        }
        val melt = entry.detail?.let { entry(it) }
        if (melt?.status == JournalStatus.Rejected) return finish(entry, JournalStatus.Rejected)
        // An invoice nobody paid: once it has expired (with a margin for a payment in flight), nothing will come.
        @OptIn(RevealsNoteSecret::class) // a mint's request is its invoice: no spend in it
        val invoice = entry.requestUrl
        if (
            entry.detail == null &&
                Bolt11.decode(invoice)?.let {
                    wallet.now() > it.expiresAtSeconds * 1000 + wallet.settings.paymentExpiredInvoiceWaitMillis
                } == true
        ) {
            return finish(entry, JournalStatus.Rejected)
        }
        if (entry.status == JournalStatus.Prepared)
            wallet.store.putJournal(entry.copy(status = JournalStatus.Unknown, updatedAtMillis = wallet.now()))
        return JournalStatus.Unknown
    }

    private suspend fun finish(entry: JournalEntry, status: JournalStatus): JournalStatus {
        wallet.store.putJournal(entry.copy(status = status, updatedAtMillis = wallet.now()))
        log.settle(entry.id, status)
        return status
    }

    companion object {
        /** History's row for the invoice of journal entry [journalId]. */
        fun activityId(journalId: String) = "invoice:$journalId"
    }
}
