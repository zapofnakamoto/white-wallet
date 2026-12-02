package whitewallet.lnurlcash.protocol

/**
 * The answers of LUD-25 at 92e430f, the revision before the pinned one, that this module still reads (protocol/SPEC.md, "Still read the old
 * way"): lnurl-mint 0.13.1 and mints like it follow it. The only code that knows them: to stop reading 92e430f, delete this object and
 * [whitewallet.lnurlcash.Spec92e430f], and follow the compiler.
 *
 * Read without code of their own, as fields that may be missing: a mint payRequest without `mintPubkey` ([MintingPayRequest.mintPubkey]), a
 * lookup without `payLink` ([NoteInfo.payLink]).
 */
public object Answers92e430f {
    /**
     * A lookup answered `already in use`: at 92e430f, a burned note (fd80cdd answers it worth 0 instead, and keeps `already in use` for the
     * callback).
     */
    public fun burnedAtLookup(kind: RejectionKind): Boolean = kind == RejectionKind.AlreadyInUse
}
