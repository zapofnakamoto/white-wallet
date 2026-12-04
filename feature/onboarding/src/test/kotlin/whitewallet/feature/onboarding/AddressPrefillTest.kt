package whitewallet.feature.onboarding

import androidx.lifecycle.viewModelScope
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.AppPreferences
import whitewallet.core.wallet.CreateAccountResult
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.ManualStrategy
import whitewallet.core.wallet.NotePolicies
import whitewallet.core.wallet.TestMain
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/**
 * What the address form starts with: the mint and the name are there before it shows, and never change by themselves afterwards. Runs
 * without any mint: one that doesn't answer is the slow case, where a form that fills in later would show something else for longest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AddressPrefillTest {
    /** Nothing listens here: every request fails at once. */
    private val host = "127.0.0.1:9"
    private val other = "127.0.0.1:19"

    private val store = InMemoryWalletStore()
    private val wallet = Wallet(store, InMemorySeedStore(), LnurlcashClient(), policies = NotePolicies.InMemory(ManualStrategy.ID))
    private val defaults = AppDefaults(listOf(host, other), allowMintChange = true)

    // The view model runs on the test's dispatcher: a test waits for a state as it comes, with no clock of its own.
    private val main = TestMain()

    @BeforeTest fun setMain() = main.set()

    /** The screens made: stopped, and waited for, before Main is reset. */
    private val made = java.util.Collections.synchronizedList(mutableListOf<OnboardingViewModel>())

    @AfterTest fun resetMain() = main.reset(made.map { it.viewModelScope.coroutineContext.job })

    /** Every state the screen showed until the form was free to use: before [OnboardingState.ready] there is nothing to see. */
    private suspend fun shown(mode: OnboardingMode, presetHost: String? = null): List<OnboardingState> {
        val screen = OnboardingViewModel(wallet, defaults, AppPreferences.InMemory()).also { made += it }
        val seen = mutableListOf<OnboardingState>()
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { screen.state.collect { if (it.ready) seen += it } }
        screen.init(mode, presetHost)
        screen.state.first { it.ready && !it.busy && it.availability != Availability.Checking && it.availability != Availability.Idle }
        watching.cancel()
        return seen.toList()
    }

    @Test
    fun `the setup's form shows the name derived from the phrase from the start, locked until the mint was asked`() = runTest {
        assertIs<CreateAccountResult.Created>(wallet.createWallet("Main"))
        val derived = assertNotNull(wallet.defaultUsername(host))

        val seen = shown(OnboardingMode.Setup, host)
        assertEquals(setOf(derived), seen.map { it.username }.toSet(), "no other name, not for a moment")
        assertEquals(setOf(host), seen.map { it.host }.toSet(), "no other mint")
        assertTrue(seen.first().busy, "locked while the mint is asked whether the name is the wallet's")
        assertEquals(Availability.Checking, seen.first().availability)
        // A mint that doesn't answer: the form unlocks all the same.
        assertFalse(seen.last().busy)
        assertEquals(Availability.Unknown, seen.last().availability)
    }

    @Test
    fun `an address from settings starts with one suggested name on the home mint`() = runTest {
        assertIs<CreateAccountResult.Created>(wallet.createWallet("Main"))
        store.saveAccount(store.accounts.first().single().account.copy(homeHost = other))
        for (mode in listOf(OnboardingMode.AddAddress, OnboardingMode.ChangeAddress)) {
            val seen = shown(mode)
            assertEquals(1, seen.map { it.username }.toSet().size, "$mode: one name, set once")
            assertTrue(seen.first().username.isNotBlank())
            assertEquals(setOf(other), seen.map { it.host }.toSet(), "$mode: the home mint, not the brand's first")
            assertFalse(seen.first().busy, "nothing comes back by itself here, so the field is free from the start")
        }
    }
}
