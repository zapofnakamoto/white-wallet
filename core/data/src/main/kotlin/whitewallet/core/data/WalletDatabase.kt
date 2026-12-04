package whitewallet.core.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
internal interface WalletDao {
    @Query(
        """
        SELECT a.id, a.name, a.createdAtMillis, a.walletId, a.accountIndex, a.homeHost,
               COALESCE((SELECT SUM(n.amountMsat) FROM notes n WHERE n.accountId = a.id AND n.state = 'Outstanding'), 0) AS balanceMsat,
               EXISTS (SELECT 1 FROM notes n WHERE n.accountId = a.id) AS used
        FROM accounts a
        ORDER BY a.createdAtMillis
        """
    )
    fun accountSummaries(): Flow<List<AccountSummaryRow>>

    @Query("SELECT * FROM accounts WHERE id = :id") suspend fun account(id: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE walletId = :walletId ORDER BY createdAtMillis, accountIndex")
    suspend fun accountsOf(walletId: String): List<AccountEntity>

    // Not @Upsert: it turns any unique conflict into an update by id, which would drop an account taking a used (wallet, index) unnoticed.
    @Insert suspend fun insertAccount(account: AccountEntity)

    @Update suspend fun updateAccount(account: AccountEntity): Int

    @Query("SELECT * FROM wallets WHERE id = :id") suspend fun wallet(id: String): WalletEntity?

    @Query("SELECT * FROM wallets ORDER BY createdAtMillis") fun wallets(): Flow<List<WalletEntity>>

    @Query("SELECT * FROM accounts ORDER BY walletId, accountIndex") suspend fun accountsByIndex(): List<AccountEntity>

    @Upsert suspend fun saveWallet(wallet: WalletEntity)

    @Query("DELETE FROM wallets WHERE id = :id AND NOT EXISTS (SELECT 1 FROM accounts WHERE walletId = :id)")
    suspend fun deleteWalletIfEmpty(id: String)

    @Query("SELECT activeAccountId FROM app_state WHERE id = 0") fun activeAccountId(): Flow<String?>

    @Query("SELECT activeAccountId FROM app_state WHERE id = 0") suspend fun currentAccountId(): String?

    @Upsert suspend fun saveAppState(state: AppStateEntity)

    @Query("DELETE FROM accounts WHERE id = :id") suspend fun deleteAccountRow(id: String)

    @Query("DELETE FROM notes WHERE accountId = :id") suspend fun deleteNotes(id: String)

    @Query("SELECT * FROM addresses WHERE accountId = :accountId ORDER BY addedAtMillis")
    fun addresses(accountId: String): Flow<List<AddressEntity>>

    @Upsert suspend fun saveAddress(address: AddressEntity)

    @Query("DELETE FROM addresses WHERE accountId = :accountId AND host = :host AND username = :username")
    suspend fun deleteAddress(accountId: String, host: String, username: String)

    // Both by a prefix of the primary key: the checks grow with every key used, an account's on all mints and chains.
    @Query("SELECT * FROM key_checks WHERE accountId = :accountId AND host = :host")
    fun keyChecks(accountId: String, host: String): Flow<List<KeyCheckEntity>>

    @Query("SELECT * FROM key_checks WHERE accountId = :accountId AND host = :host AND purpose = :purpose AND share = :share")
    suspend fun keyChecks(accountId: String, host: String, purpose: Int, share: Long): List<KeyCheckEntity>

    @Upsert suspend fun putKeyCheck(check: KeyCheckEntity)

    @Query("DELETE FROM journal WHERE accountId = :id") suspend fun deleteJournal(id: String)

    @Query("SELECT * FROM notes WHERE accountId = :accountId AND state IN (:states) ORDER BY updatedAtMillis DESC")
    fun notes(accountId: String, states: List<String>): Flow<List<NoteEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM notes WHERE accountId = :accountId)") suspend fun hasNotes(accountId: String): Boolean

    @Query("SELECT DISTINCT host FROM notes WHERE accountId = :accountId") suspend fun noteHosts(accountId: String): List<String>

    @Query("SELECT DISTINCT host FROM notes WHERE accountId = :accountId AND kind = 'KeyPath' AND purpose = :purpose")
    suspend fun noteHosts(accountId: String, purpose: Int): List<String>

    // IS, not =: the wallet and change chains have no share, and NULL = NULL is never true.
    @Query(
        "SELECT MAX(noteIndex) FROM notes WHERE accountId = :accountId AND host = :host AND kind = 'KeyPath' AND purpose = :purpose " +
            "AND share IS :share"
    )
    suspend fun highestNoteIndex(accountId: String, host: String, purpose: Int, share: Long?): Long?

    @Query("SELECT * FROM notes WHERE id = :id") suspend fun note(id: String): NoteEntity?

    @Query("SELECT * FROM notes WHERE id IN (:ids)") suspend fun notes(ids: List<String>): List<NoteEntity>

    @Upsert suspend fun upsertNotes(notes: List<NoteEntity>)

    @Query("DELETE FROM notes WHERE id = :id") suspend fun deleteNote(id: String)

    @Query("SELECT * FROM addresses WHERE accountId = :accountId AND isPrimary = 1")
    fun primaryAddress(accountId: String): Flow<AddressEntity?>

    @Query("SELECT * FROM addresses WHERE accountId = :accountId AND isPrimary = 1")
    suspend fun currentPrimaryAddress(accountId: String): AddressEntity?

    @Query("SELECT * FROM addresses WHERE accountId = :accountId AND host = :host AND username = :username")
    suspend fun address(accountId: String, host: String, username: String): AddressEntity?

    @Query("UPDATE addresses SET isPrimary = NULL WHERE accountId = :accountId") suspend fun clearPrimary(accountId: String)

    @Query("UPDATE addresses SET isPrimary = 1 WHERE accountId = :accountId AND host = :host AND username = :username")
    suspend fun markPrimary(accountId: String, host: String, username: String): Int

    @Query("SELECT * FROM mints WHERE walletId = :walletId AND host = :host") suspend fun mint(walletId: String, host: String): MintEntity?

    @Query("SELECT * FROM mints WHERE walletId = :walletId ORDER BY host") fun mints(walletId: String): Flow<List<MintEntity>>

    @Upsert suspend fun saveMint(mint: MintEntity)

    @Query("DELETE FROM mints WHERE walletId = :walletId AND host = :host") suspend fun removeMint(walletId: String, host: String)

    @Query("DELETE FROM mints WHERE walletId = :walletId") suspend fun removeMints(walletId: String)

    @Query("SELECT next FROM key_counters WHERE accountId = :accountId AND domain = :domain AND counter = :counter")
    suspend fun keyCounter(accountId: String, domain: String, counter: String): Long?

    @Query("SELECT * FROM key_counters WHERE accountId = :accountId AND domain = :domain")
    fun keyCountersFlow(accountId: String, domain: String): Flow<List<KeyCounterEntity>>

    @Upsert suspend fun saveKeyCounter(counter: KeyCounterEntity)

    @Query("SELECT next FROM share_scan WHERE accountId = :accountId AND host = :host AND share = :share")
    suspend fun shareScanFrom(accountId: String, host: String, share: Long): Long?

    @Upsert suspend fun saveShareScan(scan: ShareScanEntity)

    @Query("SELECT * FROM share_scan WHERE accountId = :accountId AND host = :host")
    fun shareScansFlow(accountId: String, host: String): Flow<List<ShareScanEntity>>

    @Upsert suspend fun putJournal(entry: JournalEntity)

    @Query("SELECT * FROM journal WHERE status IN (:statuses) ORDER BY createdAtMillis")
    suspend fun journal(statuses: List<String>): List<JournalEntity>

    @Query("SELECT * FROM journal WHERE id = :id") suspend fun journalEntry(id: String): JournalEntity?

    @Query(
        "SELECT * FROM journal WHERE type = 'Melt' AND status = 'Rejected' AND renewedAtMillis IS NULL AND accountId IN (:accountIds) " +
            "ORDER BY createdAtMillis"
    )
    suspend fun failedMelts(accountIds: List<String>): List<JournalEntity>

    @Query("UPDATE journal SET renewedAtMillis = :atMillis WHERE id = :id") suspend fun setRenewed(id: String, atMillis: Long)

    // Rare (a scan finding a note again), so a pass over the done melts is fine; inputIds is comma-separated.
    @Query(
        "UPDATE journal SET renewedAtMillis = NULL WHERE type = 'Melt' AND status = 'Rejected' AND renewedAtMillis IS NOT NULL " +
            "AND (',' || inputIds || ',') LIKE ('%,' || :noteId || ',%')"
    )
    suspend fun reopenFailedMelts(noteId: String)

    // Newest first; rowid orders rows written in the same millisecond (@Upsert keeps a row's rowid). Each row with its comment, in one
    // read.
    @Query(
        "SELECT a.*, c.text AS comment FROM activity a LEFT JOIN activity_comments c ON c.activityId = a.id " +
            "WHERE a.accountId = :accountId ORDER BY a.createdAtMillis DESC, a.rowid DESC"
    )
    fun activities(accountId: String): Flow<List<ActivityWithComment>>

    // Two indexed reads, joined: an OR across the two columns would pass every row of the account.
    @Query(
        "SELECT * FROM activity WHERE accountId = :accountId AND createdAtMillis >= :sinceMillis " +
            "UNION SELECT * FROM activity WHERE accountId = :accountId AND status IN ('Pending', 'Unverified')"
    )
    fun recentAndOpenActivities(accountId: String, sinceMillis: Long): Flow<List<ActivityEntity>>

    @Query("SELECT * FROM activity WHERE accountId = :accountId AND status = :status")
    suspend fun activities(accountId: String, status: String): List<ActivityEntity>

    @Query("SELECT * FROM activity WHERE id = :id") suspend fun activity(id: String): ActivityEntity?

    @Upsert suspend fun putActivity(activity: ActivityEntity)

    @Query("UPDATE activity SET status = :status WHERE journalId = :journalId AND status = 'Pending'")
    suspend fun settleActivities(journalId: String, status: String)

    @Query("SELECT c.activityId, c.text FROM activity a JOIN activity_comments c ON c.activityId = a.id WHERE a.accountId = :accountId")
    fun activityComments(accountId: String): Flow<List<ActivityCommentRow>>

    @Query("SELECT text FROM activity_comments WHERE activityId = :id") suspend fun activityComment(id: String): String?

    // Only for a row that exists: the foreign key would refuse one that doesn't.
    @Query(
        "INSERT OR REPLACE INTO activity_comments (activityId, text, updatedAtMillis) " +
            "SELECT :id, :text, :atMillis WHERE EXISTS (SELECT 1 FROM activity WHERE id = :id)"
    )
    suspend fun putActivityComment(id: String, text: String, atMillis: Long)

    @Query("DELETE FROM activity_comments WHERE activityId = :id") suspend fun deleteActivityComment(id: String)

    @Query("SELECT * FROM received_notes WHERE accountId = :accountId AND state IN (:states) ORDER BY receivedAtMillis DESC")
    fun receivedNotes(accountId: String, states: List<String>): Flow<List<ReceivedNoteEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM received_notes WHERE accountId = :accountId)")
    suspend fun hasReceivedNotes(accountId: String): Boolean

    @Query("SELECT * FROM received_notes WHERE id = :id") suspend fun receivedNote(id: String): ReceivedNoteEntity?

    @Query("SELECT * FROM received_notes WHERE state IN (:states) ORDER BY receivedAtMillis")
    suspend fun receivedNotes(states: List<String>): List<ReceivedNoteEntity>

    @Upsert suspend fun putReceivedNote(note: ReceivedNoteEntity)

    @Query("DELETE FROM received_notes WHERE id = :id") suspend fun deleteReceivedNote(id: String)

    @Query("DELETE FROM received_notes WHERE accountId = :id") suspend fun deleteReceivedNotes(id: String)
}

@Database(
    entities =
        [
            AccountEntity::class,
            WalletEntity::class,
            AppStateEntity::class,
            NoteEntity::class,
            MintEntity::class,
            JournalEntity::class,
            KeyCheckEntity::class,
            AddressEntity::class,
            ActivityEntity::class,
            ActivityCommentEntity::class,
            ReceivedNoteEntity::class,
            KeyCounterEntity::class,
            ShareScanEntity::class,
        ],
    version = 13,
    exportSchema = true,
)
internal abstract class WalletDatabase : RoomDatabase() {
    abstract fun dao(): WalletDao

    companion object {
        /** Every schema change from v0.3.0 (version 2) on; installed wallets keep their data. Schemas: core/data/schemas. */
        val MIGRATIONS =
            arrayOf(
                Migration2To3,
                Migration3To4,
                Migration4To5,
                Migration5To6,
                Migration6To7,
                Migration7To8,
                Migration8To9,
                Migration9To10,
                Migration10To11,
                Migration11To12,
                Migration12To13,
            )
    }
}

/** A service is a mint: the table, the history kind of a move between mints and the id of its history row. */
internal object Migration2To3 : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE services RENAME TO mints")
        db.execSQL("UPDATE activity SET kind = 'MovedMint' WHERE kind = 'MovedService'")
        db.execSQL("UPDATE activity SET id = 'mint:' || substr(id, 9) WHERE id LIKE 'service:%'")
    }
}

/** Notes received as links are kept until claimed (see ReceivedNote); a note remembers when its mint last answered for it. */
internal object Migration3To4 : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE notes ADD COLUMN `checkedAtMillis` INTEGER")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `received_notes` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `host` TEXT NOT NULL, " +
                "`withdrawUrl` TEXT NOT NULL, `k1` TEXT, `certificate` TEXT, `declaredMsat` INTEGER, `amountMsat` INTEGER, " +
                "`lockedUntilMillis` INTEGER, `lockedForSeconds` INTEGER, `state` TEXT NOT NULL, `journalId` TEXT, " +
                "`receivedAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `refusedSinceMillis` INTEGER, PRIMARY KEY(`id`))"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_received_notes_accountId` ON `received_notes` (`accountId`)")
    }
}

/**
 * LUD-26 at luds 92e430f: wallets hold accounts (each account so far becomes its own wallet, with its id, at account index 0); notes, key
 * checks and journal outputs say which key scheme they use (everything so far is legacy 2f17578); new counters per mint domain and share
 * scans; an address says which share it is on (none so far: they are on the legacy branch `cx1`).
 */
internal object Migration4To5 : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `wallets` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL("INSERT INTO wallets (id, name, createdAtMillis) SELECT id, name, createdAtMillis FROM accounts")
        db.execSQL("ALTER TABLE accounts ADD COLUMN `walletId` TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE accounts ADD COLUMN `accountIndex` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE accounts SET walletId = id")

        db.execSQL("ALTER TABLE notes ADD COLUMN `scheme` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE notes ADD COLUMN `share` INTEGER")
        db.execSQL("ALTER TABLE addresses ADD COLUMN `share` INTEGER")
        db.execSQL("ALTER TABLE addresses ADD COLUMN `feeInvoice` TEXT")

        // The primary key gains the scheme and share: a new table, the old rows as legacy keys.
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `key_checks_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `scheme` INTEGER NOT NULL, " +
                "`purpose` INTEGER NOT NULL, `share` INTEGER NOT NULL, `keyIndex` INTEGER NOT NULL, `result` TEXT NOT NULL, " +
                "`amountMsat` INTEGER, `certified` INTEGER NOT NULL, `imported` INTEGER NOT NULL, `reason` TEXT, " +
                "`checkedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `scheme`, `purpose`, `share`, `keyIndex`))"
        )
        db.execSQL(
            "INSERT INTO key_checks_new SELECT accountId, host, 0, purpose, -1, keyIndex, result, amountMsat, certified, imported, " +
                "reason, checkedAtMillis FROM key_checks"
        )
        db.execSQL("DROP TABLE key_checks")
        db.execSQL("ALTER TABLE key_checks_new RENAME TO key_checks")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `key_counters` (`accountId` TEXT NOT NULL, `domain` TEXT NOT NULL, `counter` TEXT NOT NULL, " +
                "`next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `domain`, `counter`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `share_scan` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `share` INTEGER NOT NULL, " +
                "`next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `share`))"
        )
        // Journal outputs of four fields are read as legacy keys; nothing to rewrite.
    }
}

/**
 * Each wallet has its own mints, with the key it pinned: every mint so far becomes each wallet's, as all of them shared it. An account may
 * have no home mint (its wallet has none yet); every account so far keeps its own.
 */
internal object Migration5To6 : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `accounts_new` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, " +
                "`host` TEXT, `walletId` TEXT NOT NULL DEFAULT '', `accountIndex` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
        )
        db.execSQL("INSERT INTO accounts_new SELECT id, name, createdAtMillis, host, walletId, accountIndex FROM accounts")
        db.execSQL("DROP TABLE accounts")
        db.execSQL("ALTER TABLE accounts_new RENAME TO accounts")

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `mints_new` (`walletId` TEXT NOT NULL, `host` TEXT NOT NULL, `withdrawUrl` TEXT NOT NULL, " +
                "`mintPubkey` TEXT, `minSendableMsat` INTEGER NOT NULL, `maxSendableMsat` INTEGER NOT NULL, `feeBaseMsat` INTEGER, " +
                "`feePpm` INTEGER, PRIMARY KEY(`walletId`, `host`))"
        )
        db.execSQL(
            "INSERT INTO mints_new SELECT wallets.id, host, withdrawUrl, mintPubkey, minSendableMsat, maxSendableMsat, feeBaseMsat, " +
                "feePpm FROM mints, wallets"
        )
        db.execSQL("DROP TABLE mints")
        db.execSQL("ALTER TABLE mints_new RENAME TO mints")
    }
}

/**
 * The wallet model, cleaned up: an account's home mint stays its own (`host` is `homeHost` now); an account's primary address is a flag on
 * its address (`profile` goes); a wallet has a name of its own, none so far, and its setup step is kept; every table points at its wallet
 * or account with a foreign key, and one (wallet, index) is one account.
 *
 * Nothing that holds money is dropped. Duplicate accounts at one (wallet, index) (an old scan bug) are merged into the oldest: the others'
 * rows move to it, counters keep the highest index (no key is used twice), scans the lowest (a scan goes back rather than skip), and it
 * takes another's home if it had none. Notes, received notes and journal entries of an account that doesn't exist move to `orphan_*`
 * tables; rows derived from the seed (counters, scans, key checks), history, addresses and mints of a missing account or wallet go.
 */
internal object Migration6To7 : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Every account's wallet exists.
        db.execSQL(
            "INSERT OR IGNORE INTO wallets (id, name, createdAtMillis) SELECT walletId, name, MIN(createdAtMillis) FROM accounts GROUP BY walletId"
        )
        mergeDuplicates(db)
        keepOrphans(db)

        for (table in TABLES) {
            db.execSQL(table.createSql)
            val columns = table.columns.joinToString(", ") { "`$it`" }
            when (table.name) {
                // A wallet's name was its first account's and never shown: it has none until the user gives it one.
                "wallets" -> db.execSQL("INSERT INTO wallets_new (id, createdAtMillis) SELECT id, createdAtMillis FROM wallets")
                "accounts" ->
                    db.execSQL(
                        "INSERT INTO accounts_new (id, name, createdAtMillis, walletId, accountIndex, homeHost) " +
                            "SELECT id, name, createdAtMillis, walletId, accountIndex, host FROM accounts"
                    )
                "addresses" -> {
                    db.execSQL(
                        "INSERT INTO addresses_new (accountId, host, username, addedAtMillis, share, feeInvoice) " +
                            "SELECT accountId, host, username, addedAtMillis, share, feeInvoice FROM addresses"
                    )
                    // The primary address was its own row; it was always among the addresses, but keep it even if it wasn't.
                    db.execSQL(
                        "INSERT OR IGNORE INTO addresses_new (accountId, host, username, addedAtMillis) " +
                            "SELECT accountId, host, username, CAST(strftime('%s', 'now') AS INTEGER) * 1000 FROM profile"
                    )
                    db.execSQL(
                        "UPDATE addresses_new SET isPrimary = 1 WHERE EXISTS (SELECT 1 FROM profile p WHERE p.accountId = " +
                            "addresses_new.accountId AND p.host = addresses_new.host AND p.username = addresses_new.username)"
                    )
                    db.execSQL("DROP TABLE profile")
                }
                // Only an account's home was ever looked through for the wallet's keys (it was set up or restored there, time unknown):
                // adding a mint later didn't scan it, so every other mint counts as never scanned and the app offers to.
                "mints" ->
                    db.execSQL(
                        "INSERT INTO mints_new ($columns, scanStartedAtMillis, scanFinishedAtMillis) SELECT $columns, home, home FROM " +
                            "(SELECT *, CASE WHEN EXISTS (SELECT 1 FROM accounts a WHERE a.walletId = mints.walletId AND " +
                            "a.homeHost = mints.host) THEN 0 END AS home FROM mints)"
                    )
                else -> db.execSQL("INSERT INTO ${table.name}_new ($columns) SELECT $columns FROM ${table.name}")
            }
            db.execSQL("DROP TABLE ${table.name}")
            db.execSQL("ALTER TABLE ${table.name}_new RENAME TO ${table.name}")
            table.indices.forEach(db::execSQL)
        }

        db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) { "a row points at a wallet or account that doesn't exist" } }
    }

    /** One account per (wallet, index): the oldest stays, the others' rows move to it. */
    private fun mergeDuplicates(db: SupportSQLiteDatabase) {
        val duplicates = mutableListOf<Pair<String, String>>()
        db.query(
                "SELECT a.id, (SELECT b.id FROM accounts b WHERE b.walletId = a.walletId AND b.accountIndex = a.accountIndex " +
                    "ORDER BY b.createdAtMillis, b.id LIMIT 1) FROM accounts a"
            )
            .use { c ->
                while (c.moveToNext()) if (c.getString(0) != c.getString(1)) duplicates += c.getString(0) to c.getString(1)
            }
        for ((dup, keep) in duplicates) {
            val ids = arrayOf<Any>(keep, dup)
            for (table in listOf("notes", "received_notes", "journal", "activity")) {
                db.execSQL("UPDATE $table SET accountId = ? WHERE accountId = ?", ids)
            }
            // Journal outputs name their account first in each comma-separated field.
            db.execSQL(
                "UPDATE journal SET outputs = substr(replace(',' || outputs, ?, ?), 2)",
                arrayOf<Any>(",$dup:", ",$keep:"),
            )
            mergeRows(db, "counters", listOf("host", "purpose"), "MAX", keep, dup)
            mergeRows(db, "key_counters", listOf("domain", "counter"), "MAX", keep, dup)
            mergeRows(db, "address_scan", listOf("host"), "MIN", keep, dup)
            mergeRows(db, "share_scan", listOf("host", "share"), "MIN", keep, dup)
            db.execSQL(
                "INSERT OR IGNORE INTO addresses SELECT ?, host, username, addedAtMillis, share, feeInvoice FROM addresses WHERE accountId = ?",
                ids,
            )
            db.execSQL("INSERT OR IGNORE INTO profile SELECT ?, username, host FROM profile WHERE accountId = ?", ids)
            db.execSQL("UPDATE app_state SET activeAccountId = ? WHERE activeAccountId = ?", ids)
            db.execSQL(
                "UPDATE accounts SET host = COALESCE(host, (SELECT d.host FROM accounts d WHERE d.id = ?)) WHERE id = ?",
                arrayOf<Any>(dup, keep),
            )
            for (table in listOf("addresses", "profile", "key_checks", "counters", "key_counters", "address_scan", "share_scan")) {
                db.execSQL("DELETE FROM $table WHERE accountId = ?", arrayOf<Any>(dup))
            }
            db.execSQL("DELETE FROM accounts WHERE id = ?", arrayOf<Any>(dup))
        }
    }

    /** Gives [keep] [dup]'s `next` in [table] (keyed by [keys]), [pick] (MAX or MIN) of the two where both have one. */
    private fun mergeRows(db: SupportSQLiteDatabase, table: String, keys: List<String>, pick: String, keep: String, dup: String) {
        val match = keys.joinToString(" AND ") { "k.$it = d.$it" }
        db.execSQL(
            "INSERT OR REPLACE INTO $table (accountId, ${keys.joinToString(", ")}, next) " +
                "SELECT ?, ${keys.joinToString(", ") { "d.$it" }}, " +
                "COALESCE($pick(d.next, (SELECT k.next FROM $table k WHERE k.accountId = ? AND $match)), d.next) " +
                "FROM $table d WHERE d.accountId = ?",
            arrayOf<Any>(keep, keep, dup),
        )
    }

    /** Money and operations of an account that doesn't exist move aside, never dropped; what can be derived again goes. */
    private fun keepOrphans(db: SupportSQLiteDatabase) {
        val missing = "accountId NOT IN (SELECT id FROM accounts)"
        for (table in listOf("notes", "received_notes", "journal")) {
            val orphans =
                db.query("SELECT COUNT(*) FROM $table WHERE $missing").use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            if (orphans == 0) continue
            db.execSQL("CREATE TABLE IF NOT EXISTS orphan_$table AS SELECT * FROM $table WHERE 0")
            db.execSQL("INSERT INTO orphan_$table SELECT * FROM $table WHERE $missing")
            db.execSQL("DELETE FROM $table WHERE $missing")
        }
        for (table in listOf("activity", "addresses", "profile", "counters", "key_counters", "address_scan", "share_scan", "key_checks")) {
            db.execSQL("DELETE FROM $table WHERE $missing")
        }
        db.execSQL("DELETE FROM mints WHERE walletId NOT IN (SELECT id FROM wallets)")
        db.execSQL("UPDATE app_state SET activeAccountId = NULL WHERE activeAccountId NOT IN (SELECT id FROM accounts)")
    }

    private class Table(val name: String, val createSql: String, val columns: List<String>, val indices: List<String>)

    /** Version 7's tables with their foreign keys, in the order they are rebuilt (parents first), as Room creates them. */
    private val TABLES: List<Table> =
        listOf(
            Table(
                "wallets",
                "CREATE TABLE IF NOT EXISTS `wallets_new` (`id` TEXT NOT NULL, `name` TEXT, `createdAtMillis` INTEGER NOT NULL, `setupStep` TEXT, `activeBeforeSetup` TEXT, PRIMARY KEY(`id`))",
                listOf("id", "name", "createdAtMillis", "setupStep", "activeBeforeSetup"),
                emptyList(),
            ),
            Table(
                "accounts",
                "CREATE TABLE IF NOT EXISTS `accounts_new` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, `walletId` TEXT NOT NULL, `accountIndex` INTEGER NOT NULL, `homeHost` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`walletId`) REFERENCES `wallets`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
                listOf("id", "name", "createdAtMillis", "walletId", "accountIndex", "homeHost"),
                listOf(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_accounts_walletId_accountIndex` ON `accounts` (`walletId`, `accountIndex`)"
                ),
            ),
            Table(
                "mints",
                "CREATE TABLE IF NOT EXISTS `mints_new` (`walletId` TEXT NOT NULL, `host` TEXT NOT NULL, `withdrawUrl` TEXT NOT NULL, `mintPubkey` TEXT, `minSendableMsat` INTEGER NOT NULL, `maxSendableMsat` INTEGER NOT NULL, `feeBaseMsat` INTEGER, `feePpm` INTEGER, `scanStartedAtMillis` INTEGER, `scanFinishedAtMillis` INTEGER, PRIMARY KEY(`walletId`, `host`), FOREIGN KEY(`walletId`) REFERENCES `wallets`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("walletId", "host", "withdrawUrl", "mintPubkey", "minSendableMsat", "maxSendableMsat", "feeBaseMsat", "feePpm"),
                emptyList(),
            ),
            Table(
                "notes",
                "CREATE TABLE IF NOT EXISTS `notes_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `kind` TEXT NOT NULL, `purpose` INTEGER, `noteIndex` INTEGER, `amountMsat` INTEGER NOT NULL, `certificate` TEXT, `state` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `checkedAtMillis` INTEGER, `scheme` INTEGER NOT NULL DEFAULT 0, `share` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
                listOf(
                    "id",
                    "accountId",
                    "host",
                    "kind",
                    "purpose",
                    "noteIndex",
                    "amountMsat",
                    "certificate",
                    "state",
                    "updatedAtMillis",
                    "checkedAtMillis",
                    "scheme",
                    "share",
                ),
                listOf("CREATE INDEX IF NOT EXISTS `index_notes_accountId` ON `notes` (`accountId`)"),
            ),
            Table(
                "received_notes",
                "CREATE TABLE IF NOT EXISTS `received_notes_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `withdrawUrl` TEXT NOT NULL, `k1` TEXT, `certificate` TEXT, `declaredMsat` INTEGER, `amountMsat` INTEGER, `lockedUntilMillis` INTEGER, `lockedForSeconds` INTEGER, `state` TEXT NOT NULL, `journalId` TEXT, `receivedAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `refusedSinceMillis` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
                listOf(
                    "id",
                    "accountId",
                    "host",
                    "withdrawUrl",
                    "k1",
                    "certificate",
                    "declaredMsat",
                    "amountMsat",
                    "lockedUntilMillis",
                    "lockedForSeconds",
                    "state",
                    "journalId",
                    "receivedAtMillis",
                    "updatedAtMillis",
                    "refusedSinceMillis",
                ),
                listOf("CREATE INDEX IF NOT EXISTS `index_received_notes_accountId` ON `received_notes` (`accountId`)"),
            ),
            Table(
                "journal",
                "CREATE TABLE IF NOT EXISTS `journal_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `type` TEXT NOT NULL, `host` TEXT NOT NULL, `withdrawUrl` TEXT NOT NULL, `inputIds` TEXT NOT NULL, `inputK1s` TEXT NOT NULL, `outputs` TEXT NOT NULL, `requestUrl` TEXT NOT NULL, `status` TEXT NOT NULL, `detail` TEXT, `createdAtMillis` INTEGER NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
                listOf(
                    "id",
                    "accountId",
                    "type",
                    "host",
                    "withdrawUrl",
                    "inputIds",
                    "inputK1s",
                    "outputs",
                    "requestUrl",
                    "status",
                    "detail",
                    "createdAtMillis",
                    "updatedAtMillis",
                ),
                listOf("CREATE INDEX IF NOT EXISTS `index_journal_accountId` ON `journal` (`accountId`)"),
            ),
            Table(
                "activity",
                "CREATE TABLE IF NOT EXISTS `activity_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `kind` TEXT NOT NULL, `amountMsat` INTEGER NOT NULL, `feeMsat` INTEGER, `host` TEXT NOT NULL, `counterparty` TEXT, `certified` INTEGER, `noteCount` INTEGER, `automatic` INTEGER NOT NULL, `status` TEXT NOT NULL, `journalId` TEXT, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf(
                    "id",
                    "accountId",
                    "kind",
                    "amountMsat",
                    "feeMsat",
                    "host",
                    "counterparty",
                    "certified",
                    "noteCount",
                    "automatic",
                    "status",
                    "journalId",
                    "createdAtMillis",
                ),
                listOf(
                    "CREATE INDEX IF NOT EXISTS `index_activity_accountId_createdAtMillis` ON `activity` (`accountId`, `createdAtMillis`)",
                    "CREATE INDEX IF NOT EXISTS `index_activity_journalId` ON `activity` (`journalId`)",
                ),
            ),
            Table(
                "addresses",
                "CREATE TABLE IF NOT EXISTS `addresses_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `username` TEXT NOT NULL, `addedAtMillis` INTEGER NOT NULL, `share` INTEGER, `feeInvoice` TEXT, `isPrimary` INTEGER, PRIMARY KEY(`accountId`, `host`, `username`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("accountId", "host", "username", "addedAtMillis", "share", "feeInvoice", "isPrimary"),
                listOf("CREATE UNIQUE INDEX IF NOT EXISTS `index_addresses_accountId_isPrimary` ON `addresses` (`accountId`, `isPrimary`)"),
            ),
            Table(
                "counters",
                "CREATE TABLE IF NOT EXISTS `counters_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `purpose` INTEGER NOT NULL, `next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `purpose`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("accountId", "host", "purpose", "next"),
                emptyList(),
            ),
            Table(
                "key_counters",
                "CREATE TABLE IF NOT EXISTS `key_counters_new` (`accountId` TEXT NOT NULL, `domain` TEXT NOT NULL, `counter` TEXT NOT NULL, `next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `domain`, `counter`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("accountId", "domain", "counter", "next"),
                emptyList(),
            ),
            Table(
                "address_scan",
                "CREATE TABLE IF NOT EXISTS `address_scan_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("accountId", "host", "next"),
                emptyList(),
            ),
            Table(
                "share_scan",
                "CREATE TABLE IF NOT EXISTS `share_scan_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `share` INTEGER NOT NULL, `next` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `share`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf("accountId", "host", "share", "next"),
                emptyList(),
            ),
            Table(
                "key_checks",
                "CREATE TABLE IF NOT EXISTS `key_checks_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `scheme` INTEGER NOT NULL, `purpose` INTEGER NOT NULL, `share` INTEGER NOT NULL, `keyIndex` INTEGER NOT NULL, `result` TEXT NOT NULL, `amountMsat` INTEGER, `certified` INTEGER NOT NULL, `imported` INTEGER NOT NULL, `reason` TEXT, `checkedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `scheme`, `purpose`, `share`, `keyIndex`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                listOf(
                    "accountId",
                    "host",
                    "scheme",
                    "purpose",
                    "share",
                    "keyIndex",
                    "result",
                    "amountMsat",
                    "certified",
                    "imported",
                    "reason",
                    "checkedAtMillis",
                ),
                emptyList(),
            ),
        )
}

/**
 * Received notes no longer tried are archived, with why: those its mint kept refusing (state `Refused` before) become archived as refused.
 */
internal object Migration7To8 : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE received_notes ADD COLUMN `unclaimedReason` TEXT")
        db.execSQL("UPDATE received_notes SET state = 'Archived', unclaimedReason = 'Refused' WHERE state = 'Refused'")
    }
}

/**
 * The older derivation (LUD-26 draft 2f17578) is no longer supported: what is still on its keys goes. Notes, key checks and journal outputs
 * on them, addresses still on its branch (no share), its counters and address scans. Nothing at the mint changes: version 0.9.0 with the
 * same recovery phrase still reaches them. The columns that told the two apart go too, and journal outputs lose their scheme field. Every
 * journal entry stays, so an open one still settles its inputs (see Reconciler); an open receive has none, only the note it waits for, so
 * one left without it is settled as failed.
 */
internal object Migration8To9 : Migration(8, 9) {
    /** A key-path note or check of the older derivation; a note of any other kind was never derived. */
    private const val OLD_SCHEME = 0

    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE counters")
        db.execSQL("DROP TABLE address_scan")

        db.execSQL("DELETE FROM notes WHERE kind = 'KeyPath' AND scheme = $OLD_SCHEME")
        rebuild(
            db,
            "notes",
            "CREATE TABLE IF NOT EXISTS `notes_new` (`id` TEXT NOT NULL, `accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `kind` TEXT NOT NULL, `purpose` INTEGER, `noteIndex` INTEGER, `amountMsat` INTEGER NOT NULL, `certificate` TEXT, `state` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, `checkedAtMillis` INTEGER, `share` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
            "id, accountId, host, kind, purpose, noteIndex, amountMsat, certificate, state, updatedAtMillis, checkedAtMillis, share",
            listOf("CREATE INDEX IF NOT EXISTS `index_notes_accountId` ON `notes` (`accountId`)"),
        )

        db.execSQL("DELETE FROM key_checks WHERE scheme = $OLD_SCHEME")
        rebuild(
            db,
            "key_checks",
            "CREATE TABLE IF NOT EXISTS `key_checks_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `purpose` INTEGER NOT NULL, `share` INTEGER NOT NULL, `keyIndex` INTEGER NOT NULL, `result` TEXT NOT NULL, `amountMsat` INTEGER, `certified` INTEGER NOT NULL, `imported` INTEGER NOT NULL, `reason` TEXT, `checkedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`accountId`, `host`, `purpose`, `share`, `keyIndex`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "accountId, host, purpose, share, keyIndex, result, amountMsat, certified, imported, reason, checkedAtMillis",
            emptyList(),
        )

        db.execSQL("DELETE FROM addresses WHERE share IS NULL")
        rebuild(
            db,
            "addresses",
            "CREATE TABLE IF NOT EXISTS `addresses_new` (`accountId` TEXT NOT NULL, `host` TEXT NOT NULL, `username` TEXT NOT NULL, `addedAtMillis` INTEGER NOT NULL, `share` INTEGER NOT NULL, `feeInvoice` TEXT, `isPrimary` INTEGER, PRIMARY KEY(`accountId`, `host`, `username`), FOREIGN KEY(`accountId`) REFERENCES `accounts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "accountId, host, username, addedAtMillis, share, feeInvoice, isPrimary",
            listOf("CREATE UNIQUE INDEX IF NOT EXISTS `index_addresses_accountId_isPrimary` ON `addresses` (`accountId`, `isPrimary`)"),
        )
        // An account whose primary address went: its oldest registered one is primary now.
        db.execSQL(
            "UPDATE addresses SET isPrimary = 1 WHERE feeInvoice IS NULL " +
                "AND accountId NOT IN (SELECT accountId FROM addresses WHERE isPrimary = 1) " +
                "AND rowid = (SELECT o.rowid FROM addresses o WHERE o.accountId = addresses.accountId AND o.feeInvoice IS NULL " +
                "ORDER BY o.addedAtMillis, o.host, o.username LIMIT 1)"
        )

        // Outputs were `accountId:scheme:purpose:share:index:q`, or `accountId:purpose:index:q` before LUD-26 at 92e430f (older keys).
        val outputs = mutableMapOf<String, String>()
        db.query("SELECT id, outputs FROM journal").use { c ->
            while (c.moveToNext()) {
                outputs[c.getString(0)] =
                    c.getString(1)
                        .split(',')
                        .map { it.split(':') }
                        .filter { it.size == 6 && it[1].toInt() != OLD_SCHEME }
                        .joinToString(",") { it.filterIndexed { field, _ -> field != 1 }.joinToString(":") }
            }
        }
        for ((id, rewritten) in outputs) db.execSQL("UPDATE journal SET outputs = ? WHERE id = ?", arrayOf(rewritten, id))

        // A receive (a mint) has no inputs, and one output, the note it waits for: without it, nothing of it reaches this wallet.
        val noteGone = "type = 'Mint' AND outputs = '' AND status IN ('Prepared', 'Unknown')"
        db.execSQL(
            "UPDATE activity SET status = 'Failed' WHERE status = 'Pending' AND journalId IN (SELECT id FROM journal WHERE $noteGone)"
        )
        db.execSQL("UPDATE journal SET status = 'Rejected' WHERE $noteGone")
    }

    /** Recreates [table] from [createSql] (of `<table>_new`), keeping [columns] of each row. */
    private fun rebuild(db: SupportSQLiteDatabase, table: String, createSql: String, columns: String, indices: List<String>) {
        db.execSQL(createSql)
        db.execSQL("INSERT INTO ${table}_new ($columns) SELECT $columns FROM $table")
        db.execSQL("DROP TABLE $table")
        db.execSQL("ALTER TABLE ${table}_new RENAME TO $table")
        indices.forEach(db::execSQL)
    }
}

/** A note its mint doesn't know can be archived by the user: Home no longer warns of it. */
internal object Migration9To10 : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE notes ADD COLUMN `archivedAtMillis` INTEGER")
    }
}

/** A melt keeps its LUD-21 `verify` URL, to settle it when a lookup can't (a note answered 0). */
internal object Migration10To11 : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE journal ADD COLUMN `verifyUrl` TEXT")
    }
}

/**
 * Everything since v0.10.0 (version 11):
 * - a note handed out as a link that its mint doesn't know remembers so, and whether the user asked to take it back (Note.handedOut);
 * - a failed melt remembers when its notes were all renewed or spent (JournalEntry.renewedAtMillis): from then on it isn't read for
 *   renewals. Every failed melt starts open; the next refresh closes those that are done;
 * - reads that passed every row find their rows by an index: notes by state, and a key set's notes, spent ones too, from the index alone
 *   (the mints paid to an address on every refresh, the highest index on every scan); journal entries by status, and failed melts to renew
 *   in their order; received notes by account and state (claimed ones are kept for good) and by state; history rows whose status can still
 *   change (see WalletEvents). The account-only indexes of notes and received notes go: the new ones start with the account.
 */
internal object Migration11To12 : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE notes ADD COLUMN `handedOut` TEXT")
        db.execSQL("ALTER TABLE journal ADD COLUMN `renewedAtMillis` INTEGER")
        db.execSQL("DROP INDEX IF EXISTS `index_notes_accountId`")
        db.execSQL("DROP INDEX IF EXISTS `index_received_notes_accountId`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_accountId_state` ON `notes` (`accountId`, `state`)")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_notes_accountId_kind_purpose_host_share_noteIndex` ON `notes` " +
                "(`accountId`, `kind`, `purpose`, `host`, `share`, `noteIndex`)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_journal_status_createdAtMillis` ON `journal` (`status`, `createdAtMillis`)")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_journal_type_status_renewedAtMillis_createdAtMillis` ON `journal` " +
                "(`type`, `status`, `renewedAtMillis`, `createdAtMillis`)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_received_notes_accountId_state` ON `received_notes` (`accountId`, `state`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_received_notes_state` ON `received_notes` (`state`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_accountId_status` ON `activity` (`accountId`, `status`)")
    }
}

/** Everything since v0.11.0 (version 12): the user's own comments on history rows, kept apart from the rows (ActivityCommentEntity). */
internal object Migration12To13 : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `activity_comments` (`activityId` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                "`updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`activityId`), FOREIGN KEY(`activityId`) REFERENCES `activity`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
    }
}
