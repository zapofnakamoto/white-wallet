package whitewallet.core.tor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch

/**
 * "Connect through Tor" as the app's routes see it ([on]): the [stored] setting, and a tap ([set]) at once, before the store has written
 * it, so no request after the tap goes direct. A tap is written here, in the order tapped, whatever becomes of the screen it came from, and
 * while a tap is still being written the store isn't followed: what it holds then is older than the tap. Switching it on starts Tor right
 * away, unless a developer's SOCKS proxy ([devProxy]) stands in for it: the first screen after the switch doesn't wait for a start it could
 * have had already.
 */
class TorSwitch(
    private val stored: Flow<Boolean>,
    private val save: suspend (Boolean) -> Unit,
    private val tor: TorLifecycle,
    /** A developer's SOCKS proxy standing in for the app's Tor (null outside developer mode), as its setting says. */
    devProxy: Flow<SocksAddress?>,
    private val scope: CoroutineScope,
    /** Closes the connections kept open between requests: one opened directly before the switch doesn't stay open after it. */
    private val dropConnections: suspend () -> Unit = {},
) {
    private val state = MutableStateFlow<Boolean?>(null)

    /** Null until the setting is read: a request waits for it rather than going direct on a guess. */
    val on: StateFlow<Boolean?> = state.asStateFlow()

    /**
     * The developer's SOCKS proxy, which the routes use too. Nothing until its setting is read: whoever asks waits for it rather than
     * starting the app's Tor on a guess.
     */
    val devProxy: SharedFlow<SocksAddress?> = devProxy.shareIn(scope, SharingStarted.Eagerly, replay = 1)

    /** The taps still to be written, in order. */
    private val taps = Channel<Boolean>(Channel.UNLIMITED)

    /** How many taps aren't written yet, and how many are ([written]); with [state], changed only under [lock]. */
    private var unwritten = 0
    private var written = 0
    private val lock = Any()

    init {
        scope.launch {
            stored.collect {
                // What arrives here may be older than the last tap's write: the store is asked what it holds now, and again if a tap was
                // written while it answered.
                do {
                    val writtenBefore = synchronized(lock) { written }
                    val held = stored.first()
                    val settled =
                        synchronized(lock) {
                            if (unwritten == 0 && written == writtenBefore) state.value = held
                            // With a tap still to be written, its write brings the next word from the store.
                            unwritten > 0 || written == writtenBefore
                        }
                } while (!settled)
            }
        }
        scope.launch {
            for (tap in taps) {
                try {
                    save(tap)
                } finally {
                    synchronized(lock) {
                        unwritten--
                        written++
                    }
                }
            }
        }
    }

    fun set(enabled: Boolean) {
        synchronized(lock) {
            unwritten++
            state.value = enabled
        }
        taps.trySend(enabled)
        if (!enabled) return
        scope.launch {
            dropConnections()
            start()
        }
    }

    /** Starts Tor again after a start that failed, when the user asks for it where nothing else would ask Tor. */
    fun tryAgain() {
        scope.launch { start() }
    }

    private suspend fun start() {
        if (devProxy.first() == null) tor.hold().use { tor.socks() }
    }

    /**
     * A new identity, when the user asks for one: none of the connections kept open, and new circuits from Tor, so what is sent next can't
     * be told to come from whoever sent what came before. Nothing to do while Tor isn't running.
     */
    fun newIdentity() {
        scope.launch {
            dropConnections()
            tor.newIdentity()
        }
    }
}
