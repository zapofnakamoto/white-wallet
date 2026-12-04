@file:OptIn(RevealsNoteSecret::class)

package whitewallet.lnurlcash

import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.DeterministicWallet
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.bitcoin.PublicKey
import fr.acinq.secp256k1.Hex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import whitewallet.testkit.SpecRevision
import whitewallet.testkit.Vectors
import whitewallet.testkit.arr
import whitewallet.testkit.long
import whitewallet.testkit.longOrNull
import whitewallet.testkit.obj
import whitewallet.testkit.objects
import whitewallet.testkit.str

/** LUD-25/26 vectors published in the spec PR itself: the pinned revision, and as `92e430f - …` the one before it. */
class SpecVectorsTest {
    private val lud25 = Vectors.spec("25-vectors.json")
    private val lud26 = Vectors.spec("26-vectors.json")
    private val lud25At92e430f = Vectors.spec("25-vectors.json", SpecRevision.R92e430f)

    @Test fun `key path spend`() = keyPathSpend(lud25)

    private fun keyPathSpend(vectors: JsonObject) {
        val v = vectors.obj("key_path_spend")
        val sk = PrivateKey.fromHex(v.str("sk"))
        val q = ByteVector32(v.str("Q"))
        assertEquals(q, sk.xOnlyPublicKey().value)
        assertEquals(v.str("cp1"), Cp1.encode(q))
        assertEquals(v.str("prevout_txid"), CanonicalSpend.prevoutHash(v.str("domain")).toHex())
        assertEquals(v.str("spent_script_pubkey"), CanonicalSpend.spentOutput(q).publicKeyScript.toHex())
        assertEquals(v.str("sighash"), CanonicalSpend.keyPathSighash(v.str("domain"), q).toHex())

        val spend = Spend.keyPath(sk, v.str("domain"))
        assertEquals(v.str("sig"), spend.signature.toHex())
        assertEquals(v.str("ck1"), spend.k1)

        val parsed = assertIs<Spend.KeyPath>(Spend.parse(v.str("ck1")))
        assertTrue(parsed.verify("mint.example"))
        assertFalse(parsed.verify("other.example"), "a ck1 must fail at any other domain")
    }

    @Test fun certificates() = certificates(lud25)

    @Test fun `92e430f - certificates`() = certificates(lud25At92e430f)

    /** `cs1` cases: fd80cdd's carry `t`, 92e430f's don't; each verifies only against the message of its own form. */
    private fun certificates(vectors: JsonObject) {
        val v = vectors.obj("certificates")
        val mintKey = PrivateKey.fromHex(v.str("service_sk"))
        val mintPubkey = PublicKey.fromHex(v.str("mintPubkey"))
        assertEquals(mintPubkey, mintKey.publicKey())
        val q = ByteVector32(v.str("Q"))
        val domain = v.str("domain")
        for (c in v.objects("cases")) {
            val amount = c.long("amount_msat")
            val t = c.longOrNull("t")
            assertEquals(c.str("message"), Certificates.message(domain, amount, q, t))
            assertEquals(c.str("digest"), Hex.encode(Certificates.digest(c.str("message"))))
            val cs1 = assertNotNull(Cs1.decode(c.str("cs1")))
            assertEquals(amount, cs1.amountMsat)
            assertEquals(t, cs1.signedAt)
            assertEquals(c.str("signature"), cs1.signature.toHex())
            assertTrue(Certificates.verify(cs1, domain, q, mintPubkey))
            assertFalse(Certificates.verify(cs1.copy(amountMsat = amount + 1), domain, q, mintPubkey))
            assertFalse(Certificates.verify(cs1, "other.example", q, mintPubkey), "a certificate names one mint")
            if (t != null) {
                assertFalse(Certificates.verify(cs1.copy(signedAt = t + 1), domain, q, mintPubkey), "t is signed")
                assertFalse(Certificates.verify(cs1.copy(signedAt = null), domain, q, mintPubkey), "nor read without its t")
            } else {
                assertFalse(Certificates.verify(cs1.copy(signedAt = 1_800_000_000), domain, q, mintPubkey), "nor given a t")
            }
            assertEquals(c.str("cs1"), Certificates.sign(domain, amount, q, mintKey, t).encode())
        }
    }

    @Test fun `bearer note`() = bearerNoteCertified(lud25)

    @Test fun `92e430f - bearer note`() = bearerNoteCertified(lud25At92e430f)

    private fun bearerNoteCertified(vectors: JsonObject) {
        val v = vectors.obj("bearer_note")
        bearerNote(v)
        val cert = v.obj("certificate")
        val cs1 = assertNotNull(Cs1.decode(cert.str("cs1")))
        assertEquals(cert.longOrNull("t"), cs1.signedAt)
        val q = ByteVector32(v.str("Q"))
        val domain = vectors.obj("certificates").str("domain")
        assertEquals(cert.str("message"), Certificates.message(domain, cs1.amountMsat, q, cs1.signedAt))
        val mintPubkey = PublicKey.fromHex(vectors.obj("certificates").str("mintPubkey"))
        assertTrue(Certificates.verify(cs1, domain, q, mintPubkey))
    }

    private fun bearerNote(v: JsonObject) {
        val preimage = ByteVector32(v.str("preimage"))
        val h = ByteVector32(v.str("h"))
        assertEquals(h, BearerNote.hash(preimage))
        assertEquals(v.str("leaf"), BearerNote.leaf(h).toHex())
        assertEquals(v.str("tapleaf_hash"), BearerNote.tapleafHash(BearerNote.leaf(h)).toHex())
        assertEquals(v.str("H"), BearerNote.NUMS.toHex())
        val q = ByteVector32(v.str("Q"))
        assertEquals(q, BearerNote.q(h))
        assertEquals(v.str("control_block"), BearerNote.controlBlock(h).toHex())
        assertEquals(v.str("cp1"), Cp1.encode(q))
        assertEquals(q, BearerNote.parseOutput(v.str("h")), "cp1 short form")
        assertEquals(q, BearerNote.parseOutput(v.str("cp1")))
        assertEquals(v.str("cw1"), BearerNote.cw1(preimage).encode())

        val short = assertIs<Spend.Bearer>(Spend.parse(v.str("preimage")))
        assertEquals(q, short.q)
        val full = assertIs<Spend.Bearer>(Spend.parse(v.str("cw1")))
        assertEquals(preimage, full.preimage)
        assertEquals(v.str("cw1"), full.k1)
    }

    @Test
    fun derivation() {
        for (d in lud26.objects("derivation")) {
            val seed = Hex.decode(d.str("seed"))
            val domain = d.str("domain")
            assertEquals(d.str("cashHashingKey"), ServiceRoot.hashingKey(seed).toHex())
            assertEquals(d.arr("d").map { it.jsonPrimitive.long }, ServiceRoot.domainIndices(seed, domain))
            val root = ServiceRoot.fromSeed(seed, domain)
            for (a in d.objects("accounts")) {
                val account = root.account(a.long("account"))
                for (n in a.obj("wallet").objects("notes")) {
                    note(n, account.walletKey(n.long("i")))
                }
                for (n in a.obj("change").objects("notes")) {
                    note(n, account.changeKey(n.long("i")))
                }
                for (s in a.objects("shareable")) {
                    val share = account.share(s.long("share"))
                    assertEquals(s.str("p"), share.proofKey().value.toHex())
                    assertEquals(s.str("P").substring(2), share.xOnly.toHex())
                    assertEquals(s.str("cx1"), share.cx1())
                    val watchOnly = assertNotNull(Share.fromCx1(s.str("cx1")))
                    assertTrue(watchOnly.isWatchOnly)
                    assertEquals(s.str("cx1"), watchOnly.cx1())
                    for (n in s.objects("notes")) {
                        val i = n.long("i")
                        note(n, share.noteSecretKey(i))
                        assertEquals(n.str("Q"), share.notePubkey(i).toHex())
                        assertEquals(n.str("Q"), watchOnly.notePubkey(i).toHex(), "a cx1 derives its notes")
                    }
                    assertFailsWith<IllegalStateException> { watchOnly.noteSecretKey(0) }
                }
            }
        }
    }

    /** One listed note: its secret key, compressed `pk` (either parity), `Q` and `cp1`. */
    private fun note(n: JsonObject, sk: PrivateKey) {
        assertEquals(n.str("sk"), sk.value.toHex(), n.str("path"))
        assertEquals(n.str("pk"), sk.publicKey().toHex())
        assertEquals(n.str("Q"), sk.xOnlyPublicKey().value.toHex())
        assertEquals(n.str("cp1"), Cp1.encode(sk.xOnlyPublicKey().value))
    }

    @Test
    fun `a key path spend of a note whose key has odd y`() {
        val v = lud26.obj("key_path_spend")
        val d = lud26.objects("derivation")[0]
        val sk = ServiceRoot.fromSeed(Hex.decode(d.str("seed")), d.str("domain")).account(0).walletKey(0)
        assertEquals(v.str("sk"), sk.value.toHex())
        assertEquals(v.str("pk"), sk.publicKey().toHex())
        assertFalse(sk.publicKey().isEven())
        val spend = Spend.keyPath(sk, v.str("domain"))
        assertEquals(v.str("sig"), spend.signature.toHex())
        assertEquals(v.str("ck1"), spend.k1)
        assertTrue(assertIs<Spend.KeyPath>(Spend.parse(v.str("ck1"))).verify(v.str("domain")))
    }

    @Test
    fun `registration proofs`() {
        val r = lud26.obj("registration")
        val d = lud26.objects("derivation")[1]
        val account = ServiceRoot.fromSeed(Hex.decode(d.str("seed")), d.str("domain")).account(0)
        val (domain, username) = r.str("domain") to r.str("username")
        val (share0, share1) = account.share(0) to account.share(1)
        assertEquals(r.str("cx1"), share0.cx1())
        assertEquals(r.str("new_cx1"), share1.cx1())

        val register = r.obj("register")
        assertEquals(register.str("message"), AddressProof.registerMessage(domain, username, share0.cx1()))
        assertEquals(register.str("digest"), Hex.encode(Crypto.sha256(register.str("message").encodeToByteArray())))
        assertEquals(register.str("sig"), AddressProof.register(share0, domain, username))

        val (sig, newsig) = AddressProof.update(share0.proofKey(), share1, domain, username)
        val update = r.obj("update")
        assertEquals(update.obj("sig").str("message"), AddressProof.updateMessage(domain, username, share1.cx1()))
        assertEquals(update.obj("sig").str("sig"), sig)
        assertEquals(update.obj("newsig").str("message"), AddressProof.registerMessage(domain, username, share1.cx1()))
        assertEquals(update.obj("newsig").str("sig"), newsig)

        val unregister = r.obj("unregister")
        assertEquals(unregister.str("message"), AddressProof.unregisterMessage(domain, username))
        assertEquals(unregister.str("sig"), AddressProof.unregister(share1, domain, username))
    }

    @Test
    fun `a timelocked note`() {
        val v = lud25.obj("timelock_note")
        val q = ByteVector32(v.str("Q"))
        assertEquals(v.str("cp1"), Cp1.encode(q))
        for (s in v.objects("spends")) {
            val spend = assertIs<Spend.Script>(Spend.parse(s.str("cw1")))
            assertEquals(q, spend.q, "the control block names Q")
            assertEquals(s.long("locktime"), spend.cw1.lockTime)
            assertEquals(s.long("sequence"), spend.cw1.sequence)
            assertEquals(v.str("leaf"), spend.cw1.script.toHex())
            assertEquals(v.str("control_block"), spend.cw1.controlBlock.toHex())
            // The script's own check: a spend that claims T opens the note (the mint then weighs the claim against its clock), one that
            // claims an earlier time never does, whatever the clock.
            val opens = s.obj("expect").values.any { it.jsonPrimitive.content == "accepted" }
            assertEquals(opens, spend.verify(v.str("domain")), "locktime ${s.long("locktime")}")
            assertFalse(spend.verify("other.example"))
        }
    }

    @Test
    fun `descriptors name the paths derivation takes`() {
        for (d in lud26.objects("derivation")) {
            val indices = d.arr("d").map { it.jsonPrimitive.long }
            // `(d_i − 2^31)h` for a hardened step, as BIP-386 writes it.
            val root = "139h/" + indices.joinToString("/") { if (it >= 1L shl 31) "${it - (1L shl 31)}h" else "$it" }
            for (a in d.objects("accounts")) {
                for ((name, chain) in listOf("wallet" to 0, "change" to 1)) {
                    val descriptor = a.obj(name).str("descriptor")
                    assertTrue(descriptor.startsWith("rawtr(xprv"), descriptor)
                    assertEquals(
                        "/$root/${a.long("account")}h/$chain/*)",
                        descriptor.substring(descriptor.indexOf('/')).substringBefore('#'),
                    )
                }
                val seed = Hex.decode(d.str("seed"))
                for (s in a.objects("shareable")) {
                    val share = ServiceRoot.fromSeed(seed, d.str("domain")).account(a.long("account")).share(s.long("share"))
                    val xpub = s.str("descriptor").removePrefix("rawtr(").substringBefore("/*)")
                    assertEquals(s.str("cx1"), share.cx1())
                    val decoded = DeterministicWallet.ExtendedPublicKey.decode(xpub).second
                    assertEquals(share.xOnly, decoded.publicKey.xOnly().value, "the share's key, as an xpub of depth 0")
                    assertEquals(0, decoded.depth)
                }
            }
        }
    }

    @Test
    fun `bolt11 amounts`() {
        assertEquals("10n", Bolt11Amount.encode(1000))
        assertEquals("210u", Bolt11Amount.encode(21_000_000))
        assertEquals("1", Bolt11Amount.encode(100_000_000_000))
        assertEquals("15n", Bolt11Amount.encode(1500))
        assertEquals("10p", Bolt11Amount.encode(1))
        assertEquals(1500L, Bolt11Amount.decode("15n"))
        assertEquals(1L, Bolt11Amount.decode("10p"))
        assertEquals(null, Bolt11Amount.decode("15p"), "not a whole msat")
        assertEquals(null, Bolt11Amount.decode("010n"))
        assertEquals(null, Bolt11Amount.decode(""))
    }

    @Test
    fun `bolt11 amounts round-trip up to the largest msat`() {
        // Long.MAX_VALUE / 10 + 1 is 922337203685477581: the smallest msat whose pico-BTC amount overflows a Long.
        for (msat in listOf(Long.MAX_VALUE, Long.MAX_VALUE / 10 + 1, 922_337_203_685_477_581L, Long.MAX_VALUE - 1)) {
            assertEquals(msat, Bolt11Amount.decode(Bolt11Amount.encode(msat)), "$msat")
        }
        assertEquals("${Long.MAX_VALUE}0p", Bolt11Amount.encode(Long.MAX_VALUE))
        assertEquals(null, Bolt11Amount.decode("${Long.MAX_VALUE}1p"), "not a whole msat")
        assertEquals(null, Bolt11Amount.decode("${Long.MAX_VALUE}00p"), "more than a Long")
    }

    @Test
    fun `unknown script spends are identified but not treated as bearer notes`() {
        val preimage = ByteVector32(lud25.obj("bearer_note").str("preimage"))
        val cw1 = BearerNote.cw1(preimage)
        val timelocked = cw1.copy(lockTime = 1_700_000_000)
        val spend = assertIs<Spend.Script>(Spend.parse(timelocked.encode()))
        assertEquals(BearerNote.q(BearerNote.hash(preimage)), spend.q)
        val wrongWitness = cw1.copy(witness = listOf(ByteVector(ByteArray(32))))
        assertIs<Spend.Script>(Spend.parse(wrongWitness.encode()))
    }
}
