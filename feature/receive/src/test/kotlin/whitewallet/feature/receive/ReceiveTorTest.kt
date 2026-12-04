package whitewallet.feature.receive

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import whitewallet.core.model.TorNote
import whitewallet.core.model.TorStatus
import whitewallet.core.tor.TorReach
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.Connection
import whitewallet.core.wallet.InMemorySeedStore
import whitewallet.core.wallet.InMemoryWalletStore
import whitewallet.core.wallet.RegtestFaucet
import whitewallet.core.wallet.TestMain
import whitewallet.core.wallet.Wallet
import whitewallet.lnurlcash.client.LnurlcashClient

/** Receiving on a Tor-only mint waits for Tor with "Connect through Tor" off too, and says so, as every other screen reaching one does. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveTorTest {
    private val onion = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"
    private val tor = MutableStateFlow<TorStatus>(TorStatus.Starting(30))
    private val everything = MutableStateFlow<Boolean?>(false)
    private val wallet = Wallet(InMemoryWalletStore(), InMemorySeedStore(), LnurlcashClient())
    private val reach =
        TorReach(MutableStateFlow(Connection.Online), tor, everything, flowOf(emptyList()), CoroutineScope(Dispatchers.Unconfined))

    private val main = TestMain(Dispatchers.Default)

    @BeforeTest fun setMain() = main.set()

    private val made = java.util.Collections.synchronizedList(mutableListOf<ReceiveViewModel>())

    @AfterTest fun resetMain() = main.reset(made.map { it.viewModelScope.coroutineContext.job })

    private fun screen(on: String) =
        ReceiveViewModel(
                wallet,
                RegtestFaucet(null),
                AppDefaults(emptyList(), allowMintChange = true),
                SavedStateHandle(mapOf("on" to on)),
                reach,
            )
            .also { made += it }

    @Test
    fun aTorOnlyMintWaitsForTorWithTheSwitchOff() = runTest {
        val screen = screen(onion)
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { screen.state.collect {} }
        assertEquals(TorNote.Connecting(30), screen.state.first { it.receivingHost == onion && it.tor != null }.tor)
        tor.value = TorStatus.Ready
        assertEquals(null, screen.state.first { it.tor == null }.tor)
        watching.cancel()
    }

    @Test
    fun aMintReachedDirectlySaysNothingAboutTor() = runTest {
        val screen = screen("mint.example")
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { screen.state.collect {} }
        assertEquals(null, screen.state.first { it.receivingHost == "mint.example" }.tor)
        watching.cancel()
    }

    @Test
    fun aTorThatDidNotStartIsNotBlamedOnTheMint() {
        tor.value = TorStatus.Failed
        assertEquals(InvoiceProblem.NoAnswer, noInvoice(Connection.Online, onion.takeIf(reach::silenceCounts)))
        tor.value = TorStatus.Ready
        assertEquals(InvoiceProblem.MintNotAnswering(onion), noInvoice(Connection.Online, onion.takeIf(reach::silenceCounts)))
        assertEquals(InvoiceProblem.Offline, noInvoice(Connection.Offline, onion))
    }
}
