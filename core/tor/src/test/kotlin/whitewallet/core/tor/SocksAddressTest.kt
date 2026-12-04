package whitewallet.core.tor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SocksAddressTest {
    @Test
    fun devProxyRejectsBadAddress() {
        assertEquals(SocksAddress("10.0.2.2", 9050), SocksAddress.parse("10.0.2.2:9050"))
        assertEquals(SocksAddress("localhost", 9150), SocksAddress.parse(" localhost:9150 "))
        for (bad in listOf("", "10.0.2.2", ":9050", "10.0.2.2:", "10.0.2.2:0", "10.0.2.2:70000", "10.0.2.2:x")) {
            assertNull(SocksAddress.parse(bad), bad)
        }
    }
}
