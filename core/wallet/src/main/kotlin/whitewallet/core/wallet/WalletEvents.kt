package whitewallet.core.wallet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import whitewallet.brand.ProblemKind
import whitewallet.brand.WalletEvent
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus

/**
 * The [WalletEvent]s brands react to, read from what the wallet records anyway (the active account's history and last run of its note
 * policies, its accounts and its backup), so no money path has to report them. What is already there when collecting starts, or when the
 * user switches accounts, is no event.
 *
 * Of the history only what may still be news is read ([WalletStore.recentAndOpenActivities]): rows recorded since then, and rows whose
 * status can still change. A row that leaves that set (it settled) is looked up by its id once, for its final status.
 */
class WalletEvents(private val wallet: Wallet, private val clock: () -> Long = System::currentTimeMillis) {
    @OptIn(ExperimentalCoroutinesApi::class)
    val events: Flow<WalletEvent> = flow {
        var previous: Snapshot? = null
        // An account's history loads after the switch to it: only rows recorded since then are new. Its backup comes with it, so a switch
        // to a wallet already backed up is never taken for a backup of the one before.
        val history =
            wallet.activeAccount
                .map { it?.account?.id }
                .distinctUntilChanged()
                .flatMapLatest { id ->
                    val since = clock()
                    if (id == null) flowOf(History(null, since, emptyList(), backedUp = false))
                    else
                        combine(wallet.store.recentAndOpenActivities(id, since), wallet.backupVerifiedOf(id)) { rows, backedUp ->
                            History(id, since, rows, backedUp)
                        }
                }
        combine(history, wallet.accounts, wallet.lastPolicyRun) { h, accounts, run ->
                Snapshot(
                    h.accountId,
                    h.since,
                    h.rows.filter { it.accountId == h.accountId }.associateBy { it.id },
                    accounts.size,
                    h.backedUp,
                    run,
                )
            }
            .collect { now ->
                previous?.let { before -> changes(before, withSettled(before, now)).forEach { emit(it) } }
                previous = now
            }
    }

    /** [now], with the rows of [before] that settled since (no longer recent or open), as they are now: their change is news. */
    private suspend fun withSettled(before: Snapshot, now: Snapshot): Snapshot {
        if (before.accountId != now.accountId) return now
        val settled =
            (before.activity.keys - now.activity.keys).mapNotNull { wallet.store.activity(it) }.filter { it.accountId == now.accountId }
        return if (settled.isEmpty()) now else now.copy(activity = now.activity + settled.associateBy { it.id })
    }

    private class History(val accountId: String?, val since: Long, val rows: List<Activity>, val backedUp: Boolean)

    internal data class Snapshot(
        val accountId: String?,
        val since: Long,
        val activity: Map<String, Activity>,
        val accounts: Int,
        val backedUp: Boolean,
        val policyRun: PolicyRun? = null,
    )

    internal companion object {
        fun changes(before: Snapshot, now: Snapshot): List<WalletEvent> = buildList {
            if (now.accounts > before.accounts) add(WalletEvent.AccountCreated)
            // Another account's history is no news.
            if (now.accountId != before.accountId) return@buildList
            if (now.backedUp && !before.backedUp) add(WalletEvent.BackupDone)
            now.activity.values.forEach { row ->
                val old = before.activity[row.id]
                if (old != null || row.createdAtMillis >= now.since) event(old, row)?.let(::add)
            }
            // What the wallet did to the notes by itself, once per run of the note policies however many rows it wrote.
            now.policyRun
                ?.takeIf { it != before.policyRun && it.maintained }
                ?.let { run ->
                    add(
                        WalletEvent.NoteMaintenance(
                            run.merged,
                            run.split,
                            run.rotated,
                            run.collected.filterNot { it.pending }.sumOf { it.arrivedMsat },
                            run.notesReplaced,
                            run.notesMade,
                            run.balanceChangeMsat,
                        )
                    )
                }
        }

        /** What changing [old] (null: a new row) to [new] means to the user, if anything. */
        fun event(old: Activity?, new: Activity): WalletEvent? {
            if (old?.status == new.status) return null
            return when (new.kind) {
                ActivityKind.Received,
                ActivityKind.Claimed -> WalletEvent.PaymentReceived(new.amountMsat).takeIf { new.status == ActivityStatus.Done }
                ActivityKind.Sent ->
                    when (new.status) {
                        ActivityStatus.Done -> WalletEvent.PaymentSent(new.amountMsat)
                        ActivityStatus.Failed -> WalletEvent.Problem(ProblemKind.Other)
                        ActivityStatus.Pending,
                        ActivityStatus.Cancelled,
                        ActivityStatus.Unverified -> null
                    }
                // A note handed out has left the wallet's hands once it is shared, whether claimed yet or not.
                ActivityKind.SentNote ->
                    when {
                        old == null -> WalletEvent.PaymentSent(new.amountMsat)
                        new.status == ActivityStatus.Done -> WalletEvent.NoteSpent(new.amountMsat)
                        new.status == ActivityStatus.Cancelled -> WalletEvent.NoteTakenBack(new.amountMsat)
                        else -> null
                    }
                // Note maintenance is told once per run of the note policies (see changes); what the user does to
                // their notes they see on screen.
                ActivityKind.MovedIn,
                ActivityKind.MovedOut,
                ActivityKind.MovedMint,
                ActivityKind.Split,
                ActivityKind.Combined,
                ActivityKind.Rotated -> null
            }
        }
    }
}
