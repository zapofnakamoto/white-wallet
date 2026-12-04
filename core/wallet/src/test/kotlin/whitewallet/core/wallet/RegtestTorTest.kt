package whitewallet.core.wallet

import java.io.File
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import whitewallet.core.tor.SocksAddress
import whitewallet.core.tor.TorEngine
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.tor.TorRoutes
import whitewallet.core.wallet.Regtest.HOST
import whitewallet.lnurl.Lnurl
import whitewallet.lnurlcash.client.LnurlcashClient
import whitewallet.lnurlcash.client.Route
import whitewallet.lnurlcash.client.Routes

/**
 * A Tor-only mint on the stack (mint4, at an onion name only the stack's DNS knows), reached through the stack's SOCKS proxy standing in
 * for Tor, as the app's dev proxy setting does: adding it, receiving there, claiming its note, paying an address there; every request
 * through the proxy with "Connect through Tor" on; and nothing sent to it without a route.
 */
class RegtestTorTest {
    @BeforeEach fun requireStack() = Regtest.requireStack()

    /** The Tor-only mint, by the name this machine's stack made (tor/hs/hostname); read only once the stack is known to run. */
    private val onion by lazy { File("../../dev/regtest/tor/hs/hostname").readText().trim() }

    /** The routes the requests took, by host. */
    private val taken = Collections.synchronizedList(mutableListOf<Pair<String, Route>>())

    /** Routes as the app's are with the dev proxy set to the stack's SOCKS proxy; its own Tor never starts here. */
    private fun routes(everything: Boolean = false): Routes {
        val noTor =
            object : TorEngine {
                override suspend fun start(onProgress: (Int) -> Unit, onStopped: () -> Unit): SocksAddress =
                    error("the app's own Tor isn't used here")

                override suspend fun newIdentity() = Unit

                override suspend fun stop() = Unit
            }
        val tor =
            TorRoutes(
                TorLifecycle(
                    noTor,
                    CoroutineScope(SupervisorJob() + Dispatchers.Default),
                    startWaitMillis = 1_000,
                    stopAfterMillis = 1_000,
                    answerWaitMillis = 1_000,
                    startAgainAfterMillis = 1_000,
                ),
                forEverything = MutableStateFlow(everything),
                devProxy = MutableStateFlow(SocksAddress("127.0.0.1", 8119)),
                connectTimeoutMillis = 30_000,
                readTimeoutMillis = 30_000,
            )
        return object : Routes {
            override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T =
                tor.withRoute(host) { route ->
                    taken += host to route
                    send(route)
                }
        }
    }

    private fun client(everything: Boolean = false) = LnurlcashClient(routes = routes(everything))

    @Test
    fun addOnionMintAndReceive() =
        runBlocking<Unit> {
            val preview = assertIs<MintPreview.Ready>(Wallet(InMemoryWalletStore(), InMemorySeedStore(), client()).previewMint(onion))
            assertEquals(onion, preview.host)
            val phone = Regtest.phone(client = client(), host = onion)
            val request = assertIs<InvoiceRequest.Ready>(phone.wallet.requestInvoice(2_000_000))
            Regtest.pay(request.invoice, 2000)
            phone.refreshUntil { phone.balance() == 1_999_000L }
            assertTrue(
                taken.all { (host, route) -> !Lnurl.isOnion(host) || route is Route.Socks },
                "an onion host only through SOCKS: $taken",
            )
        }

    @Test
    fun claimOnionNote() =
        runBlocking<Unit> {
            val phone = Regtest.phone(client = client())
            val link = Regtest.run("note", "1000", "--mint4")
            val preview = assertIs<ClaimPreview.Ready>(phone.wallet.previewClaim(link), "claim preview ($link)")
            assertIs<ClaimResult.Claimed>(phone.wallet.claim(preview))
            assertTrue(taken.any { (host, route) -> host == onion && route is Route.Socks }, "$taken")
        }

    @Test
    fun payAddressAtOnionMint() =
        runBlocking<Unit> {
            val payee = Regtest.phone(client = client(), host = onion)
            // On mint2 (user-lnd): mint4 runs on mint-lnd, which can't pay itself.
            val payer = Regtest.phone(client = client(), host = Regtest.HOST2)
            payer.fund(5000)
            val preview = assertIs<PayPreview.Ready>(payer.wallet.previewPayment(payee.address))
            val result = payer.wallet.pay(preview, 2_000_000)
            assertIs<PayResult.Paid>(result, "$result")
            payee.refreshUntil { payee.balance() > 0 }
            assertTrue(payee.address.endsWith("@$onion"))
        }

    @Test
    fun everythingThroughTor() =
        runBlocking<Unit> {
            val phone = Regtest.phone(client = client(everything = true))
            phone.fund(2000)
            assertEquals(1_999_000L, phone.balance())
            // Routes see the host without its port.
            val toHost = taken.filter { (host, _) -> host == HOST.substringBefore(':') }
            assertTrue(
                toHost.isNotEmpty() && toHost.all { (_, route) -> route is Route.Socks },
                "every request to $HOST through SOCKS: $taken",
            )
        }

    @Test
    fun onionRefusedWithoutTor() =
        runBlocking<Unit> {
            val link = Regtest.run("note", "1000", "--mint4")
            // No route to an onion host: refused before anything is sent.
            val direct = Regtest.phone(client = LnurlcashClient())
            val refused = direct.wallet.previewClaim(link)
            assertTrue(refused !is ClaimPreview.Ready, "an onion note isn't checked without Tor: $refused")
            // The note is untouched: another wallet, with a route, claims it whole.
            val routed = Regtest.phone(client = client())
            assertIs<ClaimResult.Claimed>(routed.wallet.claim(assertIs<ClaimPreview.Ready>(routed.wallet.previewClaim(link))))
        }
}
