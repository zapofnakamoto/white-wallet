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
import whitewallet.core.model.TorStatus

/** "Connect through Tor" on the Security page: one switch, and what it does. */
@RunWith(RobolectricTestRunner::class)
class SecuritySettingsTorTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        tor: Boolean?,
        status: TorStatus? = null,
        torOnlyMints: Boolean = false,
        newIdentity: Boolean = false,
        onNewIdentity: () -> Unit = {},
        onTryAgain: () -> Unit = {},
        onTor: (Boolean) -> Unit = {},
    ) = compose.setContent {
        SecuritySettingsScreen(
            onTryTorAgain = onTryAgain,
            newTorIdentity = newIdentity,
            onNewTorIdentity = onNewIdentity,
            torStatus = status,
            torOnlyMints = torOnlyMints,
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
        show(tor = true, status = TorStatus.Starting(65))
        compose.onNodeWithText(text(DesignR.string.tor_connecting, 65)).assertExists()
    }

    @Test
    fun torReadySaysConnected() {
        show(tor = true, status = TorStatus.Ready)
        compose.onNodeWithText(text(DesignR.string.tor_connected)).assertExists()
    }

    @Test
    fun aNewIdentityIsOfferedWhileConnected() {
        var asked = 0
        show(tor = true, status = TorStatus.Ready, onNewIdentity = { asked++ })
        compose.onNodeWithText(text(R.string.security_tor_new_identity)).performClick()
        assertEquals(1, asked)
    }

    @Test
    fun noNewIdentityWhileTorIsNotConnected() {
        show(tor = true, status = TorStatus.Starting(65))
        compose.onNodeWithText(text(R.string.security_tor_new_identity)).assertDoesNotExist()
    }

    @Test
    fun aNewIdentityTakenIsSaidInPlaceOfTheButton() {
        show(tor = true, status = TorStatus.Ready, newIdentity = true)
        compose.onNodeWithText(text(R.string.security_tor_new_identity_done)).assertExists()
        compose.onNodeWithText(text(R.string.security_tor_new_identity)).assertDoesNotExist()
    }

    @Test
    fun aTorThatFailedCanBeTriedAgain() {
        var asked = 0
        show(tor = true, status = TorStatus.Failed, onTryAgain = { asked++ })
        compose.onNodeWithText(text(DesignR.string.try_again)).performClick()
        assertEquals(1, asked)
    }

    @Test
    fun noTryAgainWhileTorConnects() {
        show(tor = true, status = TorStatus.Starting(65))
        compose.onNodeWithText(text(DesignR.string.try_again)).assertDoesNotExist()
    }

    @Test
    fun torFailedSaysSo() {
        show(tor = true, status = TorStatus.Failed)
        compose.onNodeWithText(text(DesignR.string.tor_failed)).assertExists()
    }

    @Test
    fun theStatusShowsWhileTheWalletUsesTorAndThePhoneIsOnline() {
        assertEquals(TorStatus.Ready, securityTorStatus(on = true, usesTor = true, status = TorStatus.Ready, phoneOffline = false))
        // Off, with a Tor-only mint: Tor runs for that mint, and Home's mark leads here.
        assertEquals(TorStatus.Ready, securityTorStatus(on = false, usesTor = true, status = TorStatus.Ready, phoneOffline = false))
        assertEquals(null, securityTorStatus(on = false, usesTor = false, status = TorStatus.Ready, phoneOffline = false))
        assertEquals(null, securityTorStatus(on = null, usesTor = false, status = TorStatus.Ready, phoneOffline = false))
        // Offline: Tor can't connect; nothing to say here.
        assertEquals(null, securityTorStatus(on = true, usesTor = true, status = TorStatus.Failed, phoneOffline = true))
    }

    @Test
    fun switchedOffWithATorOnlyMintSaysOnlyThoseGoThroughTor() {
        show(tor = false, status = TorStatus.Ready, torOnlyMints = true)
        compose.onNodeWithText(text(R.string.security_tor_mints_only)).assertExists()
        compose.onNodeWithText(text(DesignR.string.tor_connected)).assertExists()
    }

    @Test
    fun switchedOnSaysNothingAboutTorOnlyMints() {
        show(tor = true, status = TorStatus.Ready)
        compose.onNodeWithText(text(R.string.security_tor_mints_only)).assertDoesNotExist()
    }

    @Test
    fun torNotRunningSaysNotConnected() {
        // Tor starts with the app while the switch is on: off then means it stopped, as Home's mark says.
        show(tor = true, status = TorStatus.Off)
        compose.onNodeWithText(text(DesignR.string.tor_not_connected)).assertExists()
        compose.onNodeWithText(text(DesignR.string.tor_connected)).assertDoesNotExist()
    }

    @Test
    fun switchedOffSaysNothingAboutTor() {
        show(tor = false, status = null)
        compose.onNodeWithText(text(DesignR.string.tor_not_connected)).assertDoesNotExist()
    }
}
