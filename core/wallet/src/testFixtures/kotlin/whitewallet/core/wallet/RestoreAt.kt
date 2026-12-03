package whitewallet.core.wallet

import kotlinx.coroutines.flow.first
import whitewallet.core.model.NoteState
import whitewallet.core.model.SetupStep

/** A wallet restored and its mint looked through ([restoreAt]): its first account, and what that holds at the mint. */
data class RestoredAt(val accountId: String, val notes: Int, val balanceMsat: Long)

/**
 * Restores [phrase] and adds the mint at [host], as the app's setup does in two steps ([Wallet.restore], then [Wallet.addMint], whose scan
 * [onProgress] follows), on to its address step. Throws if the phrase isn't restored or the mint's scan doesn't come to its end: a test of
 * those goes through the two steps itself.
 */
suspend fun Wallet.restoreAt(phrase: String, host: String, accountName: String, onProgress: (ScanProgress) -> Unit = {}): RestoredAt {
    val restored = restore(phrase, accountName)
    check(restored is RestoreResult.Restored) { "not restored: $restored" }
    val added = addMint(host, onProgress = onProgress)
    check(added is ConnectResult.Connected) { "the mint wasn't added, or its scan stopped: $added" }
    setSetupStep(SetupStep.Address)
    val notes = store.notes(restored.accountId, setOf(NoteState.Outstanding)).first()
    return RestoredAt(restored.accountId, notes.size, notes.sumOf { it.amountMsat })
}
