# To do

## First

Asked what to do next, take these first, in this order.

1. **Tor: SOCKS credentials, so wallets (and accounts) never share a circuit.** Through Tor each mint has circuits of
   its own (`IsolateDestAddr`, `KmpTorEngine`), and before another wallet is the one in use the wallet drops the
   connections kept open and asks Tor for a new identity, waiting for both (`Wallet.activate`,
   `Reachability.anotherWallet`). That is best effort: a request on its way keeps its connection, and Tor grants a
   new identity only every ten seconds or so, so around a wallet switch a mint both wallets use can still see them
   come the same way. Tor keeps apart whatever connects to its SOCKS port with
   different usernames and passwords (`IsolateSOCKSAuth`, on by default; kmp-tor needs nothing): a label per wallet
   and mint, or per account and mint, would separate them at all times. Open: OkHttp sends no SOCKS credentials and
   Java's `Authenticator` is one for the whole app and doesn't see the destination, so this needs a thread-local
   workaround or the app's own SOCKS5 socket factory (security-sensitive, to be tested against a real Tor);
   `LnurlcashClient` doesn't know which wallet a request is for (`Route.Socks` would carry the label, `Routes` would
   get the wallet), and its clients share one connection pool; whether to separate per wallet or per account. Best
   done with the starter's routing if that takes this part over. Deferred by the user on 2026-12-03, before
   feat/tor merged; put first by the user on 2026-12-04, after it merged. Since then the wallet also drops the
   connections and asks for a new identity when the only wallet is deleted, so one made or restored next starts
   apart; the limits above are unchanged.
2. **Paying the account's own address at another mint is refused, not offered as a move.** `Payer` returns
   `PayProblem.OwnAddress` for any of the account's own addresses (`Payer.kt`, before the destination), even when
   the money would come from another mint and the payment would work. Recognise that case (a new problem, e.g. own
   address on another mint) and hand it to Move: "This is your own address at <mint>. Move your money there
   instead?", opening Move with that mint chosen. Move shows the fees, records one move instead of a payment and a
   receipt, and keeps the collect rule (`moveTargets`: while collecting, money only moves home); where that rule
   refuses the mint, say why in Move's words. Own address on the mint the money is on: keep today's refusal.

Left open by the protocol hotfixes of 2026-11-15 (the note on them:
`docs/plans/2026-11-15-protocol-hotfixes-result.md`, untracked). Each fails safe today: no note is dropped or marked
spent on a guess.

3. **Address-proof refusals are matched by substring.** `RegistrationRejection.fromReason` (`LnurlcashClient.kt`)
   lowercases a mint's reason and looks for words in it (`"signature" in r`, `"cx1 already used" in r`, …), as
   `RejectionKind.fromReason` did before it was made exact. `AddressCheck.proveOwner` reads `Cx1AlreadyUsed` as "the
   address is ours". Match exactly: the spec's reasons and lnurl-mint's own sentences (read them from its source).
4. **`already in use` at a combine or renew can't tell a burned input.** Since LUD-25 at 92e430f a mutation refuses a
   burned input with `already in use`, the same reason as a `p1`/`p2` already used, which `NoteMutator` retries at
   the next index. Look the inputs up by `p` before retrying: a burned one is spent, not retried.
5. **A received note refused `already in use` waits a week.** `ReceivedNotes` looks a refused claim's note up only
   when the mint words it spent or unknown (`UnknownNotes.GONE`); refused `already in use`, it is retried for a week
   and archived instead of shown gone. Look it up there too.
6. **The Keys screen's scan doesn't stop on a refused key.** `KeyInspector` (Developer options → Keys) counts a
   `KeyProbe.Refused` key (`pending`, a spent note in a mint's own words, any other refusal) toward the gap, against
   LUD-26 "Recovery": any error but a note or `already in use` is asked again, never counted unused. It only advances
   the counter less. `IndexDiscovery` and `AddressScanner` stop there as they should.

## Later

Ideas and follow-ups noted for later. Not a plan: each item still needs its own design.

1. **Deleting a wallet loses its received links.** Settings → Wallets → Delete wallet removes every account of the
   wallet with its received notes (`Wallet.deleteActiveAccount`, `RoomWalletStore.deleteAccount`), pending or
   archived. The screen says the funds stay at the mint and "can only be recovered with the phrase", but a received
   link's spend (`ReceivedNote.k1`) is its only copy: the phrase can't bring it back, so whatever it still holds is
   lost. Removing one account is refused while it holds such links (`AccountUse.Money`, `AccountUse.ArchivedNotes`);
   deleting the wallet asks nothing about them. Open: refuse the delete until they are claimed or removed, or warn on
   the screen with their count and value and let the user go on. Found in the review of feat/withdraw-links,
   2026-11-13; older than that branch.
2. **A restore that survives a bad connection and a large wallet.** A restore looks keys up from key 0, several at a
   time (`scan.lookups.at.once`), and one lookup without an answer (dropped twice, a timeout, a rate limit, a proxy's error page) ends it: the
   account is removed and the next try starts at key 0 again. With Developer options → Network → Flaky, even an
   empty wallet's 60 or so lookups rarely all get through. A wallet that used tens of thousands of keys (Zap's
   single strategy uses new ones on every payment, combine and renew) needs as many lookups, which takes the better
   part of an hour, so one failure near the end throws it all away. Ideas: retry a key with growing waits instead of
   ending ("Waiting for the mint…", longer when rate limited); keep the account and save progress per purpose, so an
   interrupted restore goes on from the last confirmed key. Open: where progress lives, what the user sees, whether
   the wallet can be used meanwhile. A rate limit shows "Couldn't connect…" today. Asked for on 2026-10-31.
   Since 2026-11-11 a scan shows its progress (`ScanProgress`), and a mint added later or scanned again ("Scan for
   notes") keeps what it found and is marked unfinished (`Mint.scan`); only the first restore still removes the
   account on a failure, and no scan retries a key with waits.
3. **Accounts fully separate.** Each account has its own recovery phrase and should act like a wallet on another
   phone: within the active account, never look at another account's notes. Two places still do. The claim preview
   says "already in your wallet" for a note in any account's balance, or a link any account claimed
   (`NoteClaimer.preview`). And received notes are stored by the note's key alone, so a link kept in one account and
   then in another moves to the second (`ReceivedNotes.keep`). Database version 4 has shipped since (v0.8.x, the
   database is at version 7 on 2026-11-13), so making the key (account, note) now needs a migration.
   Once separate, the same link kept offline in two accounts is claimed by the account that kept it first (the
   refresh tries kept notes oldest first, whichever account is active); the other finds it spent. Agreed on
   2026-11-04.
4. **A note that was never handed over counts as handed out.** Creating one ("Send as a note", or "Share as QR" in
   the notes view) marks it shared at once (`NoteSender`): it leaves the balance, History says "Sent a note", and its
   page offers "Take back". Yet nothing has left the phone until the user shows the QR code (it is covered until a
   tap now), copies or shares the link, or prints it. A user who taps back right away still finds a note "Shared,
   not redeemed yet" they never gave anyone, and must take it back to get the money back. Confusing; to adapt.
   Open: remember whether a note was handed over (shown, copied, shared, printed); until then, what back does (take
   it back by itself, ask, or keep it as a draft that doesn't count as sent), how the notes view, History, the
   balance and `WalletEvent`s treat it, and what a brand sees (`NoteStatus`, `WalletStatus.WaitingForRecipient`).
   The link is never stored, so a draft can only be shown again while its secret can be derived (`NoteSender`).
   Installed users' shared notes stay as they are. Noticed on the Zap preview, 2026-10-29.
5. **Move funds shown mint by mint.** A move of everything is one operation per mint, each with its own outcome
   (2026-11-12): today a summary says what moved, what waits for an answer and what stayed (`MoveResult`, with
   `stayed` and `pending` per mint), and a dialog asks before a move that can't be whole (`Wallet.checkMoveFunds`).
   With the money at more than one mint and mints shown, a row per mint would say it directly, in all three
   moments: before (what each mint holds, whether it can take part), during (rows finishing one by one) and after
   (moved, waiting for an answer, no answer with "Try again", a signing key to look at). The rows replace the
   dialog, show why an amount fits no single mint, and give the mint's page a place before the move (today its
   link is only on the result). With one mint, the summary stays. Also open there: the
   "will be added to the mints of" line isn't refreshed when the other wallet's mints change while the screen is
   open, and nothing but History says how a move that waited for an answer ended.
6. **Small things from the walk through the wallet pages (2026-11-10).** An account's page shows no balance (the
   "not in use" page does). "Move funds" preselects a target only when there is just one (`MoveFundsViewModel`); with more, "Move" does nothing
   until one is picked.
7. **"Check all" on the Mints list.** Since 2026-11-20 a row says "Signing key doesn't match" for a mint the wallet
   already saw presenting another key (`Wallet.mintsWithChangedKey`), without asking anyone. A mint nothing has asked
   since its key changed still looks as before. Idea: a "Check all" button on the list that asks every mint (does it
   answer, does it still sign with the pinned key; what the mint page's check does, for all of them) and shows the
   result per row: reachable, unreachable, key changed. The user decides when, so the app never asks every mint on its
   own. Maybe Settings' Mints row could flag a changed key too.
8. **A failed note maintenance on the Wallet tab.** When a run of the note strategy fails partway (the mint doesn't
   answer, a combine or a move home is rejected), the user only learns it under Settings → Wallets → the account → Note settings,
   in small text below the strategy ("Stopped: …", `PolicyRun.stoppedEarly`, `failed`, `NotCollected.Reason.Failed`).
   Nobody looks there unless something already seems wrong, while a success is now told on Home. Idea: a card on the
   Wallet tab, like the offline problem card, saying the wallet couldn't keep the notes as set and will try again,
   with a way to Note settings or a retry. Open: what counts as worth a card (one failed step that the next refresh
   repairs, or only a run that keeps failing); its texts in every language, without the mint's English reason
   (`stoppedEarly` is a message string today); a new `WalletStatus.Problem` kind for brands; whether it follows
   `notes.maintenance.notices` or always shows; with `notes.view=hidden`, what it says to users who don't know about
   notes; when it goes away (the next run that succeeds, or dismissed). Asked for on 2026-10-29.
9. **Adding an account while a mint is down.** "Add account" scans every mint of the wallet and adds nothing if one
   doesn't answer (2026-11-10), so a wallet with a dead mint can't get another account until that mint is removed.
   Could offer "Add anyway" and mark that mint as not scanned (`Mint.scan`), so the main screen offers the scan.
10. **Move funds as "pay one of my accounts".** What a move should mean (2026-11-10): the money ends up as a note
    at the same mint on the receiving account's next unused receive key, asked from the mint rather than read from
    the other account's counters; the sender needs only something public of the receiver (its own phrase for an
    account of the same wallet; a stored public key per account, or its Lightning address there, for another
    wallet); the receiver learns it from the mint on its next refresh; only mints both wallets have are offered.
    Today's Move funds (`FundsMover`, Home's switcher sheet) isn't checked against this yet. It would then fit under
    Send ("To one of my accounts") rather than in the sheet.
11. **Mint pickers that say more than the name.** New mints are added at setup, when adding an account, under
    Settings → Mints, or by claiming a note from one; everywhere else (change home, move money) a dropdown of known mints shows only hosts. Each entry
    should show what helps choosing: the host, trusted (or a changed key, as a warning), the active account's money
    there ("₿5,000 here", plus "₿2,000 in 2 other accounts" when there is some), "Home mint" where it is. Order: home,
    then trusted, then the rest, each by the account's money there. Untrusted mints stay pickable but marked, and the
    move summary says so before money goes to one. One shared picker component for all these places.
12. **Better note selection for payments.** `PayPlanner` takes the largest notes in order and never tries other
    combinations, so it can split where a merge would do: with no fees and notes of 5, 3 and 2, paying 7 merges 5 + 3
    and splits, though 5 + 2 needs no split. That costs a base fee, on melts and internal transfers alike. Explore
    selection strategies: largest first (today), oldest first, an exact combination before any split, fewest requests,
    lowest fee. Open: what each does to the notes left behind, whether a brand or the note strategy should choose, and
    how many combinations are worth trying on a wallet of many notes.
13. **A mint that is shutting down.** A sunsetting lnurl-mint (`sunset_mint`) stops minting and splitting, but whole
    notes can still leave. The wallet doesn't know the mode: receiving and any payment that needs a split just fail as
    refused. Wanted: tell the user why, and offer to move the money while whole notes still can. Open: how a wallet
    learns of it (the mint doesn't announce it today), and a regtest stack with a mint in this mode, since none runs
    it yet. See "What a mint refuses" in docs/DEVELOPMENT.md.
14. **How long "Add account" takes on a real mint.** The scan looks up about 400 keys per mint: roughly 10 seconds
    on a local mint (2026-11-10), unknown over the internet. Suggestion: time it against `mint.lnurlcash.com`
    (lookups only); if it is too long, open the account at once and let the scan go on behind it with a notice
    until it is done.
15. **Removing an account that holds dust.** An account can only be removed once it holds nothing; an amount below
    what a move or payment costs keeps it forever. Could let the user give the dust up explicitly.
16. **Scan for notes with chosen limits.** "Scan for notes" on a wallet's page repeats the restore's scan and
    remembers per mint whether it got through (2026-11-11). Open: gap limits the user picks (accounts, keys,
    addresses), and history entries for what a scan finds.
17. **A time limit on a handed-out note.** When handing out a note, the user can set a limit ("take back if not
    claimed within 7 days"). The note shows it, so the recipient knows, and once it passes a refresh rotates the note
    back into the wallet if it is still there. Without a limit a shared note is never taken back on its own: from the
    moment the link is out, whoever holds it may claim it. Open: where the limit is stored and shown (link, note face,
    print), whether it can be changed later, how a recipient's wallet shows it, and whether LUD-25 should carry it in
    the link. Asked for on 2026-11-03.
18. **Brand marks in QR codes.** A brand should be able to put its logo in the middle of a QR code (acme its mark,
    Zap its bolt). Today `BrandComponents.QrCode` may frame the code but never alter it, and `qrBitmap` encodes at
    zxing's default error correction, L (about 7 % of the code may be lost), so a logo breaks scanning. Possible if
    the app keeps control of what is safe: a brand asks for it (an option, or a `centerMark` in `QrCodeParams`); the
    app then encodes at Q or H (25 % / 30 %) and gives the brand a centred area it may cover (at most about a fifth of
    the code's width, clear of the finder patterns and the quiet zone), with a plain margin around the logo; the
    brand draws only there. Open: the cost of H, since codes get denser (a note link `lnurlw://…?k1=…&c=…` or a
    Lightning invoice has many more modules at H, so smaller ones at 260 dp), so maybe Q, or only for short contents;
    which codes (a handed-out note, receive invoices and addresses, the printed page, where paper and ink matter
    too); a test that decodes every brand's code with the logo on (zxing reads back what the app encoded) so a brand
    can't ship an unscannable one; and dark mode (the code stays black on white). Asked for on 2026-10-29.
19. **Derived keys where the mint is.** Developer options → Derived keys looks like a home-mint view: it offers a chip
    per mint only once the account has key counters there (`Wallet.keyHosts`), and none while there's just one. The
    keys belong to an account on a mint, so the view fits on the mint's page under Account → Your mints (account
    mode, next to its other details): a "Derived keys" row, shown only while developer options are on, opening the
    view for that mint (a mint without counters yet shows its empty indexes rather than nothing). Since 2026-11-10
    the view is a row on the account's page (Settings → Wallets → a wallet → an account) instead of a developer
    entry; the per-mint row is still open.
20. **Managing a wallet that isn't in use.** Settings → Wallets shows everything of the wallet and account in use;
    another wallet only lists its accounts, and another account only offers "Use this account", because every
    settings page reads the active account. Nicer: open any wallet and see its phrase, mints, addresses and notes
    while the one in use stays in use. Cost: every settings view model takes a wallet or account id. Open: pages that
    talk to the mint (addresses, notes, mints) would use a wallet that isn't active, against "only the active wallet
    is ever used"; they could be read-only there, or only the pages that never touch a mint (showing the phrase,
    deleting the wallet) work without switching. Decided on 2026-11-10 to start with "use it first".
21. **A wallet without a home mint.** Every account has a home mint (`Account.host`), and setup can't create one
    without it, so a brand that offers no mints (`mints.suggestions` empty, `mints.custom=false`) can't build. The
    protocol doesn't need one to take notes: a note is redeemed at its own mint (`Note.host`), so such a wallet could
    still claim notes other wallets hand over. Without a home mint there's no Lightning address and no receiving by
    invoice. Open: whether paying an invoice can spend a note at its own mint or the send path assumes the home mint;
    what becomes optional (onboarding, restore, the backup screen, collect at home mint, the mint and account
    settings pages); what such a wallet's setup and Receive look like. Asked for on 2026-10-29.
22. **Better account management.** Open questions: should accounts get their own place in the bottom navigation
    (today: the account's mark in Home's top bar opens the switcher sheet; wallets and accounts are managed under Settings →
    Wallets), and
    should that be a brand option white-label apps can turn on or off? Related: `accounts.max=1` already hides
    accounts entirely, and with the Notes tab the bar already has three.
23. **One recovery phrase for several accounts.** Each account's seed would be a BIP-85 child of one master phrase
    (`m/83696968'/39'/0'/12'/i'`, account `i`), so one backup restores every account. LUD-26 stays unchanged inside
    each child (own `m/139'/0`, branch, `cx1` and Lightning address per mint), and an account's child phrase still
    works on its own in any LUD-26 wallet, e.g. exported to a second device, without revealing the master or the
    other accounts. Account 0 is child 0, not the master, so the master never touches a mint. Language and word
    count are part of the path and fixed for good. Only the master is stored; children are derived when needed.
    Open questions:
      - Separation gets weaker: a leaked master loses every account, not one. DESIGN.md ("Accounts") argues the
    opposite today and would change.
      - Restore has to find accounts: walk `i` with a gap limit, probing purposes 0/1/2 of each child on known mints
    (rate limits make it slow). Empty accounts, names and home mints don't come back (names and home mints don't
    today either).
      - The master phrase in another LUD-26 wallet that doesn't know BIP-85 shows nothing; the backup screens have to
    say the master phrase is for this app and account phrases work anywhere.
      - Installed users (since v0.3.0) keep accounts with their own seeds, and imported phrases are the same kind, so
    there are derived and standalone accounts side by side. Backup has to show which accounts the master phrase
    doesn't cover.
      - `accounts.max=1` brands: the user sees the master phrase, the single account is child 0. Check Zap's
    onboarding and backup first.
24. **A mint impersonator passes the key check.** A mutation sends the note's `k1` in the clear, and the only check
    before it is that the answer's `mintPubkey` equals the pinned one (`Pinning.check`): a string anyone can copy from
    the real mint. Someone who takes over the domain (DNS, server, a proxy in front of it) can pass lookups through to
    the real mint, Cs1s included, then spend a mutation's `k1` there with their own outputs and answer "confirmed".
    The one thing they can't make is a Cs1 for the wallet's new outputs, and today one that fails against the pinned
    key is dropped without a word (`NoteMutator`: the note lands without a certificate), as is one that is missing
    (`MutationOutcome.Unverifiable`). The wallet keeps sending there. Decided in an interview on 2026-11-16:
      - All key trust goes behind one exchangeable strategy (the `mintPubkey` comparison, Cs1 checks, the blocked state
    and what clears it), so a way the spec adds later replaces it. Wallet code only, bound in `WalletModule`, not a
    brand hook; one strategy for every mint. Pure checks the spec defines (recovering a Cs1's key) in the protocol
    modules, state in `core/wallet`.
      - The first strategy reacts to mutation answers only: a Cs1 for our outputs that fails against the pinned key, or
    one that is missing, blocks the mint. Lookups prove nothing either way (they can be passed through).
      - Blocked means no `k1` goes there and nothing new comes in (no invoices, no claims into it).
      - One state with two causes for the user: "the mint's key doesn't match", the wording of today's changed-key
    state. Only a cause from `mintPubkey` clears on a matching `mintPubkey`; the Cs1 cause clears when the user
    accepts on mint details, which keeps the pinned key (a new key is still pinned only through `acceptMintKey`).
      - The notes the bad answer made count as held there, as `heldWhereKeyChanged` shows today.
    Open: which branch it goes on. Limit: the `k1` of the spend that trips it is already gone; only the spec can
    close that (below). Related: 27.
25. **A canary note per mint.** The smallest note on its own derivation path, rotated now and then only for its Cs1:
    it would catch a mint that signs with another key than it advertises, and a domain whose owner can't reach the
    real mint, before a real note's answer does, and it gives a blocked mint (26) a mutation to clear itself with. It
    doesn't catch an impersonator who passes rotations through and steals only real spends, since the canary's
    amount and timing give it away. Costs a fee per rotation, a new purpose that restore and scan must walk (with gap
    rules), and a pattern the mint can link to one wallet. Could be a second key-trust strategy. Raised 2026-11-16.
26. **What LUD-25 could do about impersonators.** Proposals to bring to lnurl/luds#301, strongest first:
      - Let a `ck1` commit to its mutation. Today it signs the canonical spend transaction, which binds the domain and
    `Q` but has one empty output (`CanonicalSpend`): the outputs, amount and invoice go unsigned next to it, so someone
    at the same domain spends it into their own. With the mutation in the transaction's outputs (`OP_1 <P1>` with its
    amount, the change, a melt's payment hash), they can only pass it on or drop it. Note links keep an open `ck1`, so
    a claim through an impersonator can still be stolen; bearer (preimage) notes can't commit at all.
      - A signed key rotation: the new `mintPubkey` signed by the old key (and the old by the new), so a wallet re-pins
    without asking the user and tells a real rotation from a server that is wrong for a moment.
      - A key proof on request: the mint signs a nonce the wallet sends with its `mintPubkey` (as LUD-13 signs). It
    catches the canary's cases (27) without a note or a fee, but not someone who passes the request through.
      - Make a Cs1 a MUST in every mutation answer with a `cp1` output, so a missing one is a violation, not
    "unverifiable but landed".
27. **Brands draw the notes view their own way.** White Wallet's notes view (the balance, the needs-attention card,
    the notes by mint, "Not in your balance") becomes the default of a new brand level. The brand gets a read-only
    model (notes by mint, totals, states, home and trusted) and actions (open a note, open a mint, select, refresh)
    that start White Wallet's own flows, so confirmations, the bearer warning and the checks stay the app's.
    Safeguards: the balance and the needs-attention warning stay White Wallet's to draw; the standard view is always
    reachable (Settings → Notes) and the warning leads there; `just screenshots` draws a brand's view in every note
    state (unknown, waiting, handed out, many notes). Examples to show it: Acme as a pile of bills, a second one as a
    map. Asked for by a developer on 2026-11-23; after the new default notes view, which is built first.
