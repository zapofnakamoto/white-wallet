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
    /** Whether the phone is offline now: Tor can't connect then, and a request that needs it is refused at once. */
    private val offline: () -> Boolean = { false },
) : Routes {
    override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T {
        // Never direct on a guess: before the setting is read, the request waits for it.
        val everything = forEverything.filterNotNull().first()
        if (!everything && !Lnurl.isOnion(host)) return send(Route.Direct)
        devProxy.first()?.let {
            return send(it.route(connectTimeoutMillis, readTimeoutMillis))
        }
        // Offline, Tor can't start: refused at once, as a direct request fails at once, rather than after the whole wait for a start.
        if (offline()) throw RouteRefused(host, RouteRefused.Reason.Offline)
        val memory = currentCoroutineContext()[RouteMemory]
        if (memory?.unavailable == true || (memory?.unasked == true && tor.failedLately())) {
            throw RouteRefused(host, RouteRefused.Reason.TorUnavailable)
        }
        return tor.hold().use {
            val socks = tor.socks()
            if (socks == null) {
                memory?.unavailable = true
                throw RouteRefused(host, RouteRefused.Reason.TorUnavailable)
            }
            send(socks.route(connectTimeoutMillis, readTimeoutMillis))
        }
    }
}
