package whitewallet.feature.notes

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import whitewallet.core.model.Note
import whitewallet.core.model.NoteKind
import whitewallet.core.model.NoteState
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * MANY_NOTES: the notes view's work on the main thread with 1,000 notes that aren't spent, far more than note maintenance leaves. The view
 * model builds its state on the main thread on every note change and every tap, and the screen reads the state's derived values (totals,
 * what needs the user, what can be selected) as it draws.
 *
 * Measured 2026-11-29 on the JVM, warm: the first state about 9 ms, a selection tap about 0.5 ms, what one drawing reads about 0.4 ms; a
 * phone is several times slower, still well within a frame. The limits are far above that: they only catch work that stops growing with the
 * notes and starts growing with their square. The times are printed; compare them when changing the state.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManyNotesTest {
    private val store = InMemoryWalletStore()
    private val wallet =
        Wallet(
            store,
            InMemorySeedStore(),
            LnurlcashClient(
                http =
                    LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(Interceptor { throw IOException("no answer") }).build()
            ),
        )
    private val collectors = CoroutineScope(Dispatchers.Unconfined)

    // The view model's work runs where the test waits for it, so the clock measures it.
    @BeforeTest fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @AfterTest
    fun resetMain() {
        collectors.cancel()
        Dispatchers.resetMain()
    }

    private fun micros(since: Long) = (System.nanoTime() - since) / 1_000

    @Test
    fun `a thousand notes keep the notes view's state and its taps quick`() = runBlocking {
        val hosts = listOf("home.example", "one.example", "two.example")
        store.addAccount("a", "Main", null, hosts[0])
        store.upsertNotes(
            List(NOTES) { i ->
                val state =
                    when {
                        i % 50 == 0 -> NoteState.Unknown
                        i % 70 == 0 -> NoteState.Ambiguous
                        i % 90 == 0 -> NoteState.Shared
                        else -> NoteState.Outstanding
                    }
                Note("n$i", "a", hosts[i % 3], NoteKind.KeyPath, 0, i.toLong(), 1_000L * (i % 97 + 1), "cs1", state, i.toLong())
            }
        )
        // The first round warms the JVM up; the last one counts.
        var first = 0L
        var tap = 0L
        var drawing = 0L
        repeat(3) {
            val start = System.nanoTime()
            val screen =
                NotesViewModel(wallet, AppPreferences.InMemory(), AppDefaults(emptyList(), allowMintChange = true), SavedStateHandle())
            collectors.launch { screen.state.collect {} }
            val loaded = screen.state.first { it.loaded && it.mints.isNotEmpty() }
            first = micros(start)
            screen.startSelecting()
            // Notes a tap selects: one it can't would never show as selected, and the wait below would never end.
            val selectable = loaded.mints[0].notes.filter(NotesViewModel::selectable)
            tap =
                List(TAPS) { i ->
                        val note = selectable[i]
                        val at = System.nanoTime()
                        screen.select(note)
                        screen.state.first { note.id in it.selected }
                        micros(at)
                    }
                    .sorted()[TAPS / 2]
            val state = screen.state.value
            val at = System.nanoTime()
            repeat(DRAWINGS) {
                // What the overview, a mint's page and the selection bar read.
                state.needsAttention
                state.keepsAttentionOpen
                state.totalMsat
                state.balanceNoteCount
                state.noteCount
                state.canSelect
                state.canAct
                state.selectedMsat
                state.selectingUnknown
                state.unknownNotes
                state.waitingNotes
                state.empty
                state.handedOutCount
                state.archivedCount
                state.mints.forEach { it.totalMsat }
            }
            drawing = micros(at) / DRAWINGS
        }
        println("MANY_NOTES ($NOTES notes): first state $first µs, a tap $tap µs (median), one drawing's reads $drawing µs")
        assertTrue(first < 2_000_000, "first state took $first µs")
        assertTrue(tap < 50_000, "a tap took $tap µs")
        assertTrue(drawing < 50_000, "one drawing's reads took $drawing µs")
    }

    private companion object {
        const val NOTES = 1_000
        const val TAPS = 30
        const val DRAWINGS = 10
    }
}
