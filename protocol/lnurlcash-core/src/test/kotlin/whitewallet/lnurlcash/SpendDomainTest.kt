package whitewallet.lnurlcash

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The string spends, certificates and derivation commit to, from a host as a wallet stores it (LUD-25 at fd80cdd). */
class SpendDomainTest {
    @Test
    fun `a plain host is the same under both revisions`() {
        assertEquals("mint.example", spendDomain("mint.example"))
        assertEquals("mint.example", spendDomain("Mint.Example"))
        assertEquals("mint.example", spendDomain("mint.example:8443"))
        assertEquals("127.0.0.1", spendDomain("127.0.0.1:29115"))
        assertEquals("localhost", spendDomain("localhost:3338"))
    }

    @Test
    fun `userinfo, a trailing dot and a Unicode name are canonicalised`() {
        assertEquals("mint.example", spendDomain("user:pass@mint.example"))
        assertEquals("mint.example", spendDomain("user@mint.example:443"))
        assertEquals("mint.example", spendDomain("Mint.Example.:443"))
        assertEquals("xn--bcher-kva.example", spendDomain("Bücher.example"))
        assertEquals("xn--bcher-kva.example", spendDomain("xn--bcher-kva.example"))
    }

    @Test
    fun `a look-alike URL delimiter in a name doesn't become the ASCII one`() {
        // A fullwidth / ? # @ or : is no letter of a host name (STD3): such a name has no A-label form and stays as it is.
        for (host in listOf("evil.example／.mint.example", "mint.example？x", "mint.example＃x", "user＠mint.example", "mint.example：8443")) {
            val domain = spendDomain(host)
            assertEquals(host, domain)
            assertTrue(domain.none { it in "/?#@:" }, domain)
        }
    }

    @Test
    fun `a name that isn't only letters, digits and hyphens is the same as before`() {
        assertEquals("my_mint.example", spendDomain("My_Mint.example:8443"))
        assertEquals("xn--bcher-kva.example", spendDomain("user@BÜCHER.example.:443"))
    }

    @Test
    fun `an IPv6 host keeps its address, without the port`() {
        assertEquals("[::1]", spendDomain("[::1]:3338"))
        assertEquals("[::1]", spendDomain("[::1]"))
    }

    @Test
    fun `derivation hashes the same string, so the spellings of one host share a root`() {
        val seed = ByteArray(32) { 7 }
        val q = { host: String -> ServiceRoot.fromSeed(seed, host).account(0).walletKey(0).xOnlyPublicKey() }
        assertEquals(q("mint.example"), q("user@Mint.Example.:443"))
        assertEquals(q("xn--bcher-kva.example"), q("Bücher.example"))
        assertNotEquals(q("mint.example"), q("other.example"))
    }
}
