package whitewallet.core.tor

import kotlinx.coroutines.flow.StateFlow
import whitewallet.lnurl.Lnurl
import whitewallet.lnurlcash.client.Route
import whitewallet.lnurlcash.client.RouteRefused
import whitewallet.lnurlcash.client.Routes

/**
 * The app's routes: an onion host always through Tor, every host while [forEverything] ("Connect through Tor") is on, the rest direct. A
 * request that needs Tor holds it until it returns and waits while it starts; it never goes direct instead. A developer's SOCKS proxy
 * ([devProxy], null outside developer mode) replaces the app's own Tor.
 */
class TorRoutes(
    private val tor: TorLifecycle,
    /** "Connect through Tor": every host through Tor. */
    val forEverything: StateFlow<Boolean>,
    private val devProxy: StateFlow<SocksAddress?>,
    private val connectTimeoutMillis: Long,
    private val readTimeoutMillis: Long,
) : Routes {
    /** Whether a request to [host] goes through Tor now. */
    fun needsTor(host: String): Boolean = forEverything.value || Lnurl.isOnion(host)

    override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T {
        if (!needsTor(host)) return send(Route.Direct)
        devProxy.value?.let {
            return send(it.route(connectTimeoutMillis, readTimeoutMillis))
        }
        return tor.hold().use {
            val socks = tor.socks() ?: throw RouteRefused(host, RouteRefused.Reason.TorUnavailable)
            send(socks.route(connectTimeoutMillis, readTimeoutMillis))
        }
    }
}
