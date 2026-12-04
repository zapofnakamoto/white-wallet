package whitewallet.core.designsystem

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** A Lightning address at a Tor-only mint: most payers' wallets can't reach it, and it says so where it is chosen or shared. */
@RunWith(RobolectricTestRunner::class)
class TorOnlyWarningTest {
    @get:Rule val compose = createComposeRule()

    private val warning = RuntimeEnvironment.getApplication().getString(R.string.home_tor_only_warning)

    @Test
    fun anOnionHostWarns() {
        compose.setContent { TorOnlyAddressWarning("2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion") }
        compose.onNodeWithText(warning).assertExists()
    }

    @Test
    fun anAddressAtAnOnionHostWarns() {
        compose.setContent { TorOnlyAddressWarning("alice@abc.onion") }
        compose.onNodeWithText(warning).assertExists()
    }

    @Test
    fun aClearnetHostSaysNothing() {
        compose.setContent { TorOnlyAddressWarning("alice@mint.example") }
        compose.onNodeWithText(warning).assertDoesNotExist()
    }
}
