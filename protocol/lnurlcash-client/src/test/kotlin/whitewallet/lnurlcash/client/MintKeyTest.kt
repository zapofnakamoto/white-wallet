package whitewallet.lnurlcash.client

import fr.acinq.bitcoin.PrivateKey
import fr.acinq.bitcoin.PublicKey
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import whitewallet.lnurlcash.protocol.ProtocolViolation

/**
 * Where a mint's signing key is read: its mint payRequest (fd80cdd requires the key there), or where that names none, its withdraw
 * discovery (the reference mints, 92e430f), which is asked only then.
 */
class MintKeyTest {
    private companion object {
        const val PAY = "/.well-known/lnurlp/mint"
        const val DISCOVERY = "/.well-known/lnurlw/mint"
    }

    private val key = PrivateKey(ByteArray(32) { 1 }).publicKey()
    private val other = PrivateKey(ByteArray(32) { 2 }).publicKey()

    /** The paths asked of the mint, in order. */
    private val asked = CopyOnWriteArrayList<String>()

    private fun withMint(discovery: PublicKey?, served: Boolean, pay: PublicKey?, test: suspend (LnurlcashClient, String) -> Unit) =
        runBlocking<Unit> {
            MockWebServer().use { server ->
                server.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            val base = "http://localhost:${server.port}"
                            asked += request.url.encodedPath
                            return when (request.url.encodedPath) {
                                "/.well-known/lnurlw/mint" ->
                                    if (!served) MockResponse(code = 404)
                                    else
                                        MockResponse(
                                            body =
                                                """{"tag":"withdrawRequest","callback":"$base/w/cb","minWithdrawable":0,"maxWithdrawable":0""" +
                                                    discovery?.let { ""","mintPubkey":"${it.toHex()}"""" }.orEmpty() +
                                                    "}"
                                        )
                                "/.well-known/lnurlp/mint" ->
                                    MockResponse(
                                        body =
                                            """{"tag":"payRequest","callback":"$base/p/cb","minSendable":1000,"maxSendable":1000000,""" +
                                                """"metadata":"[[\"text/plain\",\"a mint\"]]","withdrawLink":"$base/w","commentAllowed":64""" +
                                                pay?.let { ""","mintPubkey":"${it.toHex()}"""" }.orEmpty() +
                                                "}"
                                    )
                                else -> MockResponse(code = 404)
                            }
                        }
                    }
                server.start()
                asked.clear()
                test(LnurlcashClient(), "localhost:${server.port}")
            }
        }

    @Test
    fun `the payRequest's key, and the discovery isn't asked`() =
        withMint(discovery = key, served = true, pay = key) { client, host ->
            assertEquals(key, client.mintKey(host).mintPubkey)
            assertEquals(listOf(PAY), asked)
        }

    @Test
    fun `the payRequest's key where the discovery isn't served`() =
        withMint(discovery = null, served = false, pay = key) { client, host ->
            assertEquals(key, client.mintKey(host).mintPubkey)
            assertEquals(listOf(PAY), asked)
        }

    @Test
    fun `a caller that has the payRequest with its key asks nothing more`() =
        withMint(discovery = key, served = true, pay = key) { client, host ->
            val pay = client.servicePayRequest(host)
            asked.clear()
            assertEquals(key, client.mintKey(host, pay).mintPubkey)
            assertEquals(emptyList(), asked)
        }

    @Test
    fun `the discovery's key where the payRequest names none, as the reference mints publish it`() =
        withMint(discovery = key, served = true, pay = null) { client, host ->
            assertEquals(key, client.mintKey(host).mintPubkey)
            assertEquals(listOf(PAY, DISCOVERY), asked)
        }

    @Test
    fun `the payRequest's key is the mint's, whatever its discovery names`() =
        withMint(discovery = other, served = true, pay = key) { client, host -> assertEquals(key, client.mintKey(host).mintPubkey) }

    @Test
    fun `a discovery that can't be read and a payRequest without a key say nothing about the key`() =
        withMint(discovery = null, served = false, pay = null) { client, host ->
            // A mint on 92e430f shows its key only on the discovery: no answer there is no answer about the key.
            assertFailsWith<ProtocolViolation> { client.mintKey(host) }
        }

    @Test
    fun `no key anywhere is none`() =
        withMint(discovery = null, served = true, pay = null) { client, host -> assertEquals(null, client.mintKey(host).mintPubkey) }

    @Test
    fun `a mint answering neither is no mint`() =
        withMint(discovery = null, served = false, pay = null) { client, _ ->
            MockWebServer().use { empty ->
                empty.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest) = MockResponse(code = 404)
                    }
                empty.start()
                assertFailsWith<ProtocolViolation> { client.mintKey("localhost:${empty.port}") }
            }
        }
}
