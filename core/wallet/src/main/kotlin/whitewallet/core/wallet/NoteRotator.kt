package whitewallet.core.wallet

import kotlinx.coroutines.flow.first
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState

sealed interface RotateResult {
    /** The note now lives at wallet key (purpose 0) [toIndex]. */
    data class Rotated(val fromIndex: Long, val toIndex: Long, val amountMsat: Long, val certified: Boolean) : RotateResult

    /**
     * Nothing changed. [noAnswer] is true when the mint could not be reached at all, or its signing key doesn't match the pinned one
     * ([keyChanged]).
     */
    data class Failed(val reason: String?, val noAnswer: Boolean, val keyChanged: Boolean = false) : RotateResult

    /** Sent, outcome unknown; reconciliation settles it on the next refresh. */
    data object Pending : RotateResult

    /** There is no outstanding note of this account at that key. Nothing was sent. */
    data class NotRotatable(val reason: String) : RotateResult
}

data class RotateAllResult(val rotated: Int, val failed: Int, val pending: Int, val totalMsat: Long, val stoppedEarly: String?)

/**
 * Rotates the wallet's own notes onto fresh wallet keys (LUD-26 purpose 0), renewing them under a new spend. A rotate is free, so the
 * balance does not change.
 */
internal class NoteRotator(private val wallet: Wallet) {
    private val mutator = NoteMutator(wallet)
    private val log = ActivityLog(wallet)

    /** [automatic]: done by a note policy rather than by the user (recorded in the history as such). */
    suspend fun rotate(accountId: String, host: String, set: KeySet, index: Long, automatic: Boolean = false): RotateResult {
        val note = outstandingNote(accountId, host, set, index) ?: return RotateResult.NotRotatable("no outstanding note at #$index")
        return rotate(accountId, note, automatic)
    }

    /** Every outstanding note on [host] in one of [sets], one at a time. Stops if the mint stops answering. */
    suspend fun rotateAll(
        accountId: String,
        host: String,
        sets: (KeySet) -> Boolean,
        automatic: Boolean = false,
    ): RotateAllResult {
        val notes =
            wallet.store
                .notes(accountId, setOf(NoteState.Outstanding))
                .first()
                .filter { it.host == host && it.isRotatable() && sets(KeySet.of(it)) }
                .sortedBy { it.index }
        var rotated = 0
        var failed = 0
        var pending = 0
        var total = 0L
        for (note in notes) {
            when (val r = rotate(accountId, note, automatic)) {
                is RotateResult.Rotated -> {
                    rotated++
                    total += r.amountMsat
                }
                is RotateResult.Failed -> {
                    failed++
                    if (r.noAnswer)
                        return RotateAllResult(rotated, failed, pending, totalMsat = total, stoppedEarly = r.reason ?: "no answer")
                }
                RotateResult.Pending -> pending++
                is RotateResult.NotRotatable -> Unit
            }
        }
        return RotateAllResult(rotated, failed, pending, totalMsat = total, stoppedEarly = null)
    }

    /**
     * Renews every note of the accounts [accountIds] whose own payment failed: its spend went to the mint with that payment, so it moves on
     * to a fresh key once it is back ([NoteState.Outstanding]). Done on each refresh until it lands; a mint that doesn't answer is left for
     * the next one, and one that refuses waits [WalletSettings.noteRenewalWaitAfterRefusalMillis] for that account. A melt that never sent
     * its spend renews its note too: a rotate is free. A failed melt is read until none of its notes can come back to be renewed.
     */
    suspend fun renewAfterFailedPayments(accountIds: Set<String>) {
        val failed = wallet.store.failedMelts(accountIds)
        if (failed.isEmpty()) return
        val inputs = failed.flatMapTo(HashSet()) { it.inputIds }
        val now = wallet.now()
        val returned = accountIds.flatMap { id ->
            val waits = wallet.renewalWaits(id)
            wallet.store.notes(id, setOf(NoteState.Outstanding)).first().filter {
                it.id in inputs && it.isRotatable() && (waits[it.host] ?: 0) <= now
            }
        }
        for ((host, notes) in returned.groupBy { it.host }) {
            val refused = mutableSetOf<String>()
            for (note in notes) {
                if (note.accountId in refused) continue
                val result = rotate(note.accountId, note, automatic = true)
                if (result !is RotateResult.Failed) continue
                if (result.noAnswer) break
                refused += note.accountId
                wallet.waitToRenew(note.accountId, host, wallet.now() + wallet.settings.noteRenewalWaitAfterRefusalMillis)
            }
        }
        // Done with once every note is spent (renewed, or paid later) or gone from the wallet. Not before: a renewal waiting for an
        // answer leaves its note ambiguous, and one that fails brings it back outstanding; an unknown note can come back too. A scan
        // that finds a spent or gone note again opens its melt again (KeyProber, WalletStore.reopenFailedMelts).
        for (entry in failed) {
            if (entry.inputIds.all { id -> wallet.store.note(id)?.state.let { it == null || it == NoteState.Spent } })
                wallet.store.setRenewed(entry.id, wallet.now())
        }
    }

    private suspend fun rotate(accountId: String, note: Note, automatic: Boolean): RotateResult {
        val result =
            mutator.rotate(
                fromId = accountId,
                note.host,
                inputs = listOf(note),
                outputs = listOf(OutputSpec(accountId, KeySet.Wallet)),
            )
        return when (result) {
            is MutationResult.Done -> {
                val out = result.outputs.single()
                val now = wallet.now()
                // Keep the developer key page current without a rescan.
                wallet.recordProbe(KeySet.of(note).key(accountId, note.host, note.indexInSet), KeyProbe.Spent(now))
                wallet.recordProbe(
                    KeySet.of(out).key(accountId, note.host, out.indexInSet),
                    KeyProbe.Outstanding(out.amountMsat, out.certificate != null, imported = false, now),
                )
                log.record(
                    id = "op:${result.journalId}",
                    accountId,
                    kind = ActivityKind.Rotated,
                    amountMsat = out.amountMsat.takeIf { it > 0 } ?: note.amountMsat,
                    note.host,
                    automatic = automatic,
                    journalId = result.journalId,
                )
                RotateResult.Rotated(note.indexInSet, out.indexInSet, out.amountMsat, out.certificate != null)
            }
            is MutationResult.Refused -> RotateResult.Failed(result.reason ?: result.kind.name, noAnswer = false)
            is MutationResult.Unreachable -> RotateResult.Failed(result.reason, noAnswer = true, keyChanged = result.keyChanged)
            is MutationResult.Pending -> {
                log.record(
                    id = "op:${result.journalId}",
                    accountId,
                    kind = ActivityKind.Rotated,
                    note.amountMsat,
                    note.host,
                    status = ActivityStatus.Pending,
                    automatic = automatic,
                    journalId = result.journalId,
                )
                RotateResult.Pending
            }
        }
    }

    private suspend fun outstandingNote(accountId: String, host: String, set: KeySet, index: Long): Note? {
        val q = wallet.keysIfSeeded(accountId, host)?.pubkey(set, index) ?: return null
        return wallet.store.note(q.toHex())?.takeIf { it.accountId == accountId && it.isRotatable() }
    }

    private fun Note.isRotatable() = state == NoteState.Outstanding && kind == NoteKind.KeyPath && purpose != null && index != null
}
