package whitewallet.lnurlcash

import fr.acinq.bitcoin.ByteVector
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.Crypto
import fr.acinq.bitcoin.OP_1
import fr.acinq.bitcoin.OP_PUSHDATA
import fr.acinq.bitcoin.OutPoint
import fr.acinq.bitcoin.Satoshi
import fr.acinq.bitcoin.SigHash
import fr.acinq.bitcoin.Transaction
import fr.acinq.bitcoin.TxHash
import fr.acinq.bitcoin.TxIn
import fr.acinq.bitcoin.TxOut
import java.net.IDN
import java.util.Locale

/** The fixed, never-broadcast transaction every note is spent from (LUD-25 "The canonical spend transaction"). */
public object CanonicalSpend {
    public const val DEFAULT_SEQUENCE: Long = 0xffffffffL

    /** `tagged_hash("LNURLcash/mint", domain)`, used as the prevout txid in serialized byte order. */
    public fun prevoutHash(domain: String): ByteVector32 = Crypto.taggedHash(domain.lowercase().encodeToByteArray(), "LNURLcash/mint")

    public fun transaction(domain: String, lockTime: Long = 0, sequence: Long = DEFAULT_SEQUENCE): Transaction =
        Transaction(
            version = 2,
            txIn = listOf(TxIn(OutPoint(TxHash(prevoutHash(domain)), 0), ByteVector.empty, sequence)),
            txOut = listOf(TxOut(Satoshi(0), ByteVector.empty)),
            lockTime = lockTime,
        )

    /** The spent output `(OP_1 <Q>, 0)`. */
    public fun spentOutput(q: ByteVector32): TxOut = TxOut(Satoshi(0), listOf(OP_1, OP_PUSHDATA(q)))

    /** BIP-341 key-path sighash (SIGHASH_DEFAULT) that a `ck1` signs. */
    public fun keyPathSighash(domain: String, q: ByteVector32): ByteVector32 =
        transaction(domain).hashForSigningTaprootKeyPath(0, listOf(spentOutput(q)), SigHash.SIGHASH_DEFAULT)
}

/**
 * The domain a spend, a certificate and derivation (LUD-26, [ServiceRoot]) commit to, from a host as stored (a URL's authority):
 * lowercased, in A-label (punycode) form, without userinfo, port or trailing dot (LUD-25 at fd80cdd). An IPv6 host keeps its brackets.
 */
public fun spendDomain(host: String): String {
    val authority = host.substringAfterLast('@')
    val name = if (authority.startsWith('[')) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    val bare = name.removeSuffix(".")
    // Letters, digits and hyphens only (STD3): a fullwidth / ? # @ or : would turn into the ASCII one. A name that isn't so stays as it is.
    val ascii = runCatching { IDN.toASCII(bare, IDN.ALLOW_UNASSIGNED or IDN.USE_STD3_ASCII_RULES) }.getOrDefault(bare)
    return ascii.lowercase(Locale.ROOT)
}
