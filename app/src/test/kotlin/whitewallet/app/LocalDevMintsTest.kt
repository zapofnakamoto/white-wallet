package whitewallet.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A debug build offers the regtest stack's Tor-only mint (dev/regtest, mint4) among its local mints, by the onion name this machine's stack
 * made (tor/hs/hostname, at the first `regtest.sh up`): Claim's faucet makes notes there. Before that, no onion mint at all.
 */
class LocalDevMintsTest {
    @Test
    fun theOnionMintIsOfferedOnceThisMachineHasOne() {
        val onion = File("../dev/regtest/tor/hs/hostname").takeIf { it.exists() }?.readText()?.trim()
        val mints = BuildConfig.LOCAL_DEV_MINTS.split(',').map(String::trim)
        if (onion != null) assertTrue(onion in mints, "$onion in $mints")
        else assertTrue(mints.none { it.endsWith(".onion") }, "no onion mint without tor/hs: $mints")
    }
}
