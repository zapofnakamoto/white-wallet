package whitewallet.core.wallet

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whether the wallet can reach its mints now, and what a mint's silence says: the phone's connection, and whatever else stands between the
 * app and a mint (the app's Tor, for one, which answers here from its own module). The wallet asks; it doesn't know who answers.
 */
interface Reachability {
    /** The phone's network connection, kept up to date: offline, a mint that doesn't answer says nothing about the mint. */
    val connection: StateFlow<Connection>

    /**
     * Whether the way to every mint is still being set up, on a phone that has a connection: nothing can be asked until it is, so the
     * wallet is offline meanwhile, and what waited is asked once it is there.
     */
    val preparing: StateFlow<Boolean>

    /**
     * Whether the set-up [preparing] spoke of ended without a way to the mints. The wallet is no longer offline then, but it hasn't come
     * back either: what waited isn't asked again by itself, as that would only set the way up again, and fail again.
     */
    fun preparationFailed(): Boolean = false

    /**
     * Another wallet is about to be the one in use: nothing of the last one's way to the mints (a connection kept open, a Tor circuit) is
     * left for it, so a mint both use can't tell they are on one phone. Returns once that is so.
     */
    suspend fun anotherWallet() {}

    /** Whether [host] not answering now says something about [host]: only when a request could have reached it. */
    fun silenceCounts(host: String): Boolean

    companion object {
        /**
         * The phone's [connection] alone: every mint is reached directly, and its silence counts over a network known to reach the
         * internet.
         */
        fun of(connection: StateFlow<Connection> = MutableStateFlow(Connection.Online)): Reachability =
            object : Reachability {
                override val connection = connection
                override val preparing: StateFlow<Boolean> = MutableStateFlow(false)

                override fun silenceCounts(host: String): Boolean = connection.value == Connection.Online
            }
    }
}
