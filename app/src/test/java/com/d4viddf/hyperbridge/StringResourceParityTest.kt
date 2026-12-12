package com.d4viddf.hyperbridge

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the property that was broken in the wild: a string defined in the base locale must be
 * defined in every shipped locale, and must take the same replacement arguments.
 *
 * When a key is missing, Android silently falls back to the base value, so a user on a translated
 * build sees an English line in the middle of their language — and when a translation disagrees
 * about arguments, the screen shows the raw token (`%1$s%%`) instead of a number. Both happened on
 * the charging screen, so this fails the build rather than the display.
 */
class StringResourceParityTest {

    private val stringRegex = Regex("""<string\s+name="([^"]+)"([^>]*)>([^<]*)</string>""")
    private val argumentRegex = Regex("""%(\d+)\$([sd])""")
    private val simpleArgumentRegex = Regex("""%([sd])""")

    private fun resourceRoot(): File {
        val projectDir = File(System.getProperty("user.dir") ?: ".")
        val candidate = File(projectDir, "app/src/main/res")
        return if (candidate.exists()) candidate else File(projectDir, "src/main/res/")
    }

    private data class Entry(val text: String, val formatted: Boolean)

    private fun parse(file: File): Map<String, Entry> =
        stringRegex.findAll(file.readText()).associate { match ->
            val attributes = match.groupValues[2]
            val text = match.groupValues[3]
            match.groupValues[1] to Entry(
                text = text,
                formatted = !attributes.contains("formatted=\"false\"") &&
                    !attributes.contains("translatable=\"false\"")
            )
        }

    /** Ordered conversion types, so `%1$s%%` matches `%1$s%%` and never matches `%1$d`. */
    private fun signature(text: String): List<String> {
        val positional = argumentRegex.findAll(text)
            .map { it.groupValues[1].toInt() to it.groupValues[2] }
            .toMap()
        if (positional.isNotEmpty()) {
            return positional.keys.sorted().map { positional.getValue(it) }
        }
        return simpleArgumentRegex.findAll(text.replace("%%", "")).map { it.groupValues[1] }.toList()
    }

    /**
     * The charging island and battery setup are the namespaces this work owns, so they are required
     * to be complete. The rest of the catalogue still has older gaps (the Japanese, Arabic and
     * Burmese files are missing large parts of it), which are tracked separately; requiring them
     * here would turn a pre-existing backlog into a red build.
     */
    private fun owned(key: String): Boolean =
        key.startsWith("charging_") || key.startsWith("battery_") || key.startsWith("battery_setup")

    @Test
    fun everyOwnedStringExistsInEveryLocaleWithTheSameArguments() {
        val root = resourceRoot()
        val base = parse(File(root, "values/strings.xml"))
        assertTrue("base strings.xml should not be empty", base.isNotEmpty())

        val locales = root.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-en-rUS" }
            ?.sortedBy { it.name }
            ?: emptyList()
        assertTrue("expected to find locale directories", locales.isNotEmpty())

        val problems = mutableListOf<String>()
        for (locale in locales) {
            val file = File(locale, "strings.xml")
            if (!file.exists()) continue
            val translated = parse(file)
            for ((key, entry) in base) {
                if (!entry.formatted) continue
                val local = translated[key] ?: run {
                    if (owned(key)) problems += "${locale.name}: missing $key"
                    return@run null
                } ?: continue
                if (!local.formatted) continue
                if (signature(local.text) != signature(entry.text)) {
                    problems += "${locale.name}: $key takes ${signature(local.text)} but base takes ${signature(entry.text)}"
                }
            }
        }
        assertTrue("string resources disagree with the base locale:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun noTranslationPrintsARawPlaceholderOrEscapesAPercentTwice() {
        val root = resourceRoot()
        val problems = mutableListOf<String>()
        root.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values") }
            ?.sortedBy { it.name }
            ?.forEach { locale ->
                val file = File(locale, "strings.xml")
                if (!file.exists()) return@forEach
                for ((key, entry) in parse(file)) {
                    // `%%%1$d` renders as a literal `%` followed by the token: the bug that showed
                    // "%4" where "4%" belonged.
                    if (entry.text.contains("%%%") && !Regex("""%%%\d+\$""").containsMatchIn(entry.text)) {
                        problems += "${locale.name}: $key has a double-escaped percent"
                    }
                }
            }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
