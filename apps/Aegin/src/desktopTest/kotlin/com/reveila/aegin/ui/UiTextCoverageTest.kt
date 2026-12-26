package com.reveila.aegin.ui

import com.reveila.aegin.ui.i18n.uiChineseTranslations
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guards the backlog localization catalog (`UiText.kt`):
 *  1. every literal wrapped with `uiText(...)` / `uiTextFor(...)` / `uiTextFormat(...)` / `uiTextFormatFor(...)`
 *     must have a Simplified Chinese entry, so nothing silently falls back to English;
 *  2. no bare `Text("Literal")` / `showAlert("Literal")` calls may be reintroduced in the Compose UI tree.
 */
class UiTextCoverageTest {

    private fun uiSourceDir(): File? {
        val candidates = listOf(
            File("src/commonMain/kotlin/com/reveila/aegin/ui"),
            File("apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui")
        )
        return candidates.firstOrNull { it.isDirectory }
    }

    private fun uiSources(): List<File> =
        uiSourceDir()?.walkTopDown()?.filter { it.isFile && it.extension == "kt" }
            ?.filter { it.name !in setOf("AeginStrings.kt", "UiText.kt") }
            ?.toList()
            .orEmpty()

    private fun unescape(sourceLiteral: String): String =
        sourceLiteral
            .replace("\\n", "\n")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

    @Test
    fun everyWrappedUiTextLiteralHasSimplifiedChineseTranslation() {
        val sources = uiSources()
        assertTrue(sources.isNotEmpty(), "UI sources not found from ${File("").absolutePath}")

        val callPattern = Regex("""uiText(?:For|Format|FormatFor)?\(\s*(?:[A-Za-z0-9_.]+,\s*)?"((?:[^"\\]|\\.)*)"""")
        val missing = sortedSetOf<String>()

        sources.forEach { file ->
            file.readText()
                .lines()
                .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") || it.trimStart().startsWith("import ") }
                .forEach { line ->
                    if (line.contains("uiText(") || line.contains("uiTextFor(") ||
                        line.contains("uiTextFormat(") || line.contains("uiTextFormatFor(")
                    ) {
                        callPattern.findAll(line).forEach { match ->
                            val raw = match.groupValues[1]
                            if (raw.contains('$')) return@forEach
                            val key = unescape(raw)
                            if (key.isBlank() || !key.contains(Regex("[A-Za-z]{2,}"))) return@forEach
                            if (!uiChineseTranslations.containsKey(key)) {
                                missing.add("${file.name}: $key")
                            }
                        }
                    }
                }
        }

        assertTrue(
            missing.isEmpty(),
            "Wrapped uiText literals without a Simplified Chinese translation:\n" + missing.joinToString("\n")
        )
    }

    @Test
    fun noBareDisplayLiteralsInComposeUi() {
        val sources = uiSources()
        assertTrue(sources.isNotEmpty(), "UI sources not found from ${File("").absolutePath}")

        // URL examples (e.g. "https://...") are language-neutral placeholders and stay as-is.
        val bareText = Regex("""\bText\("(?!https?://)([A-Za-z✓✕▶★↗][^"$]{2,})"""")
        val bareAlert = Regex("""showAlert\("([A-Za-z][^"$]{2,})"""")

        val offenders = mutableListOf<String>()
        sources.forEach { file ->
            file.readText().lines().forEachIndexed { index, line ->
                val trimmed = line.trimStart()
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("import ")) return@forEachIndexed
                if (bareText.containsMatchIn(line) || bareAlert.containsMatchIn(line)) {
                    offenders.add("${file.name}:${index + 1}: $trimmed")
                }
            }
        }

        assertTrue(
            offenders.isEmpty(),
            "Wrap display literals with uiText(...) / uiTextFormat(...):\n" + offenders.joinToString("\n")
        )
    }
}
