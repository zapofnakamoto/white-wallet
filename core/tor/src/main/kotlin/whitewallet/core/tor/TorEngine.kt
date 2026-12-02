package whitewallet.core.tor

import whitewallet.lnurlcash.client.Route

/** Where Tor's SOCKS port listens. */
data class SocksAddress(val host: String, val port: Int) {
    fun route(connectTimeoutMillis: Long, readTimeoutMillis: Long): Route.Socks =
        Route.Socks(host, port, connectTimeoutMillis, readTimeoutMillis)

    companion object {
        /** `host:port` as a developer types it, or null if it isn't one. */
        fun parse(text: String): SocksAddress? {
            val host = text.substringBeforeLast(':', "").trim()
            val port = text.substringAfterLast(':', "").trim().toIntOrNull()
            return if (host.isNotEmpty() && port != null && port in 1..65_535) SocksAddress(host, port) else null
        }
    }
}

/** Runs Tor itself (kmp-tor in the app, a fake in tests). [TorLifecycle] decides when. */
interface TorEngine {
    /**
     * Starts Tor, reporting its bootstrap percent to [onProgress], and returns its SOCKS port once it can carry requests. [onStopped] is
     * called if Tor's process ends by itself later (killed, crashed), not when [stop] ends it.
     */
    suspend fun start(onProgress: (Int) -> Unit, onStopped: () -> Unit): SocksAddress

    /** Stops Tor; also after a start that didn't finish. */
    suspend fun stop()
}
