package whitewallet.lnurlcash.client

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import okhttp3.Dns
import whitewallet.lnurl.Lnurl

/** How a request reaches its host. */
public sealed interface Route {
    /** Straight to the host, its name resolved by the system. */
    public data object Direct : Route

    /**
     * Through the SOCKS proxy at [host]:[port] (Tor's SOCKS port), which gets the host's name unresolved: an onion service is reachable
     * only this way, and the system's resolver never learns a name sent here. Tor is slower than a direct connection, so the route carries
     * its own timeouts.
     */
    public data class Socks(val host: String, val port: Int, val connectTimeoutMillis: Long, val readTimeoutMillis: Long) : Route
}

/**
 * Where [LnurlcashClient] sends a request, asked for every request before anything is sent. The rules copied from the starter's
 * `OkHttpTransport`: an onion host (`*.onion`, [Lnurl.isOnion]) goes out only through SOCKS, which gets the name unresolved; any other
 * route for it is refused with [RouteRefused] before anything is sent, never as a transport failure (a mutation would read that as one that
 * may have landed).
 */
public interface Routes {
    /**
     * Runs [send] on the route for [host], for the whole request: whatever keeps the route up (Tor) stays up until [send] returns. Throws
     * [RouteRefused] before [send] when there is no route for [host]. May suspend, while Tor starts.
     */
    public suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T

    public companion object {
        /** Without Tor: every host direct, an onion host refused. */
        public val Default: Routes =
            object : Routes {
                override suspend fun <T> withRoute(host: String, send: suspend (Route) -> T): T {
                    if (Lnurl.isOnion(host)) throw RouteRefused(host, RouteRefused.Reason.OnionNeedsTor)
                    return send(Route.Direct)
                }
            }
    }
}

/**
 * What one piece of work that asks many times in a row (a refresh, a scan) has learned about its routes, carried in its coroutine context:
 * a route that couldn't be set up for one request ([unavailable]) isn't set up again for the next ones, which are refused at once. The next
 * piece of work tries again.
 */
public class RouteMemory(
    /**
     * Nobody asked for this work now (a refresh the app starts by itself, a background sync): it doesn't set up again a route that couldn't
     * be set up a moment ago, as what the user asks for meanwhile would wait behind it.
     */
    public val unasked: Boolean = false
) : AbstractCoroutineContextElement(RouteMemory) {
    /** The route that needs setting up (Tor) couldn't be: nothing more goes that way in this piece of work. */
    @Volatile public var unavailable: Boolean = false

    public companion object Key : CoroutineContext.Key<RouteMemory>
}

/** No route to [host]: nothing was sent. */
public class RouteRefused(public val host: String, public val reason: Reason) : IOException("no route to $host: $reason") {
    public enum class Reason {
        /** An onion host, and no Tor to reach it. */
        OnionNeedsTor,

        /** Tor is needed, and didn't start or answer in time. */
        TorUnavailable,

        /** Tor is needed, and the phone is offline: Tor can't connect, so it isn't started and waited for. */
        Offline,
    }
}

/**
 * The resolver every client uses, as a backstop to [Routes]: an onion name is never given to [delegate] (RFC 7686: no DNS lookup, an error
 * without Tor). Through SOCKS no name is resolved here at all.
 */
internal class NoOnionDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (Lnurl.isOnion(hostname)) throw UnknownHostException("$hostname is an onion host: only through Tor")
        return delegate.lookup(hostname)
    }
}
