package whitewallet.core.model

/** What a screen says about Tor where it would say the phone is offline, or while an action waits for Tor. */
sealed interface TorNote {
    /** Tor is starting, [percent] of the way; whatever waits for it goes on by itself. */
    data class Connecting(val percent: Int) : TorNote

    /** Tor didn't start: the screen's own "try again" starts it again. */
    data object Failed : TorNote
}
