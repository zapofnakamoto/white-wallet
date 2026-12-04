package whitewallet.core.tor

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import whitewallet.lnurl.Lnurl
import whitewallet.lnurlcash.client.Route
import whitewallet.lnurlcash.client.RouteMemory
import whitewallet.lnurlcash.client.RouteRefused
import whitewallet.lnurlcash.client.Routes

/**
 * The app's routes: an onion host always through Tor, every host while [forEverything] ("Connect through Tor") is on, the rest direct. A
 * request that needs Tor holds it until it returns and waits while it starts; it never goes direct instead. A developer's SOCKS proxy
 * ([devProxy], null outside developer mode) replaces the app's own Tor; a request that needs Tor waits until that setting is read too. Tor
 * that didn't start for one request of a piece of work ([RouteMemory]) isn't started again for its next ones: they are refused at once. So
 * is work nobody asked for now ([RouteMemory.unasked]) while Tor failed to start lately ([TorLifecycle.failedLately]).
 */
class TorRoutes(
    private val tor: TorLifecycle,
    /** "Connect through Tor": every host through Tor; null until the setting is read, when a request waits for it. */
    val forEverything: StateFlow<Boolean?>,
    private val devProxy: SharedFlow<SocksAddress?>,
    private val connectTimeoutMillis: Long,
    private val readTimeoutMillis: Long,
) : Routes {
    override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T {
        // Never direct on a guess: before the setting is read, the request waits for it.
        val everything = forEverything.filterNotNull().first()
        if (!everything && !Lnurl.isOnion(host)) return send(Route.Direct)
        devProxy.first()?.let {
            return send(it.route(connectTimeoutMillis, readTimeoutMillis))
        }
        val memory = currentCoroutineContext()[RouteMemory]
        if (memory?.unavailable == true || (memory?.unasked == true && tor.failedLately())) {
            throw RouteRefused(host, RouteRefused.Reason.TorUnavailable)
        }
        return tor.hold().use {
            when (val answer = tor.ask()) {
                is TorAnswer.At -> send(answer.address.route(connectTimeoutMillis, readTimeoutMillis))
                // Offline, Tor isn't started, and a start under way is given up: refused at once, as a direct request fails at once,
                // and nothing is learned about Tor.
                TorAnswer.Offline -> throw RouteRefused(host, RouteRefused.Reason.Offline)
                TorAnswer.NotStarted -> {
                    memory?.unavailable = true
                    throw RouteRefused(host, RouteRefused.Reason.TorUnavailable)
                }
            }
        }
    }
}
