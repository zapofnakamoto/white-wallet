@file:OptIn(RevealsNoteSecret::class)

package whitewallet.core.wallet

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Response
import org.junit.jupiter.api.Assumptions.assumeTrue
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.model.HandedOut
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.Cs1
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.protocol.NoteLink
import whitewallet.testkit.MockMint

/** The Notes tab's per-note tools: recheck, renew (rotate) and share a whole note. */
class NoteToolsTest {
    private val words = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" ")

    /** One phone of this recovery phrase, holding one ₿21 note from an address payment. */
    private suspend fun phone(mint: MockMint, client: LnurlcashClient = LnurlcashClient()): Pair<InMemoryWalletStore, Wallet> {
        val store = InMemoryWalletStore()
        val wallet = Wallet(store, InMemorySeedStore(mapOf("a" to words)), client, policies = NotePolicies.InMemory(ManualStrategy.ID))
        store.addAccount("a", "Main", PrimaryAddress("alice", mint.host))
        assertIs<ConnectResult.Connected>(wallet.connectMint(mint.host))
        return store to wallet
    }

    private fun withMint(test: suspend (MockMint) -> Unit) =
        runBlocking<Unit> {
            assumeTrue(MockMint.available, "no conformance suite; run dev/conformance.sh")
            MockMint.start().use { mint ->
                val keys = testKeys(words, mint.host)
                mint.credit(Cp1.encode(keys.pubkey(KeySet.Share(0), 0)), 21_000)
                test(mint)
            }
        }

    private suspend fun InMemoryWalletStore.outstanding() = notes("a").first().filter { it.state == NoteState.Outstanding }

    @Test
    fun `recheck confirms a note, and notices when the same phrase spent it on another phone`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val id = store.outstanding().single().id
        assertEquals(NoteCheck.Ok(21_000, certified = true), wallet.recheckNote(id))

        // The other phone renews the same note: here it is gone.
        val (_, other) = phone(mint)
        other.refresh()
        assertIs<RotateResult.Rotated>(other.rotateNote(id))
        assertEquals(NoteCheck.Spent, wallet.recheckNote(id))
        assertEquals(0, wallet.balanceMsat.first())
        assertEquals(NoteCheck.NotFound, wallet.recheckNote(id), "a spent note isn't checked again")
    }

    @Test
    fun `recheck all refreshes and reports the notes that are gone`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        // On a new key, which a refresh leaves alone; the other phone finds it there and renews it.
        wallet.rotateNote(store.outstanding().single().id)
        val id = store.outstanding().single().id
        val (_, other) = phone(mint)
        other.recheckAllKeys(mint.host, KeySet.Wallet)
        assertIs<RotateResult.Rotated>(other.rotateNote(id))
        // Refreshing finds nothing new on this phone; the lookup finds it spent.
        assertEquals(NotesCheck(checked = 1, gone = 1, unreachable = emptyList()), wallet.recheckNotes())
    }

    @Test
    fun `renew moves the note to a fresh wallet key, same amount`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val old = store.outstanding().single()
        val rotated = assertIs<RotateResult.Rotated>(wallet.rotateNote(old.id))
        assertEquals(21_000, rotated.amountMsat)
        val new = store.outstanding().single()
        assertNotEquals(old.id, new.id)
        assertEquals(KeySet.Wallet.purpose, new.purpose)
        assertEquals(21_000, wallet.balanceMsat.first())
    }

    @Test
    fun `a whole note is shared as it is, out of the balance, and can be taken back`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val id = store.outstanding().single().id
        val shared = assertIs<ShareNoteResult.Shared>(wallet.shareNote(id)).note
        assertEquals(id, shared.id)
        assertEquals(21_000, shared.amountMsat)
        assertEquals(21_000, assertNotNull(NoteLink.parse(assertNotNull(shared.link))).declaredAmountMsat)
        assertEquals(0, wallet.balanceMsat.first())
        val row = store.activities("a").first().single { it.kind == ActivityKind.SentNote }
        assertEquals(ActivityStatus.Pending, row.status)
        assertEquals(null, row.feeMsat, "nothing was split, so no fee")
        assertEquals(ShareNoteResult.NotShareable, wallet.shareNote(id), "already shared")

        assertIs<ReclaimResult.Reclaimed>(wallet.reclaimNote(id))
        assertEquals(21_000, wallet.balanceMsat.first())
    }

    @Test
    fun `a whole note handed out carries the certificate of the mint's answer just before`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val note = store.outstanding().single()
        store.upsertNotes(listOf(note.copy(certificate = null)))
        val shared = assertIs<ShareNoteResult.Shared>(wallet.shareNote(note.id)).note
        val certificate = assertNotNull(Cs1.decode(assertNotNull(NoteLink.parse(assertNotNull(shared.link))?.certificate)))
        assertEquals(21_000, certificate.amountMsat)
        assertNotNull(certificate.signedAt, "the mint's latest word, with its time")
        assertEquals(certificate.encode(), store.note(note.id)?.certificate, "kept on the note")
    }

    @Test
    fun `a note handed out keeps its link while the mint signs a new certificate on each lookup`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val id = store.outstanding().single().id
        val shared = assertIs<ShareNoteResult.Shared>(wallet.shareNote(id)).note
        val link = assertNotNull(shared.link)
        // A certificate's time is in seconds: a lookup a second later gets another one.
        delay(1_100)
        wallet.refresh()
        assertEquals(link, wallet.sharedNote(id)?.link, "the link (and its QR code) is the one handed out")
        assertEquals(NoteLink.parse(link)?.certificate, store.note(id)?.certificate, "the note keeps the certificate handed out")
    }

    @Test
    fun `a note spent elsewhere is not handed out`() = withMint { mint ->
        val (store, wallet) = phone(mint)
        wallet.refresh()
        val id = store.outstanding().single().id
        val (_, other) = phone(mint)
        other.refresh()
        other.rotateNote(id)
        assertEquals(ShareNoteResult.AlreadySpent, wallet.shareNote(id))
        assertEquals(0, wallet.balanceMsat.first())
        assertEquals(emptyList(), store.activities("a").first().filter { it.kind == ActivityKind.SentNote })
    }

    /** A client to [mint] whose requests are dropped while [offline]. */
    private class Wire : Interceptor {
        var offline = false
        val client = LnurlcashClient(http = LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(this).build())

        override fun intercept(chain: Interceptor.Chain): Response {
            if (offline) throw IOException("offline")
            return chain.proceed(chain.request())
        }
    }

    /** A ₿5 note at wallet key 900, which [mint] has never seen, handed out while offline. */
    private suspend fun handedOutUnknown(mint: MockMint, store: InMemoryWalletStore, wallet: Wallet, wire: Wire): Note {
        val q = testKeys(words, mint.host).pubkey(KeySet.Wallet, 900)
        val note = Note(q.toHex(), "a", mint.host, NoteKind.KeyPath, KeySet.Wallet.purpose, 900, 5_000, null, NoteState.Outstanding, 0)
        store.upsertNotes(listOf(note))
        wire.offline = true
        assertIs<ShareNoteResult.Shared>(wallet.shareNote(note.id))
        wire.offline = false
        return note
    }

    @Test
    fun `a note handed out offline that its mint doesn't know is set aside, and taken back once the mint knows it if the user asked`() =
        withMint { mint ->
            val wire = Wire()
            val (store, wallet) = phone(mint, wire.client)
            wallet.refresh()
            val note = handedOutUnknown(mint, store, wallet, wire)
            wallet.refresh()
            assertEquals(HandedOut.Waiting, store.note(note.id)?.handedOut)
            assertEquals(NoteState.Unknown, store.note(note.id)?.state)
            val shown = assertNotNull(wallet.sharedNote(note.id))
            assertEquals(SharedNoteState.Waiting, shown.state)
            assertTrue(shown.unknownToMint)
            assertNotNull(shown.link)

            assertEquals(ReclaimResult.WhenKnown, wallet.reclaimNote(note.id), "the mint answered: never \"couldn't connect\"")
            assertNull(wallet.sharedNote(note.id)?.link)
            assertEquals(21_000, wallet.balanceMsat.first())

            mint.credit(Cp1.encode(testKeys(words, mint.host).pubkey(KeySet.Wallet, 900)), 5_000)
            assertEquals(
                NotesCheck(checked = 0, gone = 0, unreachable = emptyList(), takenBack = 1),
                wallet.recheckUnknownNotes(),
                "taken back into the balance",
            )
            assertEquals(SharedNoteState.Reclaimed, wallet.sharedNote(note.id)?.state)
            assertEquals(ActivityStatus.Cancelled, store.activities("a").first().single { it.kind == ActivityKind.SentNote }.status)
            assertEquals(26_000, wallet.balanceMsat.first())
        }

    @Test
    fun `a note handed out offline that its mint knows again waits to be claimed again, out of the balance`() = withMint { mint ->
        val wire = Wire()
        val (store, wallet) = phone(mint, wire.client)
        wallet.refresh()
        val note = handedOutUnknown(mint, store, wallet, wire)
        assertEquals(SharedNoteState.Waiting, wallet.checkSharedNote(note.id)?.state)
        assertEquals(NoteState.Unknown, store.note(note.id)?.state)
        assertEquals(1, wallet.archiveUnknownNotes(setOf(note.id)))

        mint.credit(Cp1.encode(testKeys(words, mint.host).pubkey(KeySet.Wallet, 900)), 5_000)
        assertEquals(NoteCheck.HandedOutAgain, wallet.recheckNote(note.id))
        val again = assertNotNull(store.note(note.id))
        assertEquals(NoteState.Shared, again.state)
        assertNull(again.handedOut)
        assertNull(again.archivedAtMillis, "out of the archive")
        assertEquals(21_000, wallet.balanceMsat.first(), "never back in the balance: the link is out there")
        val shown = assertNotNull(wallet.sharedNote(note.id))
        assertEquals(SharedNoteState.Waiting, shown.state)
        assertNotNull(shown.link)
        assertEquals(ActivityStatus.Pending, store.activities("a").first().single { it.kind == ActivityKind.SentNote }.status)
    }
}
