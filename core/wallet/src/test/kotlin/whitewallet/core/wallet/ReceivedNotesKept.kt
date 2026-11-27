package whitewallet.core.wallet

import kotlinx.coroutines.flow.first
import whitewallet.core.model.ReceivedNote

/** The active account's received notes in every state, as the store keeps them: [Wallet.receivedNotes] leaves claimed ones out. */
internal suspend fun Wallet.keptReceivedNotes(): List<ReceivedNote> = store.receivedNotes(activeId()).first()
