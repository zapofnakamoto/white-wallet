package whitewallet.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

// Native graphics: lines break as on a phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HostTextTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aHostTooLongForItsLineBreaksAfterADotNotMidName() {
        compose.setContent { Box(Modifier.width(60.dp)) { HostText("mint.example") } }
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("mint.example").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layout)
        val text = layout.single().layoutInput.text.text
        val lines =
            (0 until layout.single().lineCount).map { text.substring(layout.single().getLineStart(it), layout.single().getLineEnd(it)) }
        assertEquals(listOf("mint.", "example"), lines.map { it.filter { c -> c != '\u200B' } })
    }

    @Test
    fun itIsReadAndFoundAsTheHostItself() {
        compose.setContent { HostText("mint.example") }
        compose.onNodeWithText("mint.example").assertExists()
    }

    // As the app does at its start: OkHttp reads the public suffix list through the app.
    @Before fun readPublicSuffixes() = warmHostText(RuntimeEnvironment.getApplication())

    @Test
    fun theRegisteredNameIsEmphasisedPublicSuffixesKnown() {
        fun emphasised(host: String) = distinctiveName(host)?.let(host::substring)
        assertEquals("example", emphasised("mint.example.com"))
        assertEquals("example", emphasised("mint.example.co.uk"))
        assertEquals("harbor", emphasised("mint.harbor.example"))
        // A suffix anyone can register under: the name under it tells mints apart.
        assertEquals("mymint", emphasised("mymint.fly.dev"))
        assertEquals(null, emphasised("fly.dev"))
        assertEquals("example", emphasised("mint.example.com:3338"))
        assertEquals("example", emphasised("mint.example.com."))
        assertEquals("Example", emphasised("Mint.Example.COM"))
        assertEquals("münze", emphasised("mint.münze.de"))
        assertEquals("xn--mnze-0ra", emphasised("mint.xn--mnze-0ra.de"))
    }

    @Test
    fun addressesAndSingleNamesAreNotEmphasised() {
        assertEquals(null, distinctiveName("192.168.1.20:3338"))
        assertEquals(null, distinctiveName("[::1]:3338"))
        assertEquals(null, distinctiveName("localhost:8111"))
        assertEquals(null, distinctiveName("mint"))
    }

    private val onion = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion"

    private fun label() = RuntimeEnvironment.getApplication().getString(R.string.tor_label)

    @Test
    fun onionHostShowsTorLabel() {
        compose.setContent { HostText(onion) }
        // Found as the host itself; read aloud with its label.
        compose.onNodeWithText(onion).assertExists()
        compose.onNodeWithContentDescription("$onion, ${label()}").assertExists()
        assertEquals(true, shownText(onion).endsWith(label()))
    }

    @Test
    fun anOnionNameIsWholeUnlessShortened() {
        compose.setContent { HostText(onion) }
        assertEquals("$onion\u00A0\u00B7\u00A0${label()}", shownText(onion))
    }

    @Test
    fun aShortenedOnionNameIsFoundAsItselfAndReadShort() {
        compose.setContent { HostText(onion, shortOnion = true) }
        val short = "2gzyxa5ihm\u2026wid.onion"
        compose.onNodeWithText(onion).assertExists()
        compose.onNodeWithContentDescription("$short, ${label()}").assertExists()
        assertEquals("$short\u00A0\u00B7\u00A0${label()}", shownText(onion))
    }

    @Test
    fun onlyAnOnionNameIsShortened() {
        val label = "2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid"
        assertEquals("2gzyxa5ihm\u2026wid.onion", shortenedOnion("$label.onion"))
        assertEquals("mint.2gzyxa5ihm\u2026wid.onion:8080", shortenedOnion("mint.$label.onion:8080"))
        assertEquals("2GZYXA5IHM\u2026WID.ONION", shortenedOnion("${label.uppercase()}.ONION"))
        assertEquals("mint.example.com", shortenedOnion("mint.example.com"))
        assertEquals("ada@2gzyxa5ihm\u2026wid.onion", shortenedOnion("ada@$label.onion"))
        assertEquals("ada@mint.example.com", shortenedOnion("ada@mint.example.com"))
        assertEquals("Savings", shortenedOnion("Savings"))
        // Not a v3 name (56 letters): left whole.
        assertEquals("abcdef.onion", shortenedOnion("abcdef.onion"))
        assertEquals("$label.onion.example.com", shortenedOnion("$label.onion.example.com"))
    }

    @Test
    fun theLabelTakesTheColourOfItsText() {
        compose.setContent { HostText(onion, style = TextStyle(color = Color.Red)) }
        val text = layoutOf(onion).layoutInput.text
        val labelAt = text.text.lastIndexOf(label())
        val colours = text.spanStyles.filter { it.start <= labelAt && labelAt < it.end }.map { it.item.color }
        assertEquals(listOf(Color.Red), colours)
    }

    @Test
    fun aClearnetHostHasNoLabel() {
        compose.setContent { HostText("mint.example") }
        assertEquals(false, shownText("mint.example").endsWith(label()))
    }

    @Test
    fun labelFitsBesideLongOnionName() {
        compose.setContent { Box(Modifier.width(280.dp)) { HostText(onion) } }
        val layout = layoutOf(onion)
        val text = layout.layoutInput.text.text
        val lines = (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
        // The label whole on the last line, nothing cut.
        assertEquals(lines.toString(), true, lines.last().trimEnd().endsWith(label()))
        assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
        assertEquals(false, layout.hasVisualOverflow)
    }

    private fun layoutOf(host: String): TextLayoutResult {
        val layout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(host).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layout)
        return layout.single()
    }

    private fun shownText(host: String) = layoutOf(host).layoutInput.text.text.filter { it != '\u200B' }
}
