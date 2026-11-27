package whitewallet.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.test.runTest

/** Each edit rewrites the whole `settings` DataStore: a setting is passed on only when it changed. */
class DataStorePreferencesTest {
    private val file = File.createTempFile("settings", ".preferences_pb").apply { delete() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val preferences = DataStorePreferences(PreferenceDataStoreFactory.create(scope = scope) { file })

    @AfterTest
    fun close() {
        scope.cancel()
        file.delete()
    }

    @Test
    fun `editing one setting passes on no other`() = runTest {
        // Values come in order: the other edits come before the last one, so a repeat would show before it.
        val passedOn =
            scope.async(start = CoroutineStart.UNDISPATCHED) {
                preferences.balanceHidden.runningFold(emptyList<Boolean>()) { seen, it -> seen + it }.first { true in it }
            }
        preferences.setDeveloperMode(true)
        preferences.setNotesSort("amount")
        preferences.setBalanceHidden(true)
        assertEquals(listOf(false, true), passedOn.await())
    }
}
