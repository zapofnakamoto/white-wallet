package whitewallet.core.data

import kotlinx.coroutines.flow.Flow
import whitewallet.core.model.Note
import whitewallet.core.model.NoteState
import whitewallet.core.model.ReceivedNote
import whitewallet.core.model.ReceivedState
import whitewallet.core.wallet.WalletStore

/** Tests only: every note the account has had, spent ones too. The app reads notes by state, as spent ones are kept for good. */
fun WalletStore.notes(accountId: String): Flow<List<Note>> = notes(accountId, NoteState.entries.toSet())

/** Tests only: every received note the account keeps, in any state, newest first. The app reads them by state. */
fun WalletStore.receivedNotes(accountId: String): Flow<List<ReceivedNote>> = receivedNotes(accountId, ReceivedState.entries.toSet())
