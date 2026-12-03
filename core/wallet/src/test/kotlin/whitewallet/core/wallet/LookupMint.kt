package whitewallet.core.wallet

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import whitewallet.lnurlcash.Cp1

/**
 * A fake mint that answers each lookup by `p` from [lookups] ("Unknown note." otherwise), and every mutation with [callback]. Reached as
 * [hostName]: `127.0.0.1` puts it on another domain than one reached as `localhost`, with its own keys and counters.
 */
internal class LookupMint(private val hostName: String = "localhost") : AutoCloseable {
    private val server = MockWebServer()
    val host
        get() = "$hostName:${server.port}"

    val withdrawUrl
        get() = "http://$host/w"

    /** Answers by note key (hex). */
    val lookups = ConcurrentHashMap<String, String>()
    /** Lookups by `p` it answered so far. */
    val lookupsAsked = AtomicInteger()
    /** The note keys (hex) it was asked for by `p`, in order: also those it answered `rate limited`. */
    val keysAsked: MutableList<String> = CopyOnWriteArrayList()
    /** Lookups by `p` still to answer before [rateLimitedFor] starts. */
    val rateLimitedAfter = AtomicInteger(0)
    /** Lookups by `p` to answer `rate limited` (LUD-26 "Recovery") once [rateLimitedAfter] ran out. */
    val rateLimitedFor = AtomicInteger(0)
    /** Above 0: one `rate limited` after every so many lookups by `p` it answered, for as long as it is asked. */
    val rateLimitedEvery = AtomicInteger(0)
    private val answeredSinceLimited = AtomicInteger()
    /** Note keys (hex) whose first lookup it answers `rate limited`. */
    val rateLimitedOnce: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Lookups by `p` it answered `rate limited`. */
    val rateLimited = AtomicInteger()
    @Volatile var callback = error("pending")
    /** Runs as a mutation arrives, before its answer goes out. */
    @Volatile var onCallback: () -> Unit = {}
    @Volatile var callbacks = 0
    /** The answer at `/verify/…` (LUD-21), or none (404). */
    @Volatile var verify: String? = null
    /** `verify` asks it answered so far. */
    val verifyAsked = AtomicInteger()

    init {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val base = "http://$host"
                    val url = request.url
                    return when (url.encodedPath) {
                        "/.well-known/lnurlp/mint" ->
                            MockResponse(
                                body =
                                    """{"tag":"payRequest","callback":"$base/p/cb","minSendable":1000,"maxSendable":100000000,"metadata":"[[\"text/plain\",\"fake\"]]","withdrawLink":"$base/w","commentAllowed":64}"""
                            )
                        "/.well-known/lnurlw/mint" -> MockResponse(body = withdrawRequest(base, 0, 1000))
                        "/w" -> {
                            val q = url.queryParameter("p")?.let { Cp1.decode(it)?.toHex() }
                            if (q != null) lookupsAsked.incrementAndGet()
                            if (q != null) keysAsked += q
                            if (q != null && rateLimitedAfter.getAndUpdate { maxOf(0, it - 1) } == 0 && rateLimitedFor.get() > 0) {
                                rateLimitedFor.decrementAndGet()
                                rateLimited.incrementAndGet()
                                return MockResponse(body = error("rate limited"))
                            }
                            if (q != null && rateLimitedOnce.remove(q)) {
                                rateLimited.incrementAndGet()
                                return MockResponse(body = error("rate limited"))
                            }
                            val every = rateLimitedEvery.get()
                            if (q != null && every > 0 && answeredSinceLimited.getAndUpdate { if (it >= every) 0 else it + 1 } >= every) {
                                rateLimited.incrementAndGet()
                                return MockResponse(body = error("rate limited"))
                            }
                            val answer = q?.let { lookups[it] } ?: error("Unknown note.")
                            MockResponse(body = answer.replace(BASE, base))
                        }
                        "/w/cb" -> {
                            callbacks++
                            onCallback()
                            MockResponse(body = callback)
                        }
                        else ->
                            if (url.encodedPath.startsWith("/verify/")) {
                                verifyAsked.incrementAndGet()
                                verify?.let { MockResponse(body = it) } ?: MockResponse(code = 404)
                            } else {
                                MockResponse(code = 404)
                            }
                    }
                }
            }
        server.start()
    }

    override fun close() = server.close()

    companion object {
        /** Stands for the mint's base URL in an answer, filled in as it goes out. */
        const val BASE = "{base}"
        const val PUBKEY = "034f355bdcb7cc0af728ef3cceb9615d90684bb5b2ca5f859ab0f0b704075871aa"

        fun error(reason: String) = """{"status":"ERROR","reason":"$reason"}"""

        fun withdrawRequest(base: String, min: Long, max: Long) =
            """{"tag":"withdrawRequest","callback":"$base/w/cb","minWithdrawable":$min,"maxWithdrawable":$max,"mintPubkey":"$PUBKEY"}"""

        /** A lookup's answer for a note worth [valueMsat]. */
        fun note(valueMsat: Long) = withdrawRequest(BASE, valueMsat, valueMsat)
    }
}
