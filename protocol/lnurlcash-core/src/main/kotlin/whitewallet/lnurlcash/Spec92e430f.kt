package whitewallet.lnurlcash

import fr.acinq.bitcoin.ByteVector32

/**
 * LUD-25/26 at 92e430f, the revision before the pinned one, as far as this module still reads it (protocol/SPEC.md, "Still read the old
 * way"): mints that follow it (lnurl-mint 0.13.1) sign certificates without a time, and notes stored before carry them. The only code that
 * knows its forms: to stop reading 92e430f, delete this object and follow the compiler.
 */
public object Spec92e430f {
    /** A `cs1` payload of 92e430f: `r || s || recovery-id`, without fd80cdd's `u32 t`. */
    public const val CERTIFICATE_SIZE: Int = 65

    /** The message a 92e430f certificate signs: it ends at `hex(Q)`, where fd80cdd's goes on with `":" || t`. */
    public fun certificateMessage(domain: String, amountMsat: Long, q: ByteVector32): String = "LNURLcash:$domain:$amountMsat:${q.toHex()}"
}
