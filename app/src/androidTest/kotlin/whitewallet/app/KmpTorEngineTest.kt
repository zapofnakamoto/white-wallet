package whitewallet.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import whitewallet.core.tor.SocksAddress

/** The Tor the app ships (kmp-tor) starts on a phone, reaches an onion service through its SOCKS port, and starts again after a stop. */
@RunWith(AndroidJUnit4::class)
class KmpTorEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The Tor Project's own onion service. */
    private val onion = "http://2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion/"

    private fun answers(socks: SocksAddress): Boolean {
        val http =
            OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(socks.host, socks.port)))
                .connectTimeout(2, TimeUnit.MINUTES)
                .readTimeout(2, TimeUnit.MINUTES)
                .build()
        return http.newCall(Request.Builder().url(onion).build()).execute().use { it.code in 200..399 }
    }

    @Test
    fun startsAndReachesAnOnion() = runBlocking {
        val engine = KmpTorEngine(context)
        val progress = mutableListOf<Int>()
        val socks = withTimeout(TimeUnit.MINUTES.toMillis(5)) { engine.start(onProgress = { progress += it }, onStopped = {}) }
        assertTrue("bootstrap reported: $progress", progress.isNotEmpty())
        assertTrue(answers(socks))
        engine.stop()
        val again = withTimeout(TimeUnit.MINUTES.toMillis(5)) { engine.start(onProgress = {}, onStopped = {}) }
        assertTrue(answers(again))
        engine.stop()
    }
}
