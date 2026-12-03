package whitewallet.core.model

/** Where the app's Tor stands, for the screens: nothing runs until a request needs it. */
sealed interface TorStatus {
    /** Not running: nothing needed it, or nothing has for a while. */
    data object Off : TorStatus

    /** Starting, [percent] of the way (Tor's own bootstrap progress, 0 to 100). */
    data class Starting(val percent: Int) : TorStatus

    /** Running: requests that need it go through it. */
    data object Ready : TorStatus

    /** It didn't start in time: requests that need it are refused until the next one starts it again. */
    data object Failed : TorStatus
}
