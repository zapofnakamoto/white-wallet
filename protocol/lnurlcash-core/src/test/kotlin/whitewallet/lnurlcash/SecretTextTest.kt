package whitewallet.lnurlcash

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [RevealsNoteSecret] guards what source code reads, but not the `toString` a data class gets from the compiler, which prints every
 * property: a log line or a string template would give out the secret without opting in. So this scans every app source (`src/main`) of the
 * repository and fails on a data class with a secret property that doesn't write its own `toString`, masking it ([Redaction.mask]).
 */
class SecretTextTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    private fun sources(): List<File> =
        root
            .walkTopDown()
            .onEnter { it.name != "build" && !it.name.startsWith(".") }
            .filter { it.isFile && it.extension == "kt" && "${File.separator}src${File.separator}main${File.separator}" in it.path }
            .toList()

    @Test
    fun `a data class with a secret writes its own text`() {
        val classes =
            sources().flatMap { file -> secretClasses(file.readText()).map { file.relativeTo(root).invariantSeparatorsPath to it } }
        assertTrue(classes.any { (_, it) -> it.name == "ReceivedNote" }, "the scan found the secret classes")
        assertEquals(emptyList(), classes.filterNot { it.second.ownText }.map { (path, it) -> "$path: ${it.name}" })
    }

    @Test
    fun `the scan tells a class that masks its secret from one that doesn't`() {
        val source =
            """
            data class Kept(val a: String, @property:RevealsNoteSecret val k1: String) {
                override fun toString(): String = "Kept(a=${'$'}a)"
            }
            data class Printed(val f: (Int) -> Int = { it }, @property:RevealsNoteSecret val k1: String) : Any()
            data class Public(val q: String) {
                override fun toString(): String = q
            }
            """
                .trimIndent()
        assertEquals(listOf(SecretClass("Kept", true), SecretClass("Printed", false)), secretClasses(source))
    }

    private data class SecretClass(val name: String, val ownText: Boolean)

    private companion object {
        val DATA_CLASS = Regex("""\bdata class (\w+)\s*(?:<[^>]*>)?\s*\(""")

        /** The data classes in [source] with a secret property in their constructor, and whether each writes its own `toString`. */
        fun secretClasses(source: String): List<SecretClass> =
            DATA_CLASS.findAll(source)
                .mapNotNull { match ->
                    val paramsEnd = closing(source, match.range.last, '(', ')')
                    if ("RevealsNoteSecret" !in source.substring(match.range.last, paramsEnd)) return@mapNotNull null
                    // The body, if any, opens before the next declaration.
                    val open = source.indexOf('{', paramsEnd).takeIf { it >= 0 && "class " !in source.substring(paramsEnd, it) }
                    val body = open?.let { source.substring(it, closing(source, it, '{', '}')) }.orEmpty()
                    SecretClass(match.groupValues[1], body.contains("override fun toString"))
                }
                .toList()

        /** The index after the [close] that matches the [open] at [start]. */
        fun closing(source: String, start: Int, open: Char, close: Char): Int {
            var depth = 0
            for (i in start until source.length) {
                if (source[i] == open) depth++
                if (source[i] == close && --depth == 0) return i + 1
            }
            return source.length
        }
    }
}
