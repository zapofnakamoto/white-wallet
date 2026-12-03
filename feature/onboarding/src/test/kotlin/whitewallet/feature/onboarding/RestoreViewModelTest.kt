package whitewallet.feature.onboarding

import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
import okhttp3.Interceptor
import whitewallet.core.model.SetupStep
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.CreateAccountResult
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/** The restore screen takes the recovery phrase and nothing else: no mint is asked, and the wallet's setup goes on with its mint. */
@OptIn(ExperimentalCoroutinesApi::class)
class RestoreViewModelTest {
    /** Requests the wallet sent, to anywhere: a restore sends none. */
    private val asked = AtomicInteger()
    private val nothingAnswers = Interceptor {
        asked.incrementAndGet()
        throw IOException("no answer")
    }

    private fun wallet(maxWallets: Int = AppDefaults.UNLIMITED) =
        Wallet(
            InMemoryWalletStore(),
            InMemorySeedStore(),
            LnurlcashClient(http = LnurlcashClient.defaultHttpClient().newBuilder().addInterceptor(nothingAnswers).build()),
            maxWallets = maxWallets,
        )

    /** The screens a test opened: closed with it, so nothing of theirs runs on once the main dispatcher is gone. */
    private val screens = mutableListOf<RestoreViewModel>()

    @BeforeTest fun setMain() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun closeScreens() {
        // Joined, not only cancelled: what a screen ran ends on the main dispatcher, which must still be there for it.
        runBlocking { screens.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
    }

    private suspend fun RestoreViewModel.await(what: (RestoreState) -> Boolean): RestoreState = withTimeout(10_000) { state.first(what) }

    private suspend fun screen(wallet: Wallet): RestoreViewModel =
        RestoreViewModel(wallet, AppPreferences.InMemory()).also { screens += it }.also { it.await { s -> s.loaded } }

    @Test
    fun `a valid phrase is restored without asking any mint, the screen forgets it, and the setup goes on with the mint`() =
        runBlocking<Unit> {
            val wallet = wallet()
            val screen = screen(wallet)
            screen.onPhraseChange(TEST_PHRASE)
            assertTrue(screen.state.value.canSubmit)
            screen.restore("Main")
            val done = screen.await { it.restored }
            assertEquals("", done.phrase, "the phrase isn't kept longer than needed")
            assertFalse(done.busy)
            assertNull(done.error)
            assertEquals(0, asked.get(), "no mint was asked")
            assertEquals(SetupStep.Mint, wallet.setupStep.first())
            assertEquals(TEST_PHRASE.split(" "), wallet.recoveryPhrase())
        }

    @Test
    fun `a phrase that isn't valid can't be sent`() =
        runBlocking<Unit> {
            val wallet = wallet()
            val screen = screen(wallet)
            screen.onPhraseChange(TEST_PHRASE.substringBeforeLast(" "))
            assertFalse(screen.state.value.canSubmit)
            screen.restore("Main")
            assertFalse(screen.state.value.busy)
            assertFalse(screen.state.value.restored)
            assertNull(wallet.setupStep.first())
        }

    @Test
    fun `a phrase the app already holds is said so, with that wallet's name`() =
        runBlocking<Unit> {
            val wallet = wallet()
            screen(wallet).also { it.onPhraseChange(TEST_PHRASE) }.also { it.restore("Savings") }.await { it.restored }
            val again = screen(wallet)
            again.onPhraseChange(TEST_PHRASE)
            again.restore("Main")
            val state = again.await { it.error != null }
            assertEquals(RestoreError.AlreadyInWallet("Savings"), state.error)
            assertFalse(state.restored)
            assertFalse(state.busy)
        }

    @Test
    fun `at the most wallets the app holds, a restore says the limit`() =
        runBlocking<Unit> {
            val wallet = wallet(maxWallets = 1)
            assertTrue(wallet.createWallet("Main") is CreateAccountResult.Created)
            val screen = screen(wallet)
            screen.onPhraseChange(TEST_PHRASE)
            screen.restore("Second")
            val state = screen.await { it.error != null }
            assertEquals(RestoreError.AccountLimit(1), state.error)
            assertFalse(state.restored)
        }

    @Test
    fun `typing takes the message away`() =
        runBlocking<Unit> {
            val wallet = wallet(maxWallets = 1)
            assertTrue(wallet.createWallet("Main") is CreateAccountResult.Created)
            val screen = screen(wallet)
            screen.onPhraseChange(TEST_PHRASE)
            screen.restore("Second")
            screen.await { it.error != null }
            screen.onPhraseChange("abandon")
            assertNull(screen.state.value.error)
        }
}
