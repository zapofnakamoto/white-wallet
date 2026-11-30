package whitewallet.core.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import whitewallet.core.model.Account
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.HandedOut
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Mint
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.core.model.OutputRef
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.RegisteredAddress
import whitewallet.core.model.SetupStep
import whitewallet.core.model.UnclaimedReason
import whitewallet.core.model.WalletRecord
import whitewallet.core.wallet.KeyId
import whitewallet.core.wallet.KeyProbe
import whitewallet.core.wallet.KeySet
import whitewallet.lnurlcash.RevealsNoteSecret

/**
 * A wallet's account. Its own rows (counters, scans, key checks, history, addresses) go with it; its notes, received notes and journal
 * entries must be deleted first, never by accident ([RESTRICT]).
 */
@Entity(
    tableName = "accounts",
    foreignKeys = [ForeignKey(WalletEntity::class, ["id"], ["walletId"])],
    indices = [Index("walletId", "accountIndex", unique = true)],
)
internal data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtMillis: Long,
    /** The wallet (recovery phrase) the account's keys derive from; an account from before wallets is its own, with the same id. */
    val walletId: String,
    /** Its LUD-26 account index `a` in that wallet. */
    val accountIndex: Long,
    /** Its home mint, one of its wallet's mints; null while it has none. */
    val homeHost: String?,
) {
    fun toModel() = Account(id, name, createdAtMillis, walletId, accountIndex, homeHost)

    companion object {
        fun from(a: Account) = AccountEntity(a.id, a.name, a.createdAtMillis, a.walletId, a.index, a.homeHost)
    }
}

/** A recovery phrase and the accounts below it (`accounts.walletId`); the phrase itself is in the seed store, under this id. */
@Entity(tableName = "wallets")
internal data class WalletEntity(
    @PrimaryKey val id: String,
    /** The name the user gave it; null until they do. */
    val name: String?,
    val createdAtMillis: Long,
    /** [SetupStep] name. */
    val setupStep: String?,
    val activeBeforeSetup: String?,
) {
    fun toModel() =
        WalletRecord(
            id,
            name,
            createdAtMillis,
            setupStep?.let { s -> SetupStep.entries.firstOrNull { it.name == s } },
            activeBeforeSetup,
        )

    companion object {
        fun from(w: WalletRecord) = WalletEntity(w.id, w.name, w.createdAtMillis, w.setupStep?.name, w.activeBeforeSetup)
    }
}

/** Single row holding app-wide state. */
@Entity(tableName = "app_state") internal data class AppStateEntity(@PrimaryKey val id: Int = 0, val activeAccountId: String?)

/** One row of the account switcher: an account with its outstanding balance, and whether it holds or held any note. */
internal data class AccountSummaryRow(
    val id: String,
    val name: String,
    val createdAtMillis: Long,
    /** Its wallet and index there: without them, every account would look like the first of a wallet of its own. */
    val walletId: String,
    val accountIndex: Long,
    val homeHost: String?,
    val balanceMsat: Long,
    val used: Boolean,
)

/** A foreign key to the account: rows the account owns outright go with it. */
private const val CASCADE = ForeignKey.CASCADE

/** A foreign key to the account that keeps it while it has rows here: money and operations are never deleted by a cascade. */
private const val RESTRICT = ForeignKey.RESTRICT

@Entity(
    tableName = "notes",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = RESTRICT)],
    // The second for a key set's notes in any state (spent ones too: they count for the key indexes), read from the index alone.
    indices = [Index("accountId", "state"), Index("accountId", "kind", "purpose", "host", "share", "noteIndex")],
)
internal data class NoteEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val host: String,
    val kind: String,
    val purpose: Int?,
    val noteIndex: Long?,
    val amountMsat: Long,
    val certificate: String?,
    val state: String,
    val updatedAtMillis: Long,
    val checkedAtMillis: Long? = null,
    val share: Long? = null,
    val archivedAtMillis: Long? = null,
    val handedOut: String? = null,
) {
    fun toModel() =
        Note(
            id,
            accountId,
            host,
            kind = NoteKind.valueOf(kind),
            purpose,
            index = noteIndex,
            amountMsat,
            certificate,
            state = NoteState.valueOf(state),
            updatedAtMillis,
            checkedAtMillis,
            share,
            archivedAtMillis,
            handedOut?.let(HandedOut::valueOf),
        )

    companion object {
        fun from(n: Note) =
            NoteEntity(
                n.id,
                n.accountId,
                n.host,
                n.kind.name,
                n.purpose,
                noteIndex = n.index,
                n.amountMsat,
                n.certificate,
                n.state.name,
                n.updatedAtMillis,
                n.checkedAtMillis,
                n.share,
                n.archivedAtMillis,
                n.handedOut?.name,
            )
    }
}

/** A wallet's mint, shared by its accounts: what a host is and the key the wallet pinned for it. */
@Entity(
    tableName = "mints",
    primaryKeys = ["walletId", "host"],
    foreignKeys = [ForeignKey(WalletEntity::class, ["id"], ["walletId"], onDelete = CASCADE)],
)
internal data class MintEntity(
    val walletId: String,
    val host: String,
    val withdrawUrl: String,
    val mintPubkey: String?,
    val minSendableMsat: Long,
    val maxSendableMsat: Long,
    val feeBaseMsat: Long?,
    val feePpm: Long?,
    val scanStartedAtMillis: Long?,
    val scanFinishedAtMillis: Long?,
) {
    fun toModel() =
        Mint(
            walletId,
            host,
            withdrawUrl,
            mintPubkey,
            minSendableMsat,
            maxSendableMsat,
            feeBaseMsat,
            feePpm,
            scanStartedAtMillis,
            scanFinishedAtMillis,
        )

    companion object {
        fun from(s: Mint) =
            MintEntity(
                s.walletId,
                s.host,
                s.withdrawUrl,
                s.mintPubkey,
                s.minSendableMsat,
                s.maxSendableMsat,
                s.feeBaseMsat,
                s.feePpm,
                s.scanStartedAtMillis,
                s.scanFinishedAtMillis,
            )
    }
}

/** Every Lightning address an account registered; at most one is its primary one. */
@Entity(
    tableName = "addresses",
    primaryKeys = ["accountId", "host", "username"],
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = CASCADE)],
    indices = [Index("accountId", "isPrimary", unique = true)],
)
internal data class AddressEntity(
    val accountId: String,
    val host: String,
    val username: String,
    val addedAtMillis: Long,
    /** Its LUD-26 share. */
    val share: Long,
    /** The address fee's invoice while the mint holds the name for it. */
    val feeInvoice: String? = null,
    /** 1 for the account's primary address, else null: the unique index allows one 1 per account, and any number of nulls. */
    val isPrimary: Int? = null,
) {
    fun toModel() = RegisteredAddress(username, host, addedAtMillis, share, feeInvoice)
}

/**
 * The next unused index of one of an account's LUD-26 counters ([KeyCounter]) on a mint domain: keys derive from the domain, never the
 * port, so mints sharing a hostname share these.
 */
@Entity(
    tableName = "key_counters",
    primaryKeys = ["accountId", "domain", "counter"],
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = CASCADE)],
)
internal data class KeyCounterEntity(val accountId: String, val domain: String, val counter: String, val next: Long)

/** First note index of share [share] the next scan of it at [host] starts from. */
@Entity(
    tableName = "share_scan",
    primaryKeys = ["accountId", "host", "share"],
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = CASCADE)],
)
internal data class ShareScanEntity(val accountId: String, val host: String, val share: Long, val next: Long)

/**
 * The last answer the mint gave for one derived key (public lookup by `p`, never by spend). Failed lookups are not saved. [result] is the
 * [KeyProbe] subtype; [amountMsat], [certified] and [imported] belong to `Outstanding`, [reason] to `Refused`.
 */
@Entity(
    tableName = "key_checks",
    primaryKeys = ["accountId", "host", "purpose", "share", "keyIndex"],
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = CASCADE)],
)
internal data class KeyCheckEntity(
    val accountId: String,
    val host: String,
    val purpose: Int,
    /** The share of a chain-2 key, or -1. */
    val share: Long,
    val keyIndex: Long,
    val result: String,
    val amountMsat: Long?,
    val certified: Boolean,
    val imported: Boolean,
    val reason: String?,
    val checkedAtMillis: Long,
) {
    fun id() = KeyId(accountId, host, KeySet.of(purpose, share.takeIf { it >= 0 }), keyIndex)

    fun toModel(): KeyProbe? =
        when (result) {
            UNUSED -> KeyProbe.Unused(checkedAtMillis)
            OUTSTANDING -> KeyProbe.Outstanding(amountMsat ?: 0, certified, imported, checkedAtMillis)
            SPENT -> KeyProbe.Spent(checkedAtMillis)
            REFUSED -> KeyProbe.Refused(reason, checkedAtMillis)
            else -> null
        }

    companion object {
        private const val UNUSED = "Unused"
        private const val OUTSTANDING = "Outstanding"
        private const val SPENT = "Spent"
        private const val REFUSED = "Refused"

        /** Null for a failed lookup, which is not saved. */
        fun from(id: KeyId, p: KeyProbe): KeyCheckEntity? {
            val (result, outstanding) =
                when (p) {
                    is KeyProbe.Unused -> UNUSED to null
                    is KeyProbe.Outstanding -> OUTSTANDING to p
                    is KeyProbe.Spent -> SPENT to null
                    is KeyProbe.Refused -> REFUSED to null
                    is KeyProbe.Failed -> return null
                }
            return KeyCheckEntity(
                id.accountId,
                id.host,
                id.set.purpose,
                id.set.share ?: -1,
                keyIndex = id.index,
                result,
                outstanding?.amountMsat,
                certified = outstanding?.certified ?: false,
                imported = outstanding?.imported ?: false,
                reason = (p as? KeyProbe.Refused)?.reason,
                p.checkedAtMillis,
            )
        }
    }
}

@Entity(
    tableName = "journal",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = RESTRICT)],
    // The last one ends in createdAtMillis: failed melts are read in that order, and without it SQLite passes every rejected entry by the
    // second one, whose order it is.
    indices = [Index("accountId"), Index("status", "createdAtMillis"), Index("type", "status", "renewedAtMillis", "createdAtMillis")],
)
internal data class JournalEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val type: String,
    val host: String,
    val withdrawUrl: String,
    /** Comma-separated; ids, spends and outputs never contain commas. */
    val inputIds: String,
    val inputK1s: String,
    /** `accountId:purpose:share:index:q` (share empty for none), comma-separated. */
    val outputs: String,
    val requestUrl: String,
    val status: String,
    val detail: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val verifyUrl: String?,
    val renewedAtMillis: Long? = null,
) {
    fun toModel() =
        JournalEntry(
            id,
            accountId,
            type = OperationType.valueOf(type),
            host,
            withdrawUrl,
            inputIds = inputIds.split(),
            inputK1s = inputK1s.split(),
            outputs = outputs.split().map(::output),
            requestUrl,
            status = JournalStatus.valueOf(status),
            detail,
            createdAtMillis,
            updatedAtMillis,
            verifyUrl,
            renewedAtMillis,
        )

    companion object {
        @OptIn(RevealsNoteSecret::class) // stored in the encrypted database
        fun from(e: JournalEntry) =
            JournalEntity(
                e.id,
                e.accountId,
                e.type.name,
                e.host,
                e.withdrawUrl,
                inputIds = e.inputIds.joinToString(","),
                inputK1s = e.inputK1s.joinToString(","),
                outputs =
                    e.outputs.joinToString(",") {
                        "${it.accountId}:${it.purpose}:${it.share ?: ""}:${it.index}:${it.q}"
                    },
                e.requestUrl,
                e.status.name,
                e.detail,
                e.createdAtMillis,
                e.updatedAtMillis,
                e.verifyUrl,
                e.renewedAtMillis,
            )

        private fun String.split(): List<String> = if (isEmpty()) emptyList() else split(',')

        private fun output(text: String): OutputRef {
            val (a, p, share, i, q) = text.split(':')
            return OutputRef(a, p.toInt(), i.toLong(), q, share.toLongOrNull())
        }
    }
}

/**
 * The user's own comment on a history row ([Activity.comment]): kept apart, so writing the row again never changes it; goes with its row.
 */
@Entity(
    tableName = "activity_comments",
    foreignKeys = [ForeignKey(ActivityEntity::class, ["id"], ["activityId"], onDelete = CASCADE)],
)
internal data class ActivityCommentEntity(@PrimaryKey val activityId: String, val text: String, val updatedAtMillis: Long)

/** A history row with the user's comment on it, as History is read. */
internal data class ActivityWithComment(@Embedded val activity: ActivityEntity, val comment: String?) {
    fun toModel() = activity.toModel().copy(comment = comment)
}

/** A comment and its history row's id, as an account's comments are read. */
internal data class ActivityCommentRow(val activityId: String, val text: String)

/** One row of an account's history (see [Activity]). */
@Entity(
    tableName = "activity",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = CASCADE)],
    indices = [Index("accountId", "createdAtMillis"), Index("journalId"), Index("accountId", "status")],
)
internal data class ActivityEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val kind: String,
    val amountMsat: Long,
    val feeMsat: Long?,
    val host: String,
    val counterparty: String?,
    val certified: Boolean?,
    val noteCount: Int?,
    val automatic: Boolean,
    val status: String,
    val journalId: String?,
    val createdAtMillis: Long,
) {
    fun toModel() =
        Activity(
            id,
            accountId,
            kind = ActivityKind.valueOf(kind),
            amountMsat,
            feeMsat,
            host,
            counterparty,
            certified,
            noteCount,
            automatic,
            status = ActivityStatus.valueOf(status),
            journalId,
            createdAtMillis,
        )

    companion object {
        fun from(a: Activity) =
            ActivityEntity(
                a.id,
                a.accountId,
                a.kind.name,
                a.amountMsat,
                a.feeMsat,
                a.host,
                a.counterparty,
                a.certified,
                a.noteCount,
                a.automatic,
                a.status.name,
                a.journalId,
                a.createdAtMillis,
            )
    }
}

/** A note received as a link (see [ReceivedNote]). */
@Entity(
    tableName = "received_notes",
    foreignKeys = [ForeignKey(AccountEntity::class, ["id"], ["accountId"], onDelete = RESTRICT)],
    // Claimed ones are kept for good: an account's received notes are read by state, past those.
    indices = [Index("accountId", "state"), Index("state")],
)
internal data class ReceivedNoteEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val host: String,
    val withdrawUrl: String,
    val k1: String?,
    val certificate: String?,
    val declaredMsat: Long?,
    val amountMsat: Long?,
    val lockedUntilMillis: Long?,
    val lockedForSeconds: Long?,
    val state: String,
    val journalId: String?,
    val receivedAtMillis: Long,
    val updatedAtMillis: Long,
    // Named before it also counted other failures than refusals.
    @ColumnInfo(name = "refusedSinceMillis") val failingSinceMillis: Long?,
    val unclaimedReason: String?,
) {
    fun toModel() =
        ReceivedNote(
            id,
            accountId,
            host,
            withdrawUrl,
            k1,
            certificate,
            declaredMsat,
            amountMsat,
            lockedUntilMillis,
            lockedForSeconds,
            state = ReceivedState.valueOf(state),
            journalId,
            receivedAtMillis,
            updatedAtMillis,
            failingSinceMillis,
            unclaimedReason?.let(UnclaimedReason::valueOf),
        )

    companion object {
        @OptIn(RevealsNoteSecret::class) // stored in the encrypted database: the seed can't derive it again
        fun from(n: ReceivedNote) =
            ReceivedNoteEntity(
                n.id,
                n.accountId,
                n.host,
                n.withdrawUrl,
                n.k1,
                n.certificate,
                n.declaredMsat,
                n.amountMsat,
                n.lockedUntilMillis,
                n.lockedForSeconds,
                n.state.name,
                n.journalId,
                n.receivedAtMillis,
                n.updatedAtMillis,
                n.failingSinceMillis,
                n.unclaimedReason?.name,
            )
    }
}
