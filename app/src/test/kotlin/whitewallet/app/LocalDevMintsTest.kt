package whitewallet.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** A debug build offers the regtest stack's Tor-only mint (dev/regtest, mint4) among its local mints: Claim's faucet makes notes there. */
class LocalDevMintsTest {
    @Test
    fun theFaucetsNoteMintsIncludeTheOnionMint() {
        val onion = File("../dev/regtest/tor/hs/hostname").readText().trim()
        val mints = BuildConfig.LOCAL_DEV_MINTS.split(',').map(String::trim)
        assertTrue(onion in mints, "$onion in $mints")
    }
}
