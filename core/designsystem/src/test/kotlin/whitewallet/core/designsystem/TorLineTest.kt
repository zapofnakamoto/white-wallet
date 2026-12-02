package whitewallet.core.designsystem

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import whitewallet.core.model.TorNote

/** One phrasing for Tor on every screen: how far it is while starting, and a way to try again once it didn't start. */
@RunWith(RobolectricTestRunner::class)
class TorLineTest {
    @get:Rule val compose = createComposeRule()

    private fun text(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun torStartingShowsPercent() {
        compose.setContent { TorLine(TorNote.Connecting(60), onRetry = {}) }
        compose.onNodeWithText(text(R.string.tor_connecting, 60)).assertExists()
        compose.onNodeWithText(text(R.string.try_again)).assertDoesNotExist()
    }

    @Test
    fun torFailedShowsRetry() {
        var retried = 0
        compose.setContent { TorLine(TorNote.Failed, onRetry = { retried++ }) }
        compose.onNodeWithText(text(R.string.tor_failed)).assertExists()
        compose.onNodeWithText(text(R.string.try_again)).performClick()
        assertEquals(1, retried)
    }

    @Test
    fun torFailedWithNothingToTryHasNoButton() {
        compose.setContent { TorLine(TorNote.Failed, onRetry = null) }
        compose.onNodeWithText(text(R.string.tor_failed)).assertExists()
        compose.onNodeWithText(text(R.string.try_again)).assertDoesNotExist()
    }
}
