package whitewallet.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import whitewallet.core.model.MintScan
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.ConnectResult
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.RestoreResult
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * "Scan for notes", and a restore's mint step where the brand lets it be skipped: what a restored wallet does about a mint whose keys
 * weren't looked through to the end, or that it doesn't have yet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanViewModelTest {
    private val host = "first.example"
    private val mint = AnsweringMint()
    private val wallet =
        Wallet(
            InMemoryWalletStore(),
            InMemorySeedStore(),
            LnurlcashClient(http = LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(mint.interceptor).build()),
        )

    /** The screens a test opened: closed with it, so nothing of theirs runs on once the main dispatcher is gone. */
    private val screens = mutableListOf<ViewModel>()

    private fun <T : ViewModel> T.opened(): T = also { screens += it }

    @BeforeTest fun setMain() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun closeScreens() {
        // Joined, not only cancelled: what a screen ran ends on the main dispatcher, which must still be there for it.
        runBlocking { screens.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
    }

    private suspend fun ScanViewModel.await(what: (ScanState) -> Boolean): ScanState = withTimeout(10_000) { state.first(what) }

    private suspend fun AddMintViewModel.await(what: (AddMintState) -> Boolean): AddMintState = withTimeout(10_000) { state.first(what) }

    private suspend fun unfinished() = wallet.unscannedMints.first().map { it.host }

    /** A restored wallet whose mint stopped answering during its scan: it stays, not finished. */
    private suspend fun restoredWithStoppedScan() {
        assertTrue(wallet.restore(TEST_PHRASE, "Main") is RestoreResult.Restored)
        mint.lookupsDown = true
        assertTrue(wallet.addMint(host) is ConnectResult.Failed)
        assertEquals(listOf(host), unfinished())
    }

    @Test
    fun `opened from the main screen's card, the scan starts at once and says where it stopped`() =
        runBlocking<Unit> {
            restoredWithStoppedScan()
            val screen = ScanViewModel(wallet).opened()
            screen.init(start = true)
            val stopped = screen.await { it.result != null }
            assertFalse(stopped.scanning)
            assertEquals(listOf(host), stopped.result?.stoppedAt)
            assertEquals(listOf(host to MintScan.Unfinished), screen.await { it.loaded }.mints.map { it.host to it.scan })
        }

    @Test
    fun `scanning again once the mint answers finishes it, and the page says so`() =
        runBlocking<Unit> {
            restoredWithStoppedScan()
            val screen = ScanViewModel(wallet).opened()
            screen.init(start = false)
            assertEquals(null, screen.await { it.loaded }.result, "opened from the wallet page, nothing starts by itself")

            mint.lookupsDown = false
            screen.scan()
            val done = screen.await { it.result != null && it.mints.map { m -> m.host to m.scan } == listOf(host to MintScan.Finished) }
            assertEquals(emptyList(), done.result?.stoppedAt)
            assertFalse(done.scanning)
            assertEquals(emptyList(), unfinished())
        }

    @Test
    fun `in a restore's setup the mint can be skipped without asking one, and a mint added later is scanned`() =
        runBlocking<Unit> {
            assertTrue(wallet.restore(TEST_PHRASE, "Main") is RestoreResult.Restored)
            val defaults = AppDefaults(listOf(host), allowMintChange = true)
            val setup = AddMintViewModel(wallet, defaults, AppPreferences.InMemory()).opened()
            setup.init(setup = true)
            assertTrue(setup.await { it.loaded }.canSkip)
            setup.skip()
            setup.await { it.finish == AddMintFinish.Done }
            assertEquals(0, mint.asked.get(), "no mint was asked")
            assertEquals(null, wallet.setupStep.first(), "the setup is over")
            assertEquals(emptyList(), wallet.mints.first().map { it.host })

            // Later, from the main screen: the mint is added as any other, and looked through for what the phrase holds there.
            val later = AddMintViewModel(wallet, defaults, AppPreferences.InMemory()).opened()
            later.init(setup = false)
            later.await { it.loaded }
            later.next()
            later.await { it.step == AddMintStep.Info }
            later.add()
            val added = later.await { it.step == AddMintStep.Result }
            assertEquals(null, added.failed)
            assertEquals(listOf(host to MintScan.Finished), wallet.mints.first().map { it.host to it.scan })
        }
}
