package whitewallet.core.tor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * "Connect through Tor" as the app's routes see it ([on]): the [stored] setting, and a tap ([set]) at once, before the store has written
 * it, so no request after the tap goes direct. Switching it on starts Tor right away, unless a developer's SOCKS proxy ([devProxy]) stands
 * in for it: the first screen after the switch doesn't wait for a start it could have had already.
 */
class TorSwitch(
    stored: Flow<Boolean>,
    private val save: suspend (Boolean) -> Unit,
    private val tor: TorLifecycle,
    /** A developer's SOCKS proxy standing in for the app's Tor (null outside developer mode); the routes use it too. */
    val devProxy: StateFlow<SocksAddress?>,
    private val scope: CoroutineScope,
    /** Closes the connections kept open between requests: one opened directly before the switch doesn't stay open after it. */
    private val dropConnections: () -> Unit = {},
) {
    private val state = MutableStateFlow<Boolean?>(null)

    /** Null until the setting is read: a request waits for it rather than going direct on a guess. */
    val on: StateFlow<Boolean?> = state.asStateFlow()

    init {
        scope.launch { stored.collect { state.value = it } }
    }

    suspend fun set(enabled: Boolean) {
        state.value = enabled
        if (enabled) dropConnections()
        if (enabled && devProxy.value == null) scope.launch { tor.hold().use { tor.socks() } }
        save(enabled)
    }

    /**
     * A new identity, when the user asks for one: none of the connections kept open, and new circuits from Tor, so what is sent next can't
     * be told to come from whoever sent what came before. Nothing to do while Tor isn't running.
     */
    fun newIdentity() {
        dropConnections()
        tor.newIdentity()
    }
}
