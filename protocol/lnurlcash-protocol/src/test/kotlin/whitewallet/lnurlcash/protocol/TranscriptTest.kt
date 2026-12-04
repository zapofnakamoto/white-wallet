@file:OptIn(RevealsNoteSecret::class)

package whitewallet.lnurlcash.protocol

import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.PublicKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import whitewallet.lnurl.Lnurl
import whitewallet.lnurl.LnurlResponse
import whitewallet.lnurlcash.Certificates
import whitewallet.lnurlcash.Cp1
import whitewallet.lnurlcash.Cs1
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.Spend
import whitewallet.testkit.Vectors
import whitewallet.testkit.obj
import whitewallet.testkit.objects
import whitewallet.testkit.str
import whitewallet.testkit.strOrNull

/**
 * LUD-25's transcript at fd80cdd, every request as this wallet builds it and every answer through the parser the wallet reads it with: a
 * mint answering 0 for a burned or pending note, `unknown note`, timed certificates, a melt's `verify`, a replayed success.
 */
class TranscriptTest {
    private val vectors = Vectors.spec("25-vectors.json")
    private val mintPubkey = PublicKey.fromHex(vectors.obj("certificates").str("mintPubkey"))
    private val domain = "mint.example"
    private val withdrawUrl = "https://mint.example/w"
    private val callback = "https://mint.example/w/cb"

    /** A preimage for the transcript's `<preimage>` placeholder: any 32 bytes. */
    private val preimage = "11".repeat(32)

    @Test
    fun `every step reads as the transcript says`() {
        var verifyUrl: String? = null
        var steps = 0
        for (step in vectors.obj("transcripts").objects("steps")) {
            // `<pr>` stands for any invoice: a plain token keeps the URL parseable.
            val request = step.strOrNull("request")?.removePrefix("GET ")?.replace("<pr>", "lnbcrt1invoice") ?: continue
            val body = step.obj("response").toString().replace("<preimage>", preimage)
            val response = assertNotNull(LnurlResponse.parse(body), body)
            when {
                request.endsWith("/.well-known/lnurlp/mint") -> mintPayRequest(response)
                request == "<verify>" -> verify(response, request = assertNotNull(verifyUrl))
                request.startsWith("$withdrawUrl?") -> lookup(request, response)
                request.startsWith("$callback?") -> mutation(request, body)?.let { verifyUrl = it }
                else -> error("unexpected request $request")
            }
            steps++
        }
        assertEquals(15, steps)
    }

    private fun mintPayRequest(response: LnurlResponse) {
        val pay = MintingPayRequest.from(response)
        assertEquals(withdrawUrl, pay.withdrawUrl)
        assertEquals(MintFee(1000, 0), pay.fee)
        assertEquals(mintPubkey, pay.mintPubkey, "fd80cdd puts the key on the mint payRequest too")
    }

    private fun lookup(request: String, response: LnurlResponse) {
        val params = Lnurl.queryParams(request).toMap()
        val k1 = params["k1"]
        val q = k1?.let { assertNotNull(Spend.parse(it)).q } ?: assertNotNull(Cp1.decode(assertNotNull(params["p"])))
        if (k1 == null) assertEquals(request, Requests.lookup(withdrawUrl, q))
        val raw = response.raw
        if (raw["status"]?.toString() == "\"ERROR\"") {
            val e = assertFailsWith<NoteLookupError> { NoteInfo.from(response, k1) }
            assertEquals(RejectionKind.NoteUnknown, e.kind, "a key the mint never credited")
            assertEquals(false, e.burnedOrPending)
            return
        }
        if (raw["maxWithdrawable"].toString() == "0") {
            val e = assertFailsWith<NoteLookupError> { NoteInfo.from(response, k1) }
            assertTrue(e.burnedOrPending, "burned or pending answers 0")
            assertEquals(mintPubkey, e.mintPubkey)
            return
        }
        val info = NoteInfo.from(response, k1)
        assertEquals(callback, info.callback)
        assertEquals(mintPubkey, info.mintPubkey)
        assertEquals("https://mint.example/.well-known/lnurlp/mint", info.payLink)
        val certificate = assertNotNull(info.certificate)
        assertEquals(info.maxWithdrawableMsat, certificate.amountMsat)
        assertCertifies(certificate, q)
    }

    /** Returns the melt's `verify` URL, if it was one. */
    private fun mutation(request: String, body: String): String? {
        val params = Lnurl.queryParams(request)
        val k1s = params.filter { it.first == "k1" }.map { it.second }
        val p1 = params.firstOrNull { it.first == "p1" }?.second?.let { assertNotNull(Cp1.decode(it)) }
        val p2 = params.firstOrNull { it.first == "p2" }?.second?.let { assertNotNull(Cp1.decode(it)) }
        val amount = params.firstOrNull { it.first == "amount" }?.second?.toLong()
        val pr = params.firstOrNull { it.first == "pr" }?.second
        val type =
            when {
                pr != null -> MutationType.Melt.also { assertEquals(request, Requests.melt(callback, k1s.single(), pr)) }
                p2 != null ->
                    MutationType.Split.also {
                        assertTrue(Requests.isWholeSats(assertNotNull(amount)))
                        assertEquals(request, Requests.split(callback, k1s, amount, assertNotNull(p1), p2))
                    }
                k1s.size > 1 -> MutationType.Merge.also { assertEquals(request, Requests.merge(callback, k1s, assertNotNull(p1))) }
                else -> MutationType.Rotate.also { assertEquals(request, Requests.rotate(callback, k1s.single(), assertNotNull(p1))) }
            }
        return when (val outcome = MutationClassifier.classify(type, HttpResult.Response(200, body))) {
            is MutationOutcome.Confirmed -> {
                if (type == MutationType.Melt) {
                    assertNull(outcome.certificate)
                    return assertNotNull(outcome.verifyUrl(), "a melt's OK carries verify")
                }
                val c = assertNotNull(Cs1.decode(assertNotNull(outcome.certificate)))
                assertCertifies(c, assertNotNull(p1))
                if (type == MutationType.Split) {
                    assertEquals(amount, c.amountMsat)
                    assertCertifies(assertNotNull(Cs1.decode(assertNotNull(outcome.changeCertificate))), assertNotNull(p2))
                }
                null
            }
            is MutationOutcome.Rejected -> {
                assertTrue(outcome.kind == RejectionKind.Pending || outcome.kind == RejectionKind.AlreadyInUse, "$outcome")
                null
            }
            is MutationOutcome.Unverifiable,
            is MutationOutcome.Ambiguous -> error("unexpected $outcome for $request")
        }
    }

    private fun verify(response: LnurlResponse, request: String) {
        assertEquals("<verify>", request)
        val answer = VerifyAnswer.from(response)
        assertEquals(answer.settled, answer.preimage != null)
        if (answer.settled) assertEquals(ByteVector32(preimage), answer.preimage)
    }

    private fun assertCertifies(certificate: Cs1, q: ByteVector32) {
        assertNotNull(certificate.signedAt, "fd80cdd certificates carry t")
        assertTrue(Certificates.verify(certificate, domain, q, mintPubkey), "certificate for ${q.toHex()}")
    }
}
