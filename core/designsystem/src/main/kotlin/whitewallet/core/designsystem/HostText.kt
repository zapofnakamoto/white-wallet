package whitewallet.core.designsystem

import android.content.Context
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttp
import whitewallet.lnurl.Lnurl

/**
 * A mint's host, the part that tells it from others bolder ([distinctiveName]: "mint.**example**.com"), so a look-alike host stands out.
 * Too long for its line, it breaks after a dot ("mint." / "example"), never inside a name: Android doesn't break there by itself. Read
 * aloud and found by tests as the host itself. A name on its own, never inside a sentence. A Tor-only host (an onion service) carries a
 * "Tor" label after it, read aloud with it.
 *
 * An onion name is whole unless [shortOnion] ([shortenedOnion]): only where the mint is already in the wallet and nothing is decided on its
 * name, since the name is the mint's key and a look-alike is cheap to make for a few of its letters. Wherever a mint is first met (added,
 * claimed from, paid to) and on its own page, it is whole.
 */
@Composable
fun HostText(host: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, shortOnion: Boolean = false) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val context = LocalContext.current.applicationContext
    val weight = style.fontWeight ?: FontWeight.Normal
    val torLabel = stringResource(R.string.tor_label).takeIf { Lnurl.isOnion(host) }
    // The text's own colour where it has one (a mint's card), else the quieter one of a line's second part.
    val labelColor = style.color.takeOrElse { MaterialTheme.colorScheme.onSurfaceVariant }
    val shown = if (shortOnion) shortenedOnion(host) else host
    val text =
        remember(shown, weight, torLabel, labelColor) {
            // Before the first lookup: a list OkHttp failed to read stays unread for the whole process.
            publicSuffixes(context)
            val name = distinctiveName(shown)
            buildAnnotatedString {
                if (name == null) append(breakable(shown))
                else {
                    append(breakable(shown.substring(0, name.first)))
                    // Two weight steps over the rest: one is hard to see on a phone.
                    withStyle(SpanStyle(fontWeight = FontWeight((weight.weight + 200).coerceAtMost(900)))) {
                        append(breakable(shown.substring(name)))
                    }
                    append(breakable(shown.substring(name.last + 1)))
                }
                // Kept with the name's end: a no-break space before it.
                torLabel?.let {
                    withStyle(SpanStyle(color = labelColor, fontWeight = FontWeight.Normal)) { append("\u00A0\u00B7\u00A0$it") }
                }
            }
        }
    Text(
        text,
        modifier.clearAndSetSemantics {
            this.text = AnnotatedString(host)
            torLabel?.let { contentDescription = "$shown, $it" }
            getTextLayoutResult { results -> layout?.let(results::add) != null }
        },
        style = style,
        onTextLayout = { layout = it },
    )
}

internal fun breakable(text: String) = text.replace(".", ".​")

/** A v3 onion name: 56 letters of the key, a label of its own, then ".onion" and maybe a port. */
private val onionName = Regex("(^|\\.|@)([a-z2-7]{56})(\\.onion(:\\d+)?)$", RegexOption.IGNORE_CASE)

/**
 * [host] with its onion name (a v3 one) shortened to its first 10 letters and last 3: "2gzyxa5ihm…wid.onion". More from the start, as the
 * last letter is always "d" (the version) and the two before it a checksum. Any other host as it is. A Lightning address at such a mint
 * ("name@…") is shortened the same way.
 */
fun shortenedOnion(host: String): String =
    onionName.replace(host) { m ->
        val (dot, label, rest) = m.destructured
        "$dot${label.take(10)}…${label.takeLast(3)}$rest"
    }

/**
 * Where in [host] (a port allowed) the name sits that was registered, the one that tells it from others: "example" in "mint.example.com"
 * and "mint.example.co.uk" (public suffixes known), as written (Unicode or punycode, any case). Null for an IP address, `localhost`, or a
 * host that is a public suffix itself: nothing there is emphasised.
 */
internal fun distinctiveName(host: String): IntRange? {
    if (host.startsWith("[")) return null
    // A trailing dot (the root) is no label of its own.
    val name = host.substringBefore(':').trimEnd('.')
    if (name.all { it.isDigit() || it == '.' }) return null
    // The public suffix list, from OkHttp (read once, at the app's start: [warmHostText]).
    val registered = runCatching { "http://$name/".toHttpUrlOrNull()?.topPrivateDomain() }.getOrNull() ?: return null
    val labels = name.split('.')
    val index = labels.size - registered.split('.').size
    if (index !in labels.indices) return null
    val start = labels.take(index).sumOf { it.length + 1 }
    return start until start + labels[index].length
}

/**
 * Reads the public suffix list, off the main thread at the app's start, so the first [HostText] doesn't wait for it. OkHttp reads it
 * through [context]: on a phone its startup initializer hands it over too, a test (Robolectric runs none) has only this.
 */
fun warmHostText(context: Context) {
    publicSuffixes(context)
    distinctiveName("mint.example.com")
}

@Volatile private var suffixesReadable = false

/** Hands OkHttp the app's [context] once, so it can read the public suffix list; cheap after the first call. */
private fun publicSuffixes(context: Context) {
    if (suffixesReadable) return
    OkHttp.initialize(context.applicationContext)
    suffixesReadable = true
}
