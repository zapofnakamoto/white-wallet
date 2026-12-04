@file:OptIn(RevealsNoteSecret::class)

package whitewallet.lnurlcash.client

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.protocol.MutationType

class RoutesTest {
    private val ok =
        """{"status":"OK","tag":"withdrawRequest","callback":"http://x/cb","k1":"00","minWithdrawable":1,"maxWithdrawable":1}"""

    private fun socksTo(proxy: FakeSocks5) =
        object : Routes {
            override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T =
                send(Route.Socks("127.0.0.1", proxy.port, connectTimeoutMillis = 5_000, readTimeoutMillis = 5_000))
        }

    private val alwaysDirect =
        object : Routes {
            override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T = send(Route.Direct)
        }

    @Test
    fun droppedConnectionsAreNotUsedAgain() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.start()
                repeat(3) { server.enqueue(MockResponse.Builder().body(ok).build()) }
                val client = LnurlcashClient()
                val url = "http://127.0.0.1:${server.port}/w"
                client.get(url)
                client.get(url)
                // Kept open between requests, as usual.
                assertEquals(listOf(0, 0), List(2) { server.takeRequest().connectionIndex })
                client.dropConnections()
                client.get(url)
                assertEquals(1, server.takeRequest().connectionIndex, "a connection opened before isn't used after")
            }
        }

    @Test
    fun aConnectionInUseWhileConnectionsAreDroppedIsNotKeptAfterItsAnswer() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse.Builder().body(ok).headersDelay(500, TimeUnit.MILLISECONDS).build())
                server.enqueue(MockResponse.Builder().body(ok).build())
                val client = LnurlcashClient()
                val url = "http://127.0.0.1:${server.port}/w"
                // On a thread of its own: this one waits for the server to have the request.
                val onItsWay = async(Dispatchers.IO) { client.get(url) }
                // The request has reached the server when the connections are dropped.
                assertEquals(0, server.takeRequest().connectionIndex)
                client.dropConnections()
                onItsWay.await()
                client.get(url)
                assertEquals(1, server.takeRequest().connectionIndex, "the connection of the request on its way was closed after it")
            }
        }

    @Test
    fun onionRefusedWithoutSocks() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.start()
                val refused = assertFailsWith<RouteRefused> { LnurlcashClient().get("http://mintxyz.onion:${server.port}/w") }
                assertEquals(RouteRefused.Reason.OnionNeedsTor, refused.reason)
                assertEquals(0, server.requestCount)
            }
        }

    @Test
    fun mutateOnionRefusedBeforeSending() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.start()
                assertFailsWith<RouteRefused> {
                    LnurlcashClient().mutate(MutationType.Rotate, "http://mintxyz.onion:${server.port}/w/cb?k1=a&p1=cp1z")
                }
                assertEquals(0, server.requestCount)
            }
        }

    @Test
    fun socksGetsNameUnresolved() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.enqueue(MockResponse(body = ok))
                server.start()
                FakeSocks5(server.port).use { proxy ->
                    LnurlcashClient(routes = socksTo(proxy)).get("http://mintxyz.onion/w")
                    assertEquals(listOf(FakeSocks5.Connect(3, "mintxyz.onion", 80)), proxy.connects)
                    assertEquals(1, server.requestCount)
                }
            }
        }

    @Test
    fun clearnetThroughSocksWhenRouted() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.enqueue(MockResponse(body = ok))
                server.start()
                FakeSocks5(server.port).use { proxy ->
                    LnurlcashClient(routes = socksTo(proxy)).get("http://localhost:${server.port}/w")
                    assertEquals(listOf(FakeSocks5.Connect(3, "localhost", server.port)), proxy.connects)
                }
            }
        }

    @Test
    fun noOnionDnsBackstop() =
        runBlocking<Unit> {
            val asked = AtomicInteger()
            val recording = Dns { host -> asked.incrementAndGet().let { listOf(InetAddress.getLoopbackAddress()) } }
            val client = LnurlcashClient(LnurlcashClient.defaultHttpClient().newBuilder().dns(recording).build(), routes = alwaysDirect)
            assertFailsWith<java.io.IOException> { client.get("http://mintxyz.onion/w") }
            assertEquals(0, asked.get(), "no onion name for the resolver")
        }

    @Test
    fun interceptorsKeptOnSocksClient() =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.enqueue(MockResponse(body = ok))
                server.start()
                FakeSocks5(server.port).use { proxy ->
                    val seen = AtomicInteger()
                    val http =
                        LnurlcashClient.defaultHttpClient()
                            .newBuilder()
                            .addInterceptor {
                                seen.incrementAndGet()
                                it.proceed(it.request())
                            }
                            .build()
                    LnurlcashClient(http, routes = socksTo(proxy)).get("http://mintxyz.onion/w")
                    assertTrue(seen.get() >= 1)
                }
            }
        }

    @Test
    fun registrationWithNoRouteIsAmbiguousNotThrown() =
        runBlocking<Unit> {
            val outcome = LnurlcashClient().register("mintxyz.onion", "alice", "cx1", "sig")
            assertIs<RegistrationOutcome.Ambiguous>(outcome)
        }
}
