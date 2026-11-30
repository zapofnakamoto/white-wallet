package whitewallet.feature.send

import android.database.sqlite.SQLiteFullException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import whitewallet.core.model.Activity
import whitewallet.core.model.ActivityKind
import whitewallet.core.model.ActivityStatus
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.Wallet
import whitewallet.core.wallet.WalletStore
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * The comment on a handed-out note's page: saved after a pause in typing, at once when the screen stops, and never replaced by the note
 * being read again. Runs without any mint; the view model and the wallet run on the test's dispatcher, so waits are the test's to let pass.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SharedNoteViewModelTest {
    private val host = "mint.example"
    private val store = InMemoryWalletStore()

    /** The store, each comment write going first through [beforeWrite]: to hold one back, or to fail it. */
    private class CommentWrites(private val store: InMemoryWalletStore) : WalletStore by store {
        var beforeWrite: suspend (String?) -> Unit = {}

        override suspend fun setActivityComment(id: String, text: String?, atMillis: Long) {
            beforeWrite(text)
            store.setActivityComment(id, text, atMillis)
        }
    }

    private val writes = CommentWrites(store)
    private val dispatcher = StandardTestDispatcher()
    private val background = CoroutineScope(dispatcher + Job())
    private val wallet =
        Wallet(
            writes,
            InMemorySeedStore(),
            LnurlcashClient(
                http =
                    LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(Interceptor { throw IOException("no answer") }).build(),
                io = dispatcher,
            ),
            connection = MutableStateFlow(Connection.Online),
            scope = background,
            compute = dispatcher,
        )
    private val viewModels = ViewModelStore()

    @Before fun setMain() = Dispatchers.setMain(dispatcher)

    @After
    fun cleanUp() {
        viewModels.clear()
        background.cancel()
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    /** The page of note n1, claimed by its recipient (nothing polls), with [comment] saved before. */
    private suspend fun page(comment: String? = null): SharedNoteViewModel {
        store.addAccount("a", "Main", null, host)
        store.putActivity(
            Activity("note:n1", "a", ActivityKind.SentNote, 1_000_000, null, host, null, true, null, false, ActivityStatus.Done, null, 1)
        )
        store.setActivityComment("note:n1", comment, 1)
        val factory = viewModelFactory {
            initializer {
                SharedNoteViewModel(wallet, SavedStateHandle(mapOf("id" to "n1")), AppDefaults(emptyList(), allowMintChange = true))
            }
        }
        return ViewModelProvider.create(viewModels, factory)[SharedNoteViewModel::class]
    }

    @Test
    fun `the comment saved before is in the field once the note is read`() =
        runTest(dispatcher) {
            val page = page("for Anna")
            runCurrent()
            assertEquals("for Anna", page.state.value.comment)
        }

    @Test
    fun `a comment typed is saved after a pause, once`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            page.onCommentChange("for A")
            advanceTimeBy(100)
            page.onCommentChange("for Anna")
            advanceTimeBy(400)
            runCurrent()
            assertNull(store.activityComment("note:n1"), "still typing")
            advanceTimeBy(200)
            runCurrent()
            assertEquals("for Anna", store.activityComment("note:n1"))
        }

    @Test
    fun `a comment is saved at once when the screen stops, even as the page closes`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            page.onCommentChange("for Anna")
            page.saveComment()
            viewModels.clear()
            runCurrent()
            assertEquals("for Anna", store.activityComment("note:n1"))
        }

    @Test
    fun `line breaks typed or pasted show as spaces at once`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            page.onCommentChange("for Anna\r\nand\tBen")
            assertEquals("for Anna  and Ben", page.state.value.comment)
        }

    @Test
    fun `a save that fails is tried again on the next`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            writes.beforeWrite = { throw SQLiteFullException("disk full") }
            page.onCommentChange("for Anna")
            page.saveComment()
            runCurrent()
            assertNull(store.activityComment("note:n1"))
            writes.beforeWrite = {}
            page.saveComment()
            runCurrent()
            assertEquals("for Anna", store.activityComment("note:n1"))
        }

    @Test
    fun `saves land in the order made, even when the first is slow`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            val slow = CompletableDeferred<Unit>()
            writes.beforeWrite = { if (it == "for A") slow.await() }
            page.onCommentChange("for A")
            page.saveComment()
            page.onCommentChange("for Anna")
            page.saveComment()
            runCurrent()
            slow.complete(Unit)
            runCurrent()
            assertEquals("for Anna", store.activityComment("note:n1"))
        }

    @Test
    fun `a slow save started as the page closes still lands`() =
        runTest(dispatcher) {
            val page = page()
            runCurrent()
            val slow = CompletableDeferred<Unit>()
            writes.beforeWrite = { slow.await() }
            page.onCommentChange("for Anna")
            page.saveComment()
            viewModels.clear()
            runCurrent()
            slow.complete(Unit)
            runCurrent()
            assertEquals("for Anna", store.activityComment("note:n1"))
        }

    @Test
    fun `the note read again keeps what is being typed`() =
        runTest(dispatcher) {
            val page = page("for Anna")
            runCurrent()
            page.onCommentChange("for Ben")
            page.reclaim()
            runCurrent()
            assertEquals(false, page.state.value.reclaiming)
            assertEquals("for Ben", page.state.value.comment)
        }
}
