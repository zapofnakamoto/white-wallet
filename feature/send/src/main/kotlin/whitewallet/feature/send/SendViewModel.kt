package whitewallet.feature.send

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import whitewallet.core.model.TorNote
import whitewallet.core.tor.TorReach
import whitewallet.core.wallet.AppDefaults
import whitewallet.core.wallet.FaucetState
import whitewallet.core.wallet.IncomingLink
import whitewallet.core.wallet.PayPreview
import whitewallet.core.wallet.PayProblem
import whitewallet.core.wallet.PayQuote
import whitewallet.core.wallet.PayResult
import whitewallet.core.wallet.RegtestFaucet
import whitewallet.core.wallet.Wallet
import whitewallet.core.wallet.runSuspendCatching

/**
 * A mint a payment can be made from: whether it is home, the most one payment from it can be, and whether its signing key no longer matches
 * (nothing is sent from it then). [answering] false: it didn't answer the last time the wallet asked ([Wallet.mintsNotAnswering]).
 */
data class SendMint(
    val host: String,
    val isHome: Boolean,
    val maxMsat: Long,
    val keyChanged: Boolean = false,
    val answering: Boolean = true,
)

/**
 * The mints a payment or note can be made from, home first; then those holding money whose signing key doesn't match, with what they hold
 * (nothing is sent from them).
 */
internal suspend fun Wallet.sendMints(): List<SendMint> {
    val home = homeHost.first()
    val silent = mintsNotAnswering.first()
    val sendable = sendableByMint().map { (host, max) -> SendMint(host, host == home, max, answering = host !in silent) }
    val held =
        heldWhereKeyChanged().map { (host, msat) -> SendMint(host, host == home, msat, keyChanged = true, answering = host !in silent) }
    return inPickerOrder(sendable + held)
}

/**
 * As every list of mints to pick from: the home mint first, the others by name, so a mint stays where it was when amounts change; those
 * whose signing key doesn't match last (nothing is sent from them).
 */
internal fun inPickerOrder(mints: List<SendMint>): List<SendMint> =
    mints.sortedWith(compareBy({ it.keyChanged }, { !it.isHome }, { it.host }))

/** What the regtest faucet's invoice asks for. */
internal const val FAUCET_SATS = 1_000L

data class SendState(
    val input: String = "",
    val scanning: Boolean = false,
    val checking: Boolean = false,
    /** Why the input can't be paid. */
    val problem: PayProblem? = null,
    /** Set once the input is understood: the review step. */
    val preview: PayPreview.Ready? = null,
    /** Whole sats, as typed; ignored when the invoice fixes the amount. */
    val amountText: String = "",
    val comment: String = "",
    val quote: PayQuote? = null,
    val quoting: Boolean = false,
    val paying: Boolean = false,
    val result: PayResult? = null,
    /** Developer: whether the regtest faucet can make an invoice to pay, and its last attempt. */
    val faucet: FaucetState? = null,
    /** A note link was scanned or pasted here: Claim takes it over, so one scanner does for both. */
    val claim: String? = null,
    /** Whether the faucet can be offered is known: until then nothing is drawn, so its button doesn't come in late. */
    val loaded: Boolean = true,
    /** The account's balance, and the most one payment can be: set when that is less, its money being on several mints. */
    val balanceMsat: Long = 0,
    val limitMsat: Long? = null,
    /** The phone is offline: nothing can be paid, and the screen says so before the user tries. */
    val offline: Boolean = false,
    /** What the screen says about Tor: while every request goes through it, or while what is paid (or pays) waits for it. */
    val tor: TorNote? = null,
    /** The mint the user picked to pay from; null leaves it to the wallet (see the payment order in Settings). */
    val from: String? = null,
    /** The mints the account can pay from, home first; then those holding money whose signing key doesn't match. */
    val mints: List<SendMint> = emptyList(),
) {
    /** Another mint can be picked: the account can pay from more than one. */
    val canPickMint: Boolean
        get() = mints.count { !it.keyChanged } > 1

    /** The mint the payment is made from: the one picked, else the one the quote says the wallet chose. */
    val payingHost: String?
        get() = from ?: (quote as? PayQuote.Ok)?.host

    /** The amount to pay in msat, or null while none is entered. */
    val amountMsat: Long?
        get() = preview?.fixedAmountMsat ?: amountText.toLongOrNull()?.takeIf { it > 0 }?.times(1000)

    val canPay: Boolean
        get() = !offline && !paying && !quoting && quote is PayQuote.Ok && quote.amountMsat == amountMsat

    /** Why the input can't be paid, unless being offline, or Tor not starting, says it already. */
    val shownProblem: PayProblem?
        get() = problem.takeUnless { (offline || tor == TorNote.Failed) && it == PayProblem.Unreachable }

    /** What was checked couldn't be asked: checked again once the phone is back. */
    val waitsForConnection: Boolean
        get() = problem == PayProblem.Unreachable && preview == null && result == null && input.isNotBlank()
}

@HiltViewModel
class SendViewModel
@Inject
constructor(
    private val wallet: Wallet,
    private val faucet: RegtestFaucet,
    defaults: AppDefaults,
    savedState: SavedStateHandle,
    private val tor: TorReach = TorReach.none(),
) : ViewModel() {
    // Opened from a mint (Home's mint row, its page): paid from there.
    private val opened = savedState.get<String>("from")?.takeIf { it.isNotBlank() }
    private val _state = MutableStateFlow(SendState(loaded = false, from = opened))
    val state: StateFlow<SendState> = _state
    private var quoteJob: Job? = null

    init {
        viewModelScope.launch {
            readLimits()
            faucet.available.collect { available ->
                _state.update { it.copy(faucet = if (available) it.faucet ?: FaucetState() else null, loaded = true) }
            }
        }
        viewModelScope.launch {
            // Back online, a failure to connect from while offline is no news: what couldn't be asked is asked now, as Claim does.
            wallet.followOffline { offline, back ->
                val recheck = back && _state.value.waitsForConnection
                _state.update { it.copy(offline = offline, problem = it.problem.takeUnless { back && it == PayProblem.Unreachable }) }
                if (recheck) check()
            }
        }
        viewModelScope.launch { followTor() }
        // Opened from a link, shared text or NFC tag: check it right away.
        savedState.get<String>("input")?.takeIf { it.isNotBlank() }?.let(::onScanned)
    }

    /** What the screen says about Tor for what is paid and the mint paying: every request's Tor, or an onion host's own. */
    private suspend fun followTor() =
        tor.noteFollowing(_state.map { listOf(wallet.linkHost(it.input), it.payingHost) }).collect { note ->
            _state.update { it.copy(tor = note) }
        }

    fun onInputChange(value: String) = _state.update { it.copy(input = value, problem = null) }

    fun startScan() = _state.update { it.copy(scanning = true, problem = null) }

    fun stopScan() = _state.update { it.copy(scanning = false) }

    /** A scanned or pasted destination is checked right away. */
    fun onScanned(text: String) {
        _state.update { it.copy(input = text.trim(), scanning = false, problem = null) }
        check()
    }

    /**
     * Developer: has the regtest faucet make an invoice for [FAUCET_SATS] that the paying mint can pay, and checks it as if it was pasted,
     * so the rest is the usual flow.
     */
    fun invoiceFromFaucet() {
        if (_state.value.faucet?.busy != false) return
        _state.update { it.copy(faucet = FaucetState(busy = true)) }
        viewModelScope.launch {
            // For the mint that pays it: the one picked, else home (a node can't pay its own invoice).
            val payer = _state.value.from ?: wallet.homeHost.first()
            val invoice = runSuspendCatching { faucet.invoice(FAUCET_SATS, payer ?: error("no account")) }
            _state.update {
                it.copy(faucet = FaucetState(error = invoice.exceptionOrNull()?.let { e -> e.message ?: e.javaClass.simpleName }))
            }
            invoice.getOrNull()?.let(::onScanned)
        }
    }

    fun check() {
        val input = _state.value.input
        if (input.isBlank() || _state.value.checking) return
        // A bech32 link that may be either is asked here first: a withdraw link answers so, and goes to Claim then.
        (IncomingLink.classify(input) as? IncomingLink.Claim)
            ?.takeIf { !it.mayBePay }
            ?.let { link ->
                _state.update { it.copy(input = "", claim = link.text) }
                return
            }
        _state.update { it.copy(checking = true, problem = null) }
        val from = _state.value.from
        viewModelScope.launch {
            when (val preview = wallet.previewPayment(input, from)) {
                is PayPreview.Ready -> {
                    _state.update {
                        it.copy(checking = false, preview = preview, amountText = "", comment = "", quote = null, result = null)
                    }
                    if (preview.fixedAmountMsat != null) requote(immediately = true)
                }
                is PayPreview.Invalid ->
                    if (preview.problem == PayProblem.WithdrawLink)
                        _state.update { it.copy(checking = false, input = "", claim = input.trim()) }
                    else _state.update { it.copy(checking = false, problem = preview.problem) }
            }
        }
    }

    /**
     * Pays from [host] from now on (null: as the wallet chooses). On the review, the input is read again for that mint (what can be paid,
     * whether it goes within the mint), keeping the amount and comment.
     */
    fun payFrom(host: String?) {
        val s = _state.value
        if (host == s.from || s.paying || s.checking) return
        quoteJob?.cancel()
        _state.update { it.copy(from = host, quote = null, problem = null) }
        if (s.preview == null) return
        _state.update { it.copy(checking = true) }
        viewModelScope.launch {
            when (val preview = wallet.previewPayment(s.input, host)) {
                is PayPreview.Ready -> {
                    _state.update {
                        it.copy(checking = false, preview = preview, comment = it.comment.take(preview.commentMaxLength), result = null)
                    }
                    requote(immediately = true)
                }
                // The mint picked can't pay it after all: back to what was there, saying why.
                is PayPreview.Invalid -> {
                    _state.update { it.copy(checking = false, from = s.from, problem = preview.problem) }
                    requote(immediately = true)
                }
            }
        }
    }

    /** Claim has the note link now. */
    fun claimOpened() = _state.update { it.copy(claim = null) }

    fun onAmountChange(value: String) {
        _state.update { it.copy(amountText = value.filter(Char::isDigit).take(12)) }
        requote()
    }

    fun onCommentChange(value: String) {
        val max = _state.value.preview?.commentMaxLength ?: 0
        _state.update { it.copy(comment = value.take(max)) }
    }

    /** Leaves the success screen for an empty form, to pay someone else. */
    fun sendMore() {
        quoteJob?.cancel()
        // The next payment is the wallet's choice again, unless this screen was opened for a mint.
        _state.update {
            SendState(
                faucet = it.faucet?.copy(error = null),
                balanceMsat = it.balanceMsat,
                limitMsat = it.limitMsat,
                mints = it.mints,
                from = opened,
            )
        }
        viewModelScope.launch { readLimits() }
    }

    /**
     * What can be paid, said before anything is entered: a payment is made from one mint's money, so the balance may not be payable at
     * once. And what each mint can pay, to pick one.
     */
    private suspend fun readLimits() {
        val balance = wallet.balanceMsat.first()
        val most = wallet.sendableNoteMsat()
        val mints = wallet.sendMints()
        _state.update { it.copy(balanceMsat = balance, limitMsat = most.takeIf { m -> m < balance }, mints = mints) }
    }

    /** Back from the review to the input. */
    fun edit() {
        quoteJob?.cancel()
        _state.update { it.copy(preview = null, quote = null, quoting = false, result = null) }
    }

    fun pay() {
        val s = _state.value
        val preview = s.preview ?: return
        val amount = s.amountMsat ?: return
        if (!s.canPay) return
        _state.update { it.copy(paying = true) }
        viewModelScope.launch {
            val result = wallet.pay(preview, amount, s.comment.takeIf { preview.commentMaxLength > 0 })
            _state.update { it.copy(paying = false, result = result) }
        }
    }

    private fun requote(immediately: Boolean = false) {
        quoteJob?.cancel()
        val s = _state.value
        val preview = s.preview ?: return
        val amount = s.amountMsat
        if (amount == null) {
            _state.update { it.copy(quote = null, quoting = false) }
            return
        }
        _state.update { it.copy(quoting = true) }
        quoteJob = viewModelScope.launch {
            if (!immediately) delay(QUOTE_DEBOUNCE_MILLIS)
            val quote = wallet.quotePayment(preview, amount)
            _state.update { it.copy(quote = quote, quoting = false) }
        }
    }

    private companion object {
        const val QUOTE_DEBOUNCE_MILLIS = 300L
    }
}
