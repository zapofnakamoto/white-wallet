package whitewallet.feature.onboarding

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Mints answered in a test, whatever their host: each says what it is (its pay request with its signing key), and knows no note of any key
 * it is asked for. While [lookupsDown], a lookup gets no answer, as from a mint that stops answering during a scan.
 */
internal class AnsweringMint {
    @Volatile var lookupsDown = false

    /** Requests it got, of any kind. */
    val asked = AtomicInteger()

    val interceptor = Interceptor { chain ->
        val url = chain.request().url
        asked.incrementAndGet()
        val lookup = url.queryParameter("p") != null
        if (lookup && lookupsDown) throw IOException("no answer")
        val json =
            when {
                lookup -> """{"status":"ERROR","reason":"unknown note"}"""
                url.encodedPath.startsWith("/.well-known/lnurlw/") ->
                    """{"tag":"withdrawRequest","callback":"https://${url.host}/w/cb","minWithdrawable":0,"maxWithdrawable":0,""" +
                        """"mintPubkey":"$KEY"}"""
                else ->
                    """{"tag":"payRequest","callback":"https://${url.host}/p/cb","minSendable":1000,"maxSendable":1000000,""" +
                        """"metadata":"[[\"text/plain\",\"A mint\"]]","commentAllowed":64,""" +
                        """"withdrawLink":"https://${url.host}/w","mintPubkey":"$KEY"}"""
            }
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private companion object {
        const val KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    }
}
