package whitewallet.core.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import whitewallet.core.model.Account
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.JournalEntry
import whitewallet.core.model.JournalStatus
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.model.OperationType
import whitewallet.core.model.OutputRef
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.model.RegisteredAddress
import whitewallet.core.model.UnclaimedReason
import whitewallet.core.model.WalletRecord
import whitewallet.core.wallet.CreateAccountResult
import whitewallet.core.wallet.KeyId
import whitewallet.core.wallet.KeyProbe
import whitewallet.core.wallet.KeySet
import whitewallet.core.wallet.ManualStrategy
import whitewallet.core.wallet.NotePolicies
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * What the wallet stores comes back as it was written: the journal above all, which settles every operation whose outcome is unknown, after
 * a restart too. The wallet's own tests use an in-memory store; this is the one the app uses.
 */
@RunWith(RobolectricTestRunner::class)
class RoomWalletStoreTest {
    private val db =
        Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), WalletDatabase::class.java).allowMainThreadQueries().build()
    private val store = RoomWalletStore(db)

    @AfterTest fun close() = db.close()

    private val q1 = "a".repeat(64)
    private val q2 = "b".repeat(64)
    private val q3 = "c".repeat(64)

    /** Saves account [id] (index [index] of wallet [walletId], saved first if new): its rows need it, as the foreign keys say. */
    private suspend fun account(id: String, walletId: String = id, index: Long = 0, home: String? = "mint.example") {
        if (store.wallet(walletId) == null) store.saveWallet(WalletRecord(walletId, null, 1))
        store.saveAccount(Account(id, id, 1, walletId, index, home))
    }

    @Test
    fun `a journal entry comes back as written, with its inputs, spends and outputs, ours and someone else's`() =
        runBlocking<Unit> {
            account("acc")
            val entry =
                JournalEntry(
                    "j1",
                    "acc",
                    OperationType.Split,
                    "mint.example",
                    "https://mint.example/w",
                    listOf(q1, q2),
                    listOf("k1a", "k1b"),
                    listOf(OutputRef("acc", 0, 7, q1), OutputRef("acc", 2, 3, q2, share = 1)),
                    "https://mint.example/w/cb?k1=x&p1=y",
                    JournalStatus.Unknown,
                    "connection dropped",
                    1,
                    2,
                )
            store.putJournal(entry)
            assertEquals(listOf(entry), store.journal(setOf(JournalStatus.Unknown)))

            val mint =
                JournalEntry(
                    "j2",
                    "acc",
                    OperationType.Mint,
                    "mint.example",
                    "https://mint.example/w",
                    emptyList(),
                    emptyList(),
                    listOf(OutputRef("acc", 0, 8, q2)),
                    "lnbcrt1…",
                    JournalStatus.Prepared,
                    null,
                    3,
                    3,
                )
            store.putJournal(mint)
            assertEquals(listOf(mint), store.journal(setOf(JournalStatus.Prepared)))
            store.putJournal(entry.copy(status = JournalStatus.Confirmed))
            assertEquals(listOf("j2"), store.journal(setOf(JournalStatus.Prepared, JournalStatus.Unknown)).map { it.id })
            assertEquals(entry.copy(status = JournalStatus.Confirmed), store.journalEntry("j1"), "found by its id, whatever its status")
            assertEquals(null, store.journalEntry("j3"))
        }

    @Test
    fun `a melt keeps its verify url`() =
        runBlocking<Unit> {
            account("acc")
            val melt =
                JournalEntry(
                    "j3",
                    "acc",
                    OperationType.Melt,
                    "mint.example",
                    "https://mint.example/w",
                    listOf(q1),
                    listOf("k1a"),
                    emptyList(),
                    "https://mint.example/w/cb?k1=x&pr=lnbc1",
                    JournalStatus.Unknown,
                    "in flight",
                    1,
                    2,
                    verifyUrl = "https://mint.example/verify/ab",
                )
            store.putJournal(melt)
            assertEquals(listOf(melt), store.journal(setOf(JournalStatus.Unknown)))
        }

    @Test
    fun `notes keep their state, and only outstanding ones count in the balance`() =
        runBlocking<Unit> {
            account("acc")
            val notes =
                listOf(
                    Note(q1, "acc", "mint.example", NoteKind.KeyPath, 2, 3, 1_000, "cs1…", NoteState.Outstanding, 1),
                    Note(q2, "acc", "mint.example", NoteKind.KeyPath, 0, 4, 5_000, null, NoteState.Ambiguous, 1),
                )
            store.upsertNotes(notes)
            assertEquals(notes.toSet(), store.notes("acc").first().toSet())
            assertEquals(1_000, store.accounts.first().single().balanceMsat)
            store.upsertNotes(listOf(notes[1].copy(state = NoteState.Outstanding)))
            assertEquals(6_000, store.accounts.first().single().balanceMsat)
        }

    @Test
    fun `notes are read by their state, only the account's own`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            val held = Note(q1, "acc", "mint.example", NoteKind.KeyPath, 0, 3, 1_000, null, NoteState.Outstanding, 1)
            val spent = Note(q2, "acc", "mint.example", NoteKind.KeyPath, 0, 4, 5_000, null, NoteState.Spent, 1)
            val theirs = Note(q3, "other", "mint.example", NoteKind.KeyPath, 0, 5, 2_000, null, NoteState.Outstanding, 1)
            store.upsertNotes(listOf(held, spent, theirs))
            assertEquals(listOf(held), store.notes("acc", NoteState.UNSPENT).first())
            assertEquals(listOf(spent), store.notes("acc", setOf(NoteState.Spent)).first())
            assertEquals(emptyList(), store.notes("acc", NoteState.SHARED).first())
        }

    @Test
    fun `notes are read by id in batches past SQLite's argument limit, unknown ids left out`() =
        runBlocking<Unit> {
            account("acc")
            val notes =
                (0 until 1_200).map { i ->
                    Note(
                        i.toString(16).padStart(64, '0'),
                        "acc",
                        "mint.example",
                        NoteKind.KeyPath,
                        0,
                        i.toLong(),
                        1_000,
                        null,
                        NoteState.Outstanding,
                        1,
                    )
                }
            store.upsertNotes(notes)
            val asked = notes.map { it.id } + "f".repeat(64)
            assertEquals(notes.toSet(), store.notes(asked).toSet())
            assertEquals(emptyList(), store.notes(emptyList()))
        }

    @Test
    fun `a spent note still counts for the highest index, the hosts and whether the account held notes`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            assertEquals(false, store.hasNotes("acc"))
            assertEquals(null, store.highestNoteIndex("acc", "mint.example", 0, null))
            val held = Note(q1, "acc", "mint.example", NoteKind.KeyPath, 0, 3, 1_000, null, NoteState.Outstanding, 1)
            val spent = Note(q2, "acc", "mint.example", NoteKind.KeyPath, 0, 9, 5_000, null, NoteState.Spent, 1)
            val share = Note(q3, "acc", "pay.example", NoteKind.KeyPath, 2, 12, 2_000, null, NoteState.Spent, 1, share = 1)
            val theirs = Note("d".repeat(64), "other", "mint.example", NoteKind.KeyPath, 0, 20, 2_000, null, NoteState.Outstanding, 1)
            store.upsertNotes(listOf(held, spent, share, theirs))
            assertEquals(true, store.hasNotes("acc"))
            assertEquals(9, store.highestNoteIndex("acc", "mint.example", 0, null), "the wallet chain has no share")
            assertEquals(12, store.highestNoteIndex("acc", "pay.example", 2, 1))
            assertEquals(null, store.highestNoteIndex("acc", "pay.example", 2, 2), "another share")
            assertEquals(null, store.highestNoteIndex("acc", "mint.example", 1, null), "another chain")
            assertEquals(setOf("mint.example", "pay.example"), store.noteHosts("acc"))
            assertEquals(setOf("pay.example"), store.noteHosts("acc", purpose = 2))
        }

    @Test
    fun `an account is used once it holds or held a note in any state, and only its own notes count`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            assertEquals(listOf(false, false), store.accounts.first().map { it.used })
            for (state in listOf(NoteState.Outstanding, NoteState.Spent, NoteState.Shared, NoteState.Unknown)) {
                store.upsertNotes(listOf(Note(q1, "acc", "mint.example", NoteKind.KeyPath, 0, 0, 1_000, null, state, 1)))
                assertEquals(
                    mapOf("acc" to true, "other" to false),
                    store.accounts.first().associate { it.account.id to it.used },
                    "$state",
                )
            }
            // A registered address is no note: a restore can't see it.
            store.saveAddress("other", RegisteredAddress("alice", "mint.example", 1, share = 0))
            assertFalse(store.accounts.first().single { it.account.id == "other" }.used)
            store.deleteAccount("acc")
            assertEquals(listOf(false), store.accounts.first().map { it.used })
        }

    @Test
    fun `key indexes are handed out once, and key checks of every kind come back`() =
        runBlocking<Unit> {
            account("acc")
            assertEquals(listOf(0L, 1L, 2L), List(3) { store.reserveKeyIndex("acc", "mint.example", KeyCounter.Wallet) })
            assertEquals(3, store.keyIndexOrNull("acc", "mint.example", KeyCounter.Wallet))
            assertNull(store.keyIndexOrNull("acc", "mint.example", KeyCounter.Change))
            val probes =
                listOf(KeyProbe.Unused(1), KeyProbe.Outstanding(1_000, true, false, 2), KeyProbe.Spent(3), KeyProbe.Refused("pending", 4))
            probes.forEachIndexed { i, p -> store.putKeyCheck(KeyId("acc", "mint.example", KeySet.Share(0), i.toLong()), p) }
            assertEquals(probes, store.keyChecks("acc", "mint.example").first().toSortedMap(compareBy { it.index }).values.toList())

            // Read by mint, or by mint and key set: another mint's, chain's or share's checks aren't.
            val wallet = KeyId("acc", "mint.example", KeySet.Wallet, 0)
            store.putKeyCheck(wallet, KeyProbe.Spent(5))
            store.putKeyCheck(KeyId("acc", "mint.example", KeySet.Share(1), 0), KeyProbe.Spent(6))
            store.putKeyCheck(KeyId("acc", "other.example", KeySet.Wallet, 0), KeyProbe.Spent(7))
            assertEquals(6, store.keyChecks("acc", "mint.example").first().size)
            assertEquals(mapOf(wallet to KeyProbe.Spent(5)), store.keyChecks("acc", "mint.example", KeySet.Wallet))
            assertEquals(
                probes,
                store.keyChecks("acc", "mint.example", KeySet.Share(0)).toSortedMap(compareBy { it.index }).values.toList(),
            )
        }

    @Test
    fun `the indexes of a mint show each counter under its own keys, and leave out how many shares went out`() =
        runBlocking<Unit> {
            account("acc")
            store.setKeyIndex("acc", "mint.example", KeyCounter.Wallet, 4)
            store.setKeyIndex("acc", "mint.example", KeyCounter.Change, 7)
            store.setKeyIndex("acc", "mint.example", KeyCounter.Shares, 2)
            assertEquals(mapOf(KeySet.Wallet to 4L, KeySet.Change to 7L), store.indexesFlow("acc", "mint.example").first())
        }

    @Test
    fun `history that may still be news is read, rows since a time and rows still open, each once`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            fun row(id: String, status: ActivityStatus, at: Long, accountId: String = "acc") =
                Activity(id, accountId, ActivityKind.Sent, 1_000, null, "mint.example", null, null, null, false, status, null, at)
            listOf(
                    row("old done", ActivityStatus.Done, 1),
                    row("old pending", ActivityStatus.Pending, 1),
                    row("old unverified", ActivityStatus.Unverified, 1),
                    row("new done", ActivityStatus.Done, 10),
                    row("new pending", ActivityStatus.Pending, 10),
                    row("theirs", ActivityStatus.Pending, 10, accountId = "other"),
                )
                .forEach { store.putActivity(it) }
            assertEquals(
                setOf("old pending", "old unverified", "new done", "new pending"),
                store.recentAndOpenActivities("acc", 10).first().map { it.id }.toSet(),
            )
            assertEquals(4, store.recentAndOpenActivities("acc", 10).first().size, "a new row still open comes once")
        }

    @Test
    fun `history rows linked to an operation are settled with it`() =
        runBlocking<Unit> {
            account("acc")
            val row =
                Activity(
                    "pay:j1",
                    "acc",
                    ActivityKind.Sent,
                    1_000,
                    10,
                    "mint.example",
                    "bob@mint.example",
                    null,
                    null,
                    false,
                    ActivityStatus.Pending,
                    "j1",
                    1,
                )
            store.putActivity(row)
            store.settleActivities("j1", ActivityStatus.Done)
            assertEquals(listOf(row.copy(status = ActivityStatus.Done)), store.activities("acc").first())
            assertEquals(row.copy(status = ActivityStatus.Done), store.activity("pay:j1"), "found by its id")
            assertNull(store.activity("pay:j2"))
            assertEquals(
                listOf(row.copy(status = ActivityStatus.Done)),
                store.activities("acc", ActivityStatus.Done),
                "found by its status",
            )
            assertEquals(emptyList(), store.activities("acc", ActivityStatus.Pending))
            assertEquals(emptyList(), store.activities("other", ActivityStatus.Done), "only the account's own rows")
        }

    private fun sentNote(id: String, accountId: String = "acc", status: ActivityStatus = ActivityStatus.Pending) =
        Activity(id, accountId, ActivityKind.SentNote, 1_000, null, "mint.example", null, true, null, false, status, null, 1)

    @Test
    fun `a comment is kept when its history row is written again`() =
        runBlocking<Unit> {
            account("acc")
            store.putActivity(sentNote("note:q"))
            store.setActivityComment("note:q", "for Anna", 5)
            store.putActivity(sentNote("note:q", status = ActivityStatus.Cancelled))
            store.settleActivities("j1", ActivityStatus.Done)
            assertEquals("for Anna", store.activityComment("note:q"))
            assertEquals(mapOf("note:q" to "for Anna"), store.activityComments("acc").first())
            // History comes with each row's comment, in the same read.
            assertEquals(listOf("for Anna"), store.activities("acc").first().map { it.comment })
        }

    @Test
    fun `a blank comment removes it, and a comment on a row that doesn't exist isn't kept`() =
        runBlocking<Unit> {
            account("acc")
            store.putActivity(sentNote("note:q"))
            store.setActivityComment("note:q", "for Anna", 5)
            store.setActivityComment("note:q", "  ", 6)
            assertNull(store.activityComment("note:q"))
            store.setActivityComment("note:q", "for Ben", 7)
            store.setActivityComment("note:q", null, 8)
            assertNull(store.activityComment("note:q"))
            store.setActivityComment("note:none", "for Carl", 9)
            assertNull(store.activityComment("note:none"))
        }

    @Test
    fun `comments are read by account, and go with their account`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            store.putActivity(sentNote("note:q"))
            store.putActivity(sentNote("note:r", accountId = "other"))
            store.setActivityComment("note:q", "for Anna", 5)
            store.setActivityComment("note:r", "for Ben", 5)
            assertEquals(mapOf("note:q" to "for Anna"), store.activityComments("acc").first())
            store.deleteAccount("acc")
            assertEquals(emptyMap(), store.activityComments("acc").first())
            assertNull(store.activityComment("note:q"))
            assertEquals("for Ben", store.activityComment("note:r"))
        }

    @Test
    fun `the account list says which wallet each account is in, and at which index`() =
        runBlocking<Unit> {
            account("w")
            account("s", walletId = "w", index = 1)
            account("o", home = null)
            assertEquals(
                listOf(Triple("w", "w", 0L), Triple("s", "w", 1L), Triple("o", "o", 0L)),
                store.accounts.first().map { Triple(it.account.id, it.account.walletId, it.account.index) },
            )
            assertEquals(listOf("w", "s"), store.accountsOf("w").map { it.id }, "a wallet's accounts, oldest first")
            assertEquals(emptyList(), store.accountsOf("none"))
        }

    @Test
    fun `a wallet of two accounts counts once, and deleting it takes both accounts`() =
        runBlocking<Unit> {
            val wallet =
                Wallet(
                    store,
                    TestSeeds(),
                    LnurlcashClient(),
                    policies = NotePolicies.InMemory(ManualStrategy.ID),
                    maxWallets = 2,
                )
            val main = assertIs<CreateAccountResult.Created>(wallet.createWallet("Main")).accountId
            // A note it held: another account may follow it (BIP-44).
            store.upsertNotes(listOf(Note(q1, main, "mint.example", NoteKind.KeyPath, 0, 0, 1_000, null, NoteState.Spent, 1)))
            assertIs<CreateAccountResult.Created>(wallet.createAccount("Savings"))
            assertEquals(listOf(0L, 1L), wallet.activeWalletAccounts.first().map { it.account.index })
            assertTrue(wallet.canAddWallet.first(), "one wallet of two, of two allowed")

            assertFalse(wallet.deleteActiveAccount(), "nothing left")
            assertEquals(emptyList(), store.accounts.first())
        }

    @Test
    fun `deleting an account leaves nothing of it, and other accounts untouched`() =
        runBlocking<Unit> {
            for (id in listOf("a", "b")) {
                account(id)
                store.saveAddress(id, RegisteredAddress("name-$id", "mint.example", 1, share = 0))
                store.setPrimaryAddress(id, "name-$id", "mint.example")
                store.upsertNotes(
                    listOf(Note(id.repeat(64), id, "mint.example", NoteKind.KeyPath, 0, 0, 1_000, null, NoteState.Outstanding, 1))
                )
                store.reserveKeyIndex(id, "mint.example", KeyCounter.Wallet)
                store.putJournal(
                    JournalEntry(
                        "j$id",
                        id,
                        OperationType.Rotate,
                        "mint.example",
                        "w",
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        "u",
                        JournalStatus.Unknown,
                        null,
                        1,
                        1,
                    )
                )
                store.putReceivedNote(received("r$id".padEnd(64, '0'), id, ReceivedState.Waiting))
            }
            store.setActiveAccount("a")
            store.deleteAccount("a")
            assertNull(store.currentAccountId())
            assertEquals(listOf("b"), store.accounts.first().map { it.account.id })
            assertEquals(emptyList(), store.notes("a").first())
            assertNull(store.currentPrimaryAddress("a"))
            assertEquals(emptyList(), store.addresses("a").first())
            assertEquals("name-b@mint.example", store.currentPrimaryAddress("b")?.address)
            assertNull(store.wallet("a"), "the wallet goes with its last account")
            assertNull(store.keyIndexOrNull("a", "mint.example", KeyCounter.Wallet))
            assertEquals(listOf("jb"), store.journal(setOf(JournalStatus.Unknown)).map { it.id })
            assertEquals(1, store.notes("b").first().size)
            assertEquals(emptyList(), store.receivedNotes("a").first())
            assertEquals(1, store.receivedNotes("b").first().size)
        }

    @Test
    fun `a received note comes back as written, with its spend, lock and refusals, and is found by its state`() =
        runBlocking<Unit> {
            account("acc")
            account("other", walletId = "acc", index = 1)
            assertFalse(store.hasReceivedNotes("acc"))
            val locked =
                received(q1, "acc", ReceivedState.Locked)
                    .copy(lockedUntilMillis = 1_800_000_000_000, lockedForSeconds = 86_528, receivedAtMillis = 2)
            val waiting = received(q2, "acc", ReceivedState.Waiting).copy(failingSinceMillis = 1_700_000_000_000)
            store.putReceivedNote(locked)
            store.putReceivedNote(waiting)
            assertEquals(locked, store.receivedNote(q1))
            assertEquals(listOf(locked, waiting), store.receivedNotes("acc").first(), "newest first")
            assertEquals(listOf(waiting), store.receivedNotes(setOf(ReceivedState.Waiting)))

            val claimed = waiting.copy(state = ReceivedState.Claimed, k1 = null, amountMsat = 5_000, journalId = "j1")
            store.putReceivedNote(claimed)
            assertEquals(claimed, store.receivedNote(q2))
            assertEquals(listOf(locked), store.receivedNotes("acc", ReceivedState.UNCLAIMED).first(), "a claimed one isn't read")
            assertEquals(listOf(locked), store.receivedNotes(setOf(ReceivedState.Waiting, ReceivedState.Locked)))
            val archived = locked.copy(state = ReceivedState.Archived, unclaimedReason = UnclaimedReason.ByUser)
            store.putReceivedNote(archived)
            assertEquals(archived, store.receivedNote(q1), "archived with why")
            store.deleteReceivedNote(q1)
            assertNull(store.receivedNote(q1))
            assertTrue(store.hasReceivedNotes("acc"), "a claimed one still counts")
            assertFalse(store.hasReceivedNotes("other"))
        }

    @Test
    fun `an account's money and operations keep it, its own rows go with it, and an update keeps everything`() =
        runBlocking<Unit> {
            account("acc")
            store.upsertNotes(listOf(Note(q1, "acc", "mint.example", NoteKind.KeyPath, 0, 0, 1_000, null, NoteState.Outstanding, 1)))
            store.setKeyIndex("acc", "mint.example", KeyCounter.Wallet, 3)
            // Saving the account or its wallet again (a rename, a new home) changes them in place.
            store.saveAccount(Account("acc", "Renamed", 1, homeHost = "other.example"))
            store.saveWallet(WalletRecord("acc", "Renamed too", 1))
            assertEquals(1, store.notes("acc").first().size)
            assertEquals(3, store.keyIndexOrNull("acc", "mint.example", KeyCounter.Wallet))
            assertEquals("Renamed", store.account("acc")?.name)
            assertEquals("other.example", store.account("acc")?.homeHost)
            assertEquals("Renamed too", store.wallet("acc")?.name)
            assertEquals("other.example", store.accounts.first().single().account.homeHost)

            // The database refuses to drop an account that still has notes; deleteAccount deletes them by name first.
            val sql = db.openHelper.writableDatabase
            assertFailsWith<SQLiteConstraintException> { sql.execSQL("DELETE FROM accounts WHERE id = 'acc'") }
            store.deleteAccount("acc")
            assertNull(store.keyIndexOrNull("acc", "mint.example", KeyCounter.Wallet), "its counters went with it")
        }

    @Test
    fun `an account is one index of one wallet, and has at most one primary address`() =
        runBlocking<Unit> {
            account("a")
            assertFailsWith<SQLiteConstraintException> { store.saveAccount(Account("b", "B", 2, "a", 0)) }
            assertFailsWith<SQLiteConstraintException>("no wallet") { store.saveAccount(Account("c", "C", 2, "nowhere", 0)) }

            store.saveAddress("a", RegisteredAddress("alice", "mint.example", 1, share = 0))
            store.saveAddress("a", RegisteredAddress("bob", "other.example", 2, share = 0))
            store.setPrimaryAddress("a", "alice", "mint.example")
            store.setPrimaryAddress("a", "bob", "other.example")
            assertEquals("bob@other.example", store.currentPrimaryAddress("a")?.address)
            // Saving it again (its fee paid, its share learned) keeps it primary.
            store.saveAddress("a", RegisteredAddress("bob", "other.example", 2, share = 4))
            assertEquals(RegisteredAddress("bob", "other.example", 2, share = 4), store.currentPrimaryAddress("a"))
            assertFailsWith<IllegalStateException> { store.setPrimaryAddress("a", "carol", "mint.example") }
            store.deleteAddress("a", "bob", "other.example")
            assertNull(store.currentPrimaryAddress("a"), "none is primary once it is gone")
        }

    private fun received(q: String, accountId: String, state: ReceivedState) =
        ReceivedNote(
            q,
            accountId,
            "mint.example",
            "https://mint.example/w",
            "cw1example",
            "cs50n1example",
            5_000,
            null,
            null,
            null,
            state,
            null,
            1,
            1,
        )
}
