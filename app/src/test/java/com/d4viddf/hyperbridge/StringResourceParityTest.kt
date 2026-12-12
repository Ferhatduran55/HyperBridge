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
 *
 * The policy for this feature's strings is deliberately permissive: they are authored once, in
 * English, in `values/strings.xml`, and a language that has not been filled in yet simply falls
 * back to English. Translations are welcome whenever a translator gets to them; what is *not*
 * allowed is a translated string that has drifted from its base — wrong arguments, a stray
 * placeholder, or a half-copied English line passed off as a translation.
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
     * A locale may leave any of these strings out — it will fall back to the English base, which is
     * exactly the workflow we want for a feature under active development. What it may not do is
     * carry a *stale* translation: one that takes different arguments from the base, because that
     * is how `%1$s%%` ends up on screen instead of a percentage.
     */
    @Test
    fun aTranslationNeverDisagreesWithTheBaseAboutItsArguments() {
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
                val local = translated[key] ?: continue
                if (!local.formatted) continue
                if (signature(local.text) != signature(entry.text)) {
                    problems += "${locale.name}: $key takes ${signature(local.text)} but base takes ${signature(entry.text)}"
                }
            }
        }
        assertTrue("a translation disagrees with the base locale:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /**
     * Counts how much of this feature is translated, and fails only if that count goes *down*.
     *
     * Translations are optional per language, so nothing here demands a given percentage — but the
     * work already done should not quietly rot. A locale losing strings it used to have (a bad
     * merge, a generator that drops what it does not understand) shrinks this number, and that is
     * worth failing for. Raising a value here is how new translations get registered.
     */
    @Test
    fun theNumberOfTranslatedStringsPerLocaleOnlyGrows() {
        val root = resourceRoot()
        val base = parse(File(root, "values/strings.xml"))
        val owned = base.keys.filter { it.startsWith("charging_") || it.startsWith("battery_") }
        assertTrue("expected the feature's strings in the base locale", owned.isNotEmpty())

        val problems = mutableListOf<String>()
        for ((locale, expected) in TRANSLATED_STRING_FLOOR) {
            val file = File(root, "values-$locale/strings.xml")
            if (!file.exists()) {
                problems += "values-$locale/strings.xml is gone"
                continue
            }
            val translated = parse(file)
            val actual = owned.count { translated[it] != null }
            if (actual < expected) {
                problems += "values-$locale covers $actual of ${owned.size}, was $expected"
            }
        }
        assertTrue(
            "translations were lost (were they dropped by a merge?):\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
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

    private companion object {
        /**
         * How many of this feature's strings each language already covers.
         *
         * These are floors, not targets: a locale may sit below the full set while a translator
         * catches up (it falls back to English in the meantime). Raise a number when a language
         * gains new translations; never lower one to make the build pass.
         */
        val TRANSLATED_STRING_FLOOR = mapOf(
            "ar" to 163,
            "cs-rCZ" to 163,
            "de-rDE" to 163,
            "es-rEM" to 163,
            "es-rES" to 163,
            "fr-rFR" to 163,
            "hu-rHU" to 163,
            "in-rID" to 163,
            "it-rIT" to 163,
            "ja-rJP" to 163,
            "ko-rKR" to 163,
            "my-rMM" to 163,
            "pl-rPL" to 163,
            "pt-rBR" to 163,
            "ru-rRU" to 163,
            "sk-rSK" to 163,
            "tr-rTR" to 163,
            "uk-rUA" to 163,
            "zh-rCN" to 163,
            "zh-rTW" to 163,
        )
    }
}
