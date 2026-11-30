package whitewallet.core.data

import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import whitewallet.core.model.Account
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.NoteState
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.WalletRecord
import whitewallet.core.wallet.KeySet

/**
 * The store's reads of tables that grow with every payment (notes, spent ones too; the journal; received notes; key checks) find their rows
 * through an index, not by passing every row of the account, and need no sort of their own. Each read is the SQL the store runs (caught by
 * Room's query callback), explained by SQLite. The database has no statistics (no ANALYZE), as on a phone.
 */
@RunWith(RobolectricTestRunner::class)
class QueryPlanTest {
    private val ran = mutableListOf<Pair<String, List<Any?>>>()
    private val db =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WalletDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ sql, args -> synchronized(ran) { ran += sql to args.toList() } }, Runnable::run)
            .build()
    private val store = RoomWalletStore(db)

    @AfterTest fun close() = db.close()

    /** SQLite's plan for the one query on [table] that [read] runs, a step a line. */
    private fun plan(table: String, read: suspend () -> Unit): String {
        runBlocking { store.saveWallet(WalletRecord("w", null, 1)) }
        runBlocking { store.saveAccount(Account("a", "a", 1, "w", 0, "mint.example")) }
        synchronized(ran) { ran.clear() }
        runBlocking { read() }
        val (sql, args) =
            synchronized(ran) { ran.filter { (sql, _) -> Regex("""\b(FROM|UPDATE) `?$table`?\b""").containsMatchIn(sql) } }.single()
        return db.openHelper.writableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql", args.toTypedArray())).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(3)) }.joinToString("\n")
        }
    }

    private fun assertNoSort(plan: String) = assertFalse("TEMP B-TREE" in plan, plan)

    @Test
    fun `received notes not claimed are found by account and state, claimed ones aren't passed`() {
        val plan = plan("received_notes") { store.receivedNotes("a", ReceivedState.UNCLAIMED).first() }
        assertContains(plan, "USING INDEX index_received_notes_accountId_state (accountId=? AND state=?)")
    }

    @Test
    fun `failed melts to renew are found by their index, without passing every rejected operation`() {
        val plan = plan("journal") { store.failedMelts(setOf("a")) }
        assertContains(
            plan,
            "USING INDEX index_journal_type_status_renewedAtMillis_createdAtMillis (type=? AND status=? AND renewedAtMillis=?)",
        )
        assertNoSort(plan)
    }

    @Test
    fun `a failed melt is opened again through the same index`() {
        val plan = plan("journal") { store.reopenFailedMelts("q") }
        assertContains(
            plan,
            "USING INDEX index_journal_type_status_renewedAtMillis_createdAtMillis (type=? AND status=? AND renewedAtMillis>?)",
        )
    }

    @Test
    fun `the mints of address notes are read from the index alone, without a sort`() {
        val plan = plan("notes") { store.noteHosts("a", KeySet.Share.PURPOSE) }
        assertContains(
            plan,
            "USING COVERING INDEX index_notes_accountId_kind_purpose_host_share_noteIndex (accountId=? AND kind=? AND purpose=?)",
        )
        assertNoSort(plan)
    }

    @Test
    fun `the highest note index of a key set is one lookup, with a share and without`() {
        for (set in listOf(KeySet.Wallet, KeySet.Share(1))) {
            val plan = plan("notes") { store.highestNoteIndex("a", "mint.example", set.purpose, set.share) }
            assertContains(
                plan,
                "USING COVERING INDEX index_notes_accountId_kind_purpose_host_share_noteIndex " +
                    "(accountId=? AND kind=? AND purpose=? AND host=? AND share=?)",
            )
        }
    }

    @Test
    fun `key checks are read for one mint, or one mint and key set, by their primary key`() {
        assertContains(
            plan("key_checks") { store.keyChecks("a", "mint.example").first() },
            "USING INDEX sqlite_autoindex_key_checks_1 (accountId=? AND host=?)",
        )
        assertContains(
            plan("key_checks") { store.keyChecks("a", "mint.example", KeySet.Share(0)) },
            "USING INDEX sqlite_autoindex_key_checks_1 (accountId=? AND host=? AND purpose=? AND share=?)",
        )
    }

    @Test
    fun `notes by state, open operations and recent history are found by their indexes`() {
        assertContains(
            plan("notes") { store.notes("a", NoteState.UNSPENT).first() },
            "USING INDEX index_notes_accountId_state (accountId=? AND state=?)",
        )
        assertContains(plan("journal") { store.journal(setOf(JournalStatus.Prepared)) }, "index_journal_status_createdAtMillis (status=?)")
        // History, newest first: the index's order is the list's, rowid included.
        val history = plan("activity") { store.activities("a").first() }
        assertContains(history, "USING INDEX index_activity_accountId_createdAtMillis (accountId=?)")
        assertNoSort(history)
    }

    @Test
    fun `an account's comments are found through the history index, not by passing every row`() {
        val plan = plan("activity") { store.activityComments("a").first() }
        assertFalse(Regex("""SCAN \w+$""", RegexOption.MULTILINE).containsMatchIn(plan), plan)
    }
}
