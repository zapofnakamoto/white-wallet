package whitewallet.core.wallet

import java.util.UUID
import kotlinx.coroutines.flow.first
import whitewallet.core.model.Account
import whitewallet.core.model.KeyCounter
import whitewallet.core.model.Mint
import whitewallet.core.model.MintScan
import whitewallet.core.model.NoteState
import whitewallet.core.model.SetupStep
import whitewallet.core.model.WalletRecord
import whitewallet.lnurlcash.spendDomain

sealed interface RestoreResult {
    /** The wallet exists and its first account is active, with every note found on the mint; it has no address yet. */
    data class Restored(val accountId: String, val notes: Int, val balanceMsat: Long) : RestoreResult

    data class InvalidPhrase(val problem: PhraseCheck) : RestoreResult

    /** This recovery phrase is already an account of this wallet. */
    data class AlreadyInWallet(val accountName: String) : RestoreResult

    /** The app already holds [limit] wallets, the most it allows ([Wallet.maxWallets]). Nothing changed. */
    data class AccountLimitReached(val limit: Int) : RestoreResult

    /** The mint can't be used, for [refusal]; [mintReason] is the mint's own words for it, if it gave any. */
    data class MintInvalid(val refusal: MintRefusal, val mintReason: String? = null) : RestoreResult

    data class NetworkError(val reason: String) : RestoreResult
}

/**
 * Recovers an account from its recovery phrase alone (LUD-26 recovery): every key of each purpose is looked up on the mint until a gap of
 * unused ones, which imports every note and sets the indexes past the last used key. Without a mint, only the phrase comes in, as a wallet
 * without a mint; adding one later runs the same scan there ([scanAddedMint]). Lightning addresses can't be recovered this way (the mint
 * maps names to keys, not keys to names); the account is left without one, and the user enters an address they had or picks a new one in
 * the wallet's setup ([SetupStep.Address]). Only lookups are sent, so a restore that fails half way changes nothing at the mint and is
 * undone locally.
 */
internal class Restore(private val wallet: Wallet) {
    private val discovery = IndexDiscovery(wallet)
    private val onboarding = Onboarding(wallet)

    suspend fun restore(phrase: String, host: String?, accountName: String, onProgress: (ScanProgress) -> Unit = {}): RestoreResult {
        val words =
            when (val check = RecoveryPhrase.check(phrase)) {
                is PhraseCheck.Valid -> check.words
                PhraseCheck.BadChecksum,
                is PhraseCheck.UnknownWords,
                is PhraseCheck.WrongCount -> return RestoreResult.InvalidPhrase(check)
            }
        val accounts = wallet.store.accounts.first()
        for (summary in accounts) {
            if (wallet.seeds.load(summary.account.walletId) == words) return RestoreResult.AlreadyInWallet(summary.account.name)
        }
        if (!wallet.canAddWallet.first()) return RestoreResult.AccountLimitReached(wallet.maxWallets)
        val h = host?.let { Onboarding.normalizeHost(it) ?: return RestoreResult.MintInvalid(MintRefusal.NotAHost) }
        val accountId = UUID.randomUUID().toString()

        // The wallet and its first account are saved before anything of theirs (the mint, what the scan finds), and removed on failure.
        val before = wallet.store.currentAccountId()
        val step = if (h == null) SetupStep.Mint else SetupStep.Address
        wallet.store.saveWallet(WalletRecord(accountId, null, wallet.now(), setupStep = step, activeBeforeSetup = before))
        wallet.seeds.save(accountId, words)
        // The user had the phrase written down; no need to ask them to back it up again.
        wallet.seeds.setBackupVerified(accountId)
        wallet.store.saveAccount(Account(accountId, accountName, wallet.now()))
        val undo = suspend {
            wallet.siblings(accountId).forEach { wallet.store.deleteAccount(it.id) }
            wallet.discardSeed(accountId)
        }
        val failed: suspend (Failure) -> RestoreResult = { failure ->
            undo()
            when (val r = failure.result) {
                is OnboardResult.MintInvalid -> RestoreResult.MintInvalid(r.refusal, r.mintReason)
                else -> RestoreResult.NetworkError(failure.reason)
            }
        }
        when (val connected = h?.let { onboarding.connectMint(accountId, it) }) {
            null -> Unit
            is ConnectResult.Connected -> onboarding.homeIfNone(accountId, connected.mint.host)
            is ConnectResult.Failed -> {
                undo()
                return when (val r = connected.result) {
                    is OnboardResult.NetworkError -> RestoreResult.NetworkError(r.reason)
                    is OnboardResult.MintInvalid -> RestoreResult.MintInvalid(r.refusal, r.mintReason)
                    is OnboardResult.AwaitingFee,
                    is OnboardResult.FeeRefused,
                    is OnboardResult.LimitReached,
                    is OnboardResult.Ready,
                    is OnboardResult.RegistrationFailed,
                    OnboardResult.UsernameInvalid,
                    is OnboardResult.UsernameTaken -> RestoreResult.MintInvalid(MintRefusal.Refused)
                }
            }
        }
        var shown = ScanProgress(emptyList())
        val run = LookupRun(wallet.settings, patient = true) { onProgress(shown.copy(mintAskedToWait = true)) }
        val scan = h?.let { host ->
            scanMint(accountId, host, run) {
                shown = it
                onProgress(it)
            }
        }
        (scan as? WalletScan.Failed)?.let {
            return failed(it.failure)
        }
        wallet.store.setActiveAccount(accountId)
        val notes = wallet.store.notes(accountId, setOf(NoteState.Outstanding)).first()
        return RestoreResult.Restored(accountId, notes.size, notes.sumOf { it.amountMsat })
    }

    /**
     * Finds what the wallet [walletId], which exists already, holds on each of [hosts], its mints, in turn: what a restore does on its
     * mint, here for one the wallet adds later, or to look again. A scan stops at the first accounts a mint shows unused, but one used only
     * on another mint is unused there: so once the wallet has an account where a mint's scan stopped, that mint is looked through again
     * from there, its other mints too, until none is behind. Such a mint counts as unfinished until that look is through ([Mint.scan]); one
     * whose own scan never came to its end isn't looked at in part, as its scan covers it. The mints whose scan stopped, with why; what a
     * scan found until then stays. [run] holds for the whole scan: a mint that got one lookup at a time keeps getting them so; by default
     * one that waits for a mint that answers `rate limited`, which [onProgress] is told. [onProgress] follows each look, by mint.
     */
    suspend fun scanMints(
        walletId: String,
        hosts: List<String>,
        run: LookupRun? = null,
        onProgress: (host: String, ScanProgress) -> Unit = { _, _ -> },
    ): Map<String, OnboardResult> {
        val shown = mutableMapOf<String, ScanProgress>()
        val report = { host: String, progress: ScanProgress ->
            shown[host] = progress
            onProgress(host, progress)
        }
        val lookups =
            run
                ?: LookupRun(wallet.settings, patient = true) { host ->
                    onProgress(host, (shown[host] ?: ScanProgress(emptyList())).copy(mintAskedToWait = true))
                }
        val highest = suspend { wallet.store.accountsOf(walletId).maxOf { it.index } }
        val before = highest()
        // Where each mint's scan stopped: the first index whose accounts it found unused, or the first it didn't look at.
        val stops = mutableMapOf<String, Long>()
        val failed = mutableMapOf<String, OnboardResult>()
        val record = { host: String, scan: WalletScan ->
            when (scan) {
                is WalletScan.Done -> stops[host] = scan.stoppedAt
                is WalletScan.Failed -> failed[host] = scan.failure.result
            }
        }
        for (h in hosts) record(h, scanMint(walletId, h, lookups) { report(h, it) })
        while (true) {
            val top = highest()
            // A mint scanned to its end before this call looked through every account the wallet had then.
            val behind =
                wallet.store.mints(walletId).first().mapNotNull { mint ->
                    val stop = stops[mint.host] ?: (before + 1).takeIf { mint.scan == MintScan.Finished } ?: return@mapNotNull null
                    (mint.host to stop).takeIf { mint.host !in failed && stop <= top }
                }
            if (behind.isEmpty()) return failed
            for ((h, from) in behind) record(h, scanMint(walletId, h, lookups, from, again = true) { report(h, it) })
        }
    }

    /**
     * [scanWallet], with when it began and when it came to its end kept on the mint. Looking again through a mint whose scan was finished
     * leaves it finished if this one stops: nothing is missing that the earlier one didn't find. Unless it is looked through [again] for
     * accounts it didn't see (from [from]): then it is unfinished until that look is through.
     */
    private suspend fun scanMint(
        walletId: String,
        host: String,
        run: LookupRun,
        from: Long = 0,
        again: Boolean = false,
        onProgress: (ScanProgress) -> Unit = {},
    ): WalletScan {
        mark(walletId, host) { if (it.scan == MintScan.Finished && !again) it else it.copy(scanStartedAtMillis = wallet.now()) }
        val scan = scanWallet(walletId, host, run, from, onProgress)
        if (scan is WalletScan.Done) mark(walletId, host) { it.copy(scanFinishedAtMillis = wallet.now()) }
        return scan
    }

    /**
     * Looks up every note the wallet [walletId] holds on [host], in any of its accounts: another phone with the phrase may have spent one.
     * [onChecked] follows it, from none of them to all. False if the mint stopped answering or its key changed before all were looked up.
     */
    suspend fun recheckHeld(
        walletId: String,
        host: String,
        run: LookupRun,
        onChecked: (checked: Int, total: Int) -> Unit = { _, _ -> },
    ): Boolean {
        val known = wallet.store.mint(walletId, host) ?: return true
        val mint = KeyCheckedMint.of(wallet, known) ?: return false
        val accounts = wallet.store.accountsOf(walletId)
        val ids = accounts.flatMap { account ->
            wallet.store
                .notes(account.id, setOf(NoteState.Outstanding, NoteState.Unknown))
                .first()
                .filter { it.host == host && (it.isRecheckable() || it.isUnknown()) }
                .map {
                    KeyId(account.id, host, KeySet.of(it), it.indexInSet)
                }
        }
        if (ids.isEmpty()) return true
        var checked = 0
        onChecked(checked, ids.size)
        return discovery.recheck(ids, mint, run) { onChecked(++checked, ids.size) }
    }

    /** The wallet's keys can hold nothing at [host] that this phone doesn't know: its scan counts as done. */
    suspend fun markScanned(walletId: String, host: String) =
        mark(walletId, host) { it.copy(scanStartedAtMillis = wallet.now(), scanFinishedAtMillis = wallet.now()) }

    private suspend fun mark(walletId: String, host: String, change: (Mint) -> Mint) {
        wallet.store.mint(walletId, host)?.let { wallet.store.saveMint(change(it)) }
    }

    /**
     * Finds what [account], just added to its wallet, already holds on each of the wallet's mints: its index may have been used before, on
     * another phone or by an account removed from this one. Null once every mint was looked through; otherwise where and why the scan
     * stopped.
     */
    suspend fun scanAccount(account: Account, onProgress: (ScanProgress) -> Unit = {}): CreateAccountResult.ScanFailed? {
        var progress = ScanProgress.AccountScan(account.index, 0, 0, done = false)
        val report = { probe: KeyProbe ->
            progress =
                progress.copy(
                    keysChecked = progress.keysChecked + 1,
                    foundMsat = progress.foundMsat + ((probe as? KeyProbe.Outstanding)?.amountMsat ?: 0),
                )
            onProgress(ScanProgress(listOf(progress)))
        }
        val run = LookupRun(wallet.settings, patient = true) { onProgress(ScanProgress(listOf(progress), mintAskedToWait = true)) }
        for (mint in wallet.store.mints(account.walletId).first()) {
            val found = scan(account.id, mint.host, run, report)
            if (found is Scan.Failed) {
                val why = found.failure.result
                return CreateAccountResult.ScanFailed(mint.host, why)
            }
        }
        onProgress(ScanProgress(listOf(progress.copy(done = true))))
        return null
    }

    /**
     * Finds what every account of the wallet [walletId] from [from] on holds on [host]: each account it has, then further ones up to a gap
     * of ones never used (BIP-44). An account the wallet has counts as used, and created ones before a used one stay, to keep its index. A
     * created one's home is [host], where it was found. Once every account was looked through, where the scan stopped; otherwise why it
     * stopped, and the created accounts that hold nothing are gone again.
     */
    private suspend fun scanWallet(
        walletId: String,
        host: String,
        run: LookupRun,
        from: Long = 0,
        onProgress: (ScanProgress) -> Unit = {},
    ): WalletScan {
        val accounts = wallet.store.accountsOf(walletId)
        val byIndex = accounts.associateBy { it.index }
        val progress = mutableListOf<ScanProgress.AccountScan>()
        val last = accounts.maxOf { it.index }
        val creatable = minOf(wallet.maxAccounts, wallet.settings.scanMaxAccountsChecked).toLong()
        val unused = mutableListOf<String>()
        var index = from
        while (index <= last || (index < creatable && unused.size < wallet.settings.scanStopAfterUnusedAccounts)) {
            val had = byIndex[index]
            val account =
                had
                    ?: Account(UUID.randomUUID().toString(), wallet.accountName(index), wallet.now(), walletId, index, host)
                        .takeIf { index < creatable }
                        ?.also { wallet.store.saveAccount(it) }
            val at = index++
            if (account == null) continue
            progress += ScanProgress.AccountScan(at, 0, 0, done = false)
            val report = { probe: KeyProbe ->
                val now = progress.last()
                progress[progress.lastIndex] =
                    now.copy(
                        keysChecked = now.keysChecked + 1,
                        foundMsat = now.foundMsat + ((probe as? KeyProbe.Outstanding)?.amountMsat ?: 0),
                    )
                onProgress(ScanProgress(progress.toList()))
            }
            val found = scan(account.id, host, run, report)
            progress[progress.lastIndex] = progress.last().copy(done = true)
            onProgress(ScanProgress(progress.toList()))
            when (found) {
                is Scan.Failed -> {
                    val created = if (had == null) unused + account.id else unused
                    created.filter { !wallet.store.hasNotes(it) }.forEach { wallet.store.deleteAccount(it) }
                    return WalletScan.Failed(found.failure)
                }
                is Scan.Done -> if (found.used || had != null) unused.clear() else unused += account.id
            }
        }
        unused.forEach { wallet.store.deleteAccount(it) }
        return WalletScan.Done(stoppedAt = index - unused.size)
    }

    /** Why a scan stopped: [reason] for the log, and what it means for the caller ([result]). */
    private data class Failure(val reason: String, val refused: Boolean, val keyChanged: Boolean, val mintReason: String?) {
        val result: OnboardResult
            get() =
                when {
                    keyChanged -> OnboardResult.MintInvalid(MintRefusal.KeyChanged)
                    refused -> OnboardResult.MintInvalid(MintRefusal.Refused, mintReason)
                    else -> OnboardResult.NetworkError(reason)
                }
    }

    private sealed interface WalletScan {
        /** Every account was looked through; [stoppedAt]: the first index of the unused ones that ended it, or the first not looked at. */
        data class Done(val stoppedAt: Long) : WalletScan

        data class Failed(val failure: Failure) : WalletScan
    }

    private sealed interface Scan {
        /** [used]: some key of the account was ever used. */
        data class Done(val used: Boolean) : Scan

        data class Failed(val failure: Failure) : Scan
    }

    /** Finds what [accountId] holds on [h]. */
    private suspend fun scan(accountId: String, h: String, run: LookupRun, report: (KeyProbe) -> Unit = {}): Scan {
        var used = false
        for (set in listOf(KeySet.Wallet, KeySet.Change)) {
            val found = discovery.discover(accountId, h, set, run = run) { _, probe -> report(probe) }
            found.stoppedEarly?.let {
                return Scan.Failed(Failure(it, found.refused, found.keyChanged, found.mintReason))
            }
            used = used || found.next > 0
        }
        // Address payments, one share per address: shares are handed out in order, and an address may never have been paid, so the scan
        // ends after a gap of unused ones.
        var share = 0L
        var unused = 0
        var last = -1L
        while (unused < wallet.settings.scanStopAfterUnusedShares) {
            val found = discovery.discover(accountId, h, KeySet.Share(share), run = run) { _, probe -> report(probe) }
            found.stoppedEarly?.let {
                return Scan.Failed(Failure(it, found.refused, found.keyChanged, found.mintReason))
            }
            if (found.next > 0) {
                last = share
                unused = 0
            } else unused++
            share++
        }
        // Only forward: an existing account may have handed out shares that were never paid.
        if ((wallet.store.keyIndexOrNull(accountId, spendDomain(h), KeyCounter.Shares) ?: 0) <= last) {
            wallet.store.setKeyIndex(accountId, spendDomain(h), KeyCounter.Shares, last + 1)
        }
        return Scan.Done(used || last >= 0)
    }
}
