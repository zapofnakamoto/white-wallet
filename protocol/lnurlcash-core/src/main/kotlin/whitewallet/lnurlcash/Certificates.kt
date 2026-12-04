package whitewallet.lnurlcash

import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.ByteVector64
import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.bitcoin.PublicKey

/**
 * `cs1` certificates: recoverable ECDSA by the service's `mintPubkey`, as LUD-13 signs, over the mint's domain, the amount and `Q`, so a
 * certificate never vouches for a note at another mint; since fd80cdd also over `t`, the time it was signed. A certificate is checked
 * against the message of its own form ([Cs1.signedAt]).
 */
public object Certificates {
    /** The signed message: fd80cdd's, ending in `":" || t` ([signedAt]); without a time, 92e430f's ([Spec92e430f.certificateMessage]). */
    public fun message(domain: String, amountMsat: Long, q: ByteVector32, signedAt: Long? = null): String =
        if (signedAt == null) Spec92e430f.certificateMessage(domain, amountMsat, q)
        else "LNURLcash:$domain:$amountMsat:${q.toHex()}:$signedAt"

    public fun digest(message: String): ByteArray = Crypto.sha256(Crypto.sha256("Lightning Signed Message:$message".encodeToByteArray()))

    /** True if [certificate] recovers to [mintPubkey] for note [q] at [domain] and the certificate's own amount. */
    public fun verify(certificate: Cs1, domain: String, q: ByteVector32, mintPubkey: PublicKey): Boolean =
        verifyMessage(certificate, message(domain, certificate.amountMsat, q, certificate.signedAt), mintPubkey)

    /**
     * Signs a certificate, at [signedAt] (fd80cdd) or without a time (92e430f). Wallets never do this; it exists for the fake service used
     * in tests.
     */
    public fun sign(domain: String, amountMsat: Long, q: ByteVector32, mintKey: PrivateKey, signedAt: Long? = null): Cs1 =
        signMessage(amountMsat, message(domain, amountMsat, q, signedAt), mintKey).copy(signedAt = signedAt)

    internal fun verifyMessage(certificate: Cs1, message: String, mintPubkey: PublicKey): Boolean {
        val sig = certificate.signature.toByteArray()
        val recid = sig[64].toInt()
        if (recid !in 0..3) return false
        return runCatching { Crypto.recoverPublicKey(ByteVector64(sig.copyOfRange(0, 64)), digest(message), recid) }.getOrNull() ==
            mintPubkey
    }

    internal fun signMessage(amountMsat: Long, message: String, mintKey: PrivateKey): Cs1 {
        val digest = digest(message)
        val compact = Crypto.sign(digest, mintKey)
        val recid = (0..3).first { runCatching { Crypto.recoverPublicKey(compact, digest, it) }.getOrNull() == mintKey.publicKey() }
        return Cs1(amountMsat, ByteVector(compact.toByteArray() + recid.toByte()))
    }
}
