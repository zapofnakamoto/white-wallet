package whitewallet.feature.settings

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import whitewallet.core.designsystem.R as DesignR
import whitewallet.core.model.TorNote

/** "Connect through Tor" on the Security page: one switch, and what it does. */
@RunWith(RobolectricTestRunner::class)
class SecuritySettingsTorTest {
    @get:Rule val compose = createComposeRule()

    private fun show(tor: Boolean?, note: TorNote? = null, onTor: (Boolean) -> Unit = {}) = compose.setContent {
        SecuritySettingsScreen(
            torNote = note,
            appLock = false,
            available = true,
            onBack = {},
            onAppLock = {},
            connectThroughTor = tor,
            onConnectThroughTor = onTor,
        )
    }

    @Test
    fun theSwitchSaysWhatItDoesAndThatTheFirstConnectionTakesAWhile() {
        show(tor = false)
        compose.onNodeWithText(text(R.string.security_tor)).assertExists()
        compose.onNodeWithText(text(R.string.security_tor_hint)).assertExists()
        compose.onNodeWithTag(TOR_SWITCH).assertIsOff()
    }

    @Test
    fun turningItOnIsPassedOn() {
        var chosen: Boolean? = null
        show(tor = false) { chosen = it }
        compose.onNodeWithTag(TOR_SWITCH).performClick()
        assertEquals(true, chosen)
    }

    @Test
    fun onShowsOn() {
        show(tor = true)
        compose.onNodeWithTag(TOR_SWITCH).assertIsOn()
    }

    @Test
    fun noSwitchWhileTheSettingIsUnread() {
        show(tor = null)
        compose.onNodeWithText(text(R.string.security_tor)).assertDoesNotExist()
    }

    @Test
    fun torStartingShowsPercent() {
        show(tor = true, note = TorNote.Connecting(65))
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 65)).assertExists()
    }

    @Test
    fun torFailedSaysSo() {
        show(tor = true, note = TorNote.Failed)
        compose.onNodeWithText(text(DesignR.string.tor_failed)).assertExists()
    }
}
