# Protocol spec tracking

The `protocol/*` modules implement LNURLcash, which is still a **draft**. This file pins exactly which text and vectors they target.

The wallet reads two revisions at once: the pin `fd80cdd`, and `92e430f` before it, which the reference mint lnurl-mint 0.13.1 follows and whose certificates notes stored before carry. Each difference is told apart on the wire (a size, a missing field, an answer worth 0); where one rule holds under both, it is used for every mint. What is still read the 92e430f way is listed below ("Still read the old way"); in code it lives in `Spec92e430f` (`lnurlcash-core`) and `Answers92e430f` (`lnurlcash-protocol`), and goes by deleting them. Tests of the old revision's vectors are named `92e430f - …`.

## Pinned sources

| Source | Commit | Vendored at |
|---|---|---|
| LUD-25/26 draft, [lnurl/luds#301](https://github.com/lnurl/luds/pull/301) | `fd80cdda1e51a673408eeea51410bd7074735012` (PR head since 2026-11-16) | `lnurlcash-testkit/src/main/resources/vectors/spec/` (`25.md`, `26.md`, `25-vectors.json`, `26-vectors.json`) |
| [lnurlcash-conformance](https://github.com/lnurlcash/lnurlcash-conformance) (MIT) | `18fa0e4800824dd82768143ebeb622cdcef46a82` (v0.17.0) | `lnurlcash-testkit/src/main/resources/vectors/conformance/` |
| Mock mint (`dev/conformance.sh` checks it out in `.conformance/`) | `18fa0e4800824dd82768143ebeb622cdcef46a82` (v0.17.0) | The conformance commit above. It has no internal transfer, so transfers are tested on regtest only |
| Still read: LUD-25/26 draft `92e430f` | `92e430f686ee5bed6010282a185aa31fe4f76dd4` (PR head on 2026-11-05) | `vectors/spec-92e430f/` |
| Still read: lnurlcash-conformance for `92e430f` | `571833bf992b97107c14259770b077bc2a4161a0` (v0.16.2) | `vectors/conformance-92e430f/` (the files whose old form the tests still read: `part2`, `responses`, `pay-request`, `withdraw-info`, `fees`) |

The `25-vectors.json` and `26-vectors.json` at `fd80cdd` are identical to the conformance suite's `tools/luds/` copies at `18fa0e4`, as those at `92e430f` are to `571833b`'s.

## Still read the old way

What the wallet still reads as `92e430f` has it, and why. All of it goes once lnurl-mint and the brands' mints follow `fd80cdd`, and the last stored 65-byte certificate is replaced (a lookup or a mutation at an `fd80cdd` mint brings a new one).

| `92e430f` | `fd80cdd` | Read where | Why it is still read |
|---|---|---|---|
| `cs1` of 65 bytes (`r ‖ s ‖ recovery-id`) over `LNURLcash:<domain>:<amount>:<hex(Q)>` | 69 bytes, `‖ u32 t`, message `… ‖ ":" ‖ t` | `Spec92e430f`, `Cs1.decode` (by size), `Certificates.message` | lnurl-mint 0.13.1 signs so, and notes stored before carry such certificates |
| A lookup of a burned note answers `already in use`, of a pending one `pending` | Both answered as a `withdrawRequest` worth 0 | `Answers92e430f.burnedAtLookup`, `NoteLookupError.burned`, `RejectionKind.Pending` | lnurl-mint 0.13.1 answers so |
| A mint payRequest without `mintPubkey` | Required there | `MintingPayRequest.mintPubkey` (null), `LnurlcashClient.mintKey` (then the key from the discovery, asked only then) | lnurl-mint 0.13.1 publishes the key only in its withdraw discovery |
| A note lookup without `payLink` | Required | `NoteInfo.payLink` (null) | lnurl-mint 0.13.1 sends none; the wallet tells a note from a voucher by its `k1` anyway |
| Free reasons for an unknown or burned note (lnurl-mint's sentences) | `unknown note`, `already in use` exactly | `RejectionKind.fromReason` | lnurl-mint 0.13.1's wording. Matching is loose (any case, optional full stop) until the spec is final |

One rule for both, chosen so it holds under each:

| Topic | `92e430f` | `fd80cdd` | What the wallet does for every mint |
|---|---|---|---|
| Spend domain (derivation, `ck1`, certificates) | "full domain name, lowercased" | `withdrawLink` host in A-label form, without port, userinfo or trailing dot | `fd80cdd`'s (`spendDomain`). Identical for every plain host; a host with a trailing dot or userinfo never worked at a real mint, a Unicode one never parsed |
| A split's `amount` | any msat | whole sats | Only whole sats: an invoice whose amount isn't is paid only by a note or merge worth exactly that (`PayPlanner`), a brand strategy's split for another amount is skipped, split limits are whole sats |
| The note a mint payment yields | credited in msat, the percentage rounded in the payer's favour | rounded down to whole sats | Estimated as `fd80cdd` credits (never above `92e430f`'s, by under a sat); only ever an estimate: the note is worth what the mint credits |
| `base_fee_msat` not a multiple of 1000 | a fee in msat | a mint MUST NOT; conformance v0.17.0 reads such a base as an unknown fee | Read as written, in msat: it only shapes an estimate |
| A 65-byte `cs1` | the only form | conformance v0.17.0 has wallets refuse it | Read (see above) |

## Tested against a real mint

The `Regtest*Test` classes in `core/wallet` run against **`lnurlcash/lnurl-mint`** (the reference mint) on regtest Lightning (`dev/regtest`), with `just test-regtest`, on **0.13.1**, which follows **`92e430f`**: regtest is where the old revision is tested on a real mint. The new one is tested against the conformance mock mint at v0.17.0 (every `MockMint` test, `fd80cdd` by default) and on the emulator against an `fd80cdd` mint. Tests whose melts must settle start the mock with `MockMint.SETTLES_MELTS_BY_LOOKUP` (92e430f's lookup answers), because the mock's `verify` answers a preimage of its own rather than the invoice's, which the wallet refuses as proof. Regtest covers:
- address registration, one share per address (`RegtestSharesTest`)
- the address fee: holding a name, paying for it, going on without (`RegtestAddressFeeTest`)
- internal transfers through the payee's pay callback
- several accounts on one recovery phrase (`RegtestWalletAccountsTest`)
- auto-mint discovery
- claiming a bearer note (hex preimage `k1`)
- split, merge and move with the mint's fees
- a melt keeps the mint's LUD-21 `verify` link, which answers not settled while the payment is held and settled once paid, with the invoice's preimage when the mint's node gives it (0.13.1 leaves it out for some melts; settled alone counts as paid) (`RegtestPayTest`); settling a melt through it when a lookup answers 0 is unit-tested (`ZeroValueLookupTest`), as 0.13.1 never answers 0
- merge refunds: merging 3 notes (999 + 999 + 1,999 sats, each after the 1-sat mint fee) yielded 3,999 sats, so the mint refunded (n−1) × base fee as LUD-25 "Mint fees" specifies (`RegtestPolicyTest`)

## Which conformance files are used

| File | Used by | Notes |
|---|---|---|
| `part2.json` | `lnurlcash-core` | Derivation, domain-bound `ck1`, certificates, address proofs, encodings. The 65-byte `cs1` case is read as `92e430f`'s form, not refused |
| `bech32.json`, `input-resolution.json` | `lnurl`, `lnurlcash-protocol` | `note` cases checked for accept/reject only (they predate `ck1` k1s) |
| `responses.json` | `lnurlcash-protocol` | Cases modelling a legacy hash output with a bare OK are skipped, because this wallet always names `cp1` outputs. `already in use` at the callback is `RejectionKind.AlreadyInUse`, which the wallet resolves by looking its inputs up |
| `pay-request.json`, `withdraw-info.json` | `lnurlcash-protocol` | A payRequest without `mintPubkey` and a lookup without `payLink` are read (`92e430f`); a lookup worth 0 is a burned or pending note |
| `fees.json` | `lnurlcash-protocol` | `Mint fees: 500,0` is read as a 500 msat base, not an unknown fee; `grossUp` is not used (the wallet never grosses up) |
| mock mint (`mock-mint/`) | `lnurlcash-client` integration tests | Runs once `dev/conformance.sh` has prepared the suite in `.conformance/` |
| `cash-derivation.json`, `callbacks.json`, `note-url.json`, `retried-mutation.json`, `lifecycle.json` | not used | Requests and their answers are checked against LUD-25's own transcript instead (`TranscriptTest`) |

## Requirements the wallet relies on

| Requirement (LUD-25/26) | Covered by |
|---|---|
| `cp1`/`ck1`/`cx1`/`cs1` are bech32m with no length limit; wrong HRP, length, checksum or mixed case are rejected | `ConformancePart2Test.encodings` |
| A `cp1` must be a curve x coordinate | `Cp1.decode` (`isValidXOnly`), `ConformancePart2Test.encodings` |
| `ck1` signs the BIP-341 key-path sighash of the canonical spend transaction for the domain, zero `aux_rand` | `SpecVectorsTest.key path spend`, `ConformancePart2Test.branches` |
| A `ck1` fails at any other domain | `SpecVectorsTest.key path spend` |
| Spend domain is the `withdrawLink` host lowercased, in A-label form, without port, userinfo or trailing dot; derivation hashes the same string | `ProtocolVectorsTest.a withdrawLink's spend domain`, `SpendDomainTest`, `ConformancePart2Test.branches` (`localhost:3338`) |
| Bearer note `Q` from `h`, both short forms, full `cw1` | `SpecVectorsTest.bearer note` |
| `cs1` = recoverable ECDSA over the domain-bound message, amount in the HRP, `t` in the payload and the message; `92e430f`'s 65-byte form without `t` still read | `SpecVectorsTest.certificates`, `ConformancePart2Test.certificates` (both revisions), `MalformedCertificateTest`, `MintCertificates`, `NotesTest.a split's outputs carry their certified amounts at once…` |
| A sender fetches a fresh certificate before a handover | `NoteToolsTest.a whole note handed out carries the certificate of the mint's answer just before` |
| A timelocked note: `Q` from its control block, the script refuses a time before `T` | `SpecVectorsTest.a timelocked note` |
| BIP-386 descriptors name the paths derivation takes | `SpecVectorsTest.descriptors name the paths derivation takes` |
| `mintPubkey` on the mint payRequest, else on the withdraw discovery (asked only if the payRequest names none); the wallet refuses a mint without a valid one | `MintKeyTest`, `ProtocolVectorsTest.minting pay requests` |
| A split's `amount` is whole sats; the mint credits `value_in + (#in − #out) × base_fee_msat` | `ProtocolVectorsTest.fd80cdd fees`, `PayPlannerTest`, `NotesTest` |
| Every operation of LUD-25's transcript, as built and as read | `TranscriptTest` |
| LUD-26 derivation: root from the domain without port, accounts `S/a'`, wallet `S/a'/0/i`, change `S/a'/1/i`, shares `S/a'/2/n'/i`; watch-only from a 65-byte `cx1` | `SpecVectorsTest.derivation`, `ConformancePart2Test.branches`, `NoteKeysTest` |
| Registration proof: Schnorr by the share's key; an update carries `sig` by the key on file and `newsig` by the new share | `SpecVectorsTest.registration proofs`, `ConformancePart2Test.address proofs`, `RegtestSharesTest` |
| A mint may charge for an address: POST answers `pr` and holds the name, unpublished, until paid | `RegtestAddressFeeTest` |
| An internal transfer spends a note of the exact amount to the payee's pay callback with `amount` and `k1`; the spend goes only to the mint's own origin. The wallet sends only `ck1`, never `cw1` or a bearer preimage ("Deliberately left out" in docs/DEVELOPMENT.md) | `SecretGateTest`, `RegtestE2ETest`, `RegtestRecoveryTest`, `RegtestTimelockTest` |
| Minting payRequest needs `withdrawLink` and `commentAllowed` ≥ 64 | `ProtocolVectorsTest.minting pay requests` |
| Informational response must echo the queried `k1`; a `mintPubkey`, if there, must be a valid key (parsing only: the wallet never sends `?k1=` there) | `ProtocolVectorsTest.note info` |
| Outputs are wallet-generated `p1`/`p2`; the service never generates a secret | `Requests` (no API exists to accept one) |
| Only a parsed `ERROR` is a rejection; transport failures and unconfirming bodies are ambiguous | `ProtocolVectorsTest.mutation responses are classified` |
| A `cp1` output confirmed without its certificate landed (unverifiable, not failed) | `ProtocolVectorsTest.a bare OK for a cp1 rotate is unverifiable but landed` |
| No transport retries; a byte-identical rotate/split/merge replay returns the original success; a melt is never replayed | `ClientTest`, `MockMintIntegrationTest.a dropped connection...` |
| `already in use` for an outstanding `p1` | `MockMintIntegrationTest.credit, look up, and rotate...` |
| A lookup answering `maxWithdrawable` 0 is a burned or pending note, never a note worth 0 | `ProtocolVectorsTest.a zero value answer is burned or pending, at k1 and at p`, `TranscriptTest` |
| A scan rate-limited with `rate limited` retries: a scan the user waits for waits and asks that key again; a refresh asks on the next one | `RateLimitedScanTest` |
| `unknown note` is a note the mint never credited: an unused key in a scan. Reasons match whole, in any case, with or without one full stop at the end (until the spec is final) | `RejectionKindTest`, `TranscriptTest` |

## Known deviations between implementations

| Topic | Spec / conformance | Python reference mint (`mint.lnurlcash.com`) | What this wallet does |
|---|---|---|---|
| Registration endpoint | Not specified | `POST /p/<username>?cx1=&sig=` (same on lnurl-mint-rust) | Uses that endpoint |
| Registration proof | Schnorr, domain-bound, always required | Same in the current code (`lnurl_mint/router.py` at `b2e3500`). Its README still says a fresh claim needs no proof; that is outdated | Sends the spec Schnorr proof. Unregister: `DELETE /p/<username>?sig=` with the `unregister` proof (accepted by lnurl-mint, see `RegtestMultiAddressTest`); the lookup afterwards decides. Overwrite is not implemented |
| Checking a note | Both the informational GET with `?k1=` and "Checking a note without exposing it" with `?p=` (line 194); neither is preferred | Answers both | Checks every note by `?p=` only; a spend goes out only at the callback, in the mutation that spends it (`SpendGuard`, `SecretGate`). One exception: a link its service doesn't answer for as a note is shown to that service with `?k1=` (`LnurlcashClient.withdrawLink`) once the user agreed to receive it over Lightning |
| Callback host | Any URL the informational response names | Its own host | Sends a spend only to a callback on the withdraw URL's scheme, host and port (`SecretGate`); otherwise nothing is sent |
| A withdrawRequest without `mintPubkey` | `fd80cdd`: a mint MUST publish it, and a wallet refuses a withdrawRequest without one (`withdraw-info.json` rejects it) | Always publishes it | Parses it, but uses no such mint: it is never added, and a note from one is always received over Lightning into a mint of the account (`RegtestWithdrawLinksTest`). A mint whose key was pinned and is now missing counts as a changed key |
| Links that aren't a note this wallet keeps at their mint | A melt is LUD-03's callback with `k1` and `pr`; any LNURL-withdraw link works the same way | — | Received over Lightning into a mint of the account: an invoice of that mint, to a key of the account, journaled like any invoice, goes with the link's `k1` to its callback on the link's own origin, never to a mint whose key is pinned, which is never shown the link either: a note there that isn't answered for as a note waits as if its mint were unreachable (`LinkWithdrawer`, `KeyLookup`, `SecretGate.releaseLink`, `RegtestWithdrawLinksTest`). A note is melted whole; a link with a range pays as much as the mint takes |
| `lnurlcash-kotlin` 0.1.1 | — | — | Not used. It signs `ck1` over `sha256("LNURLcash")` and omits the domain from proofs (an older draft) |

## How the wallet confirms a username

The registration response alone is not trusted. Before registering, and again afterwards, the wallet looks the name up at `/.well-known/lnurlp/<name>`:

| Lookup result | Meaning |
|---|---|
| `{"status":"ERROR"}` (e.g. `Unknown user.`) | The name is free, or held unpaid by someone |
| payRequest | Registered. It is ours if the mint takes our proof for one of our shares, tried by a PUT of that same share: `cx1 already used` is the holder's answer, `Invalid ownership signature.` anyone else's, and nothing is changed either way |
| payRequest, PUT says `unknown user` | One of the mint's own names (`mint`, `_`): published, yet no registration. Counts as unverifiable, so as taken before a claim |
| payRequest, recorded on no share yet | Ours until it has moved, unconfirmed: asking would move it |

A POST for a name someone else holds is an overwrite attempt, which the reference mint answers with `Invalid ownership signature.` The pre-check avoids sending it at all.

## Updating to a new spec revision

1. Re-vendor `spec/` from the new PR head and `conformance/` from the conformance repo, and update the commits above. If mints still follow the revision before, keep its vectors as a second set (`spec-<sha>/`, `conformance-<sha>/`, `SpecRevision`), its readings behind one door (`Spec<sha>`, `Answers<sha>`) and listed under "Still read the old way".
2. Run `just test` (`dev/conformance.sh` moves `.conformance/` to the new commit), and fix what fails.
3. Update the tables in this file.
