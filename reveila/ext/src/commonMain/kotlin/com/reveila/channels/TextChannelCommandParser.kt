package com.reveila.channels

import com.reveila.ai.KnowledgeVault

/**
 * Parsed slash command from a text-only chat channel (Email, Slack, Teams, WhatsApp, etc.).
 */
data class ParsedSlashCommand(
    val command: String,
    val args: String
)

/**
 * Result of resolving `@file` / `@folder` references in a text-only chat message against [KnowledgeVault].
 */
data class ResolvedVaultReferences(
    val originalText: String,
    val normalizedPrompt: String,
    val matchedScopePaths: List<String>,
    val unresolvedTokens: List<String>
)

/**
 * Channel-agnostic parser for text-only chat interfaces:
 * - `/command [args]` for instant deterministic control (`/stop`, `/kill`, `/status`, `/tasks`, `/files`, `/model`, `/approve`, `/deny`, `/help`)
 * - `@file` / `@folder` / `@"File Name.pdf"` references resolved directly against [KnowledgeVault] (ignoring email addresses like `alice@example.com`).
 */
object TextChannelCommandParser {

    private val slashCommandRegex = Regex("^/([a-zA-Z][a-zA-Z0-9_-]*)(?:\\s+(.*))?$", RegexOption.DOT_MATCHES_ALL)

    // Matches @"quoted path", @'quoted path', or @path/to/file.ext when preceded by start-of-string or whitespace/opening-punct
    private val atReferenceRegex = Regex(
        "(?:^|(?<=[\\s(\\[{,:;]))@(?:\"([^\"]+)\"|'([^']+)'|([A-Za-z0-9_./\\\\-]+))"
    )

    fun parseSlashCommand(text: String): ParsedSlashCommand? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return null
        val match = slashCommandRegex.matchEntire(trimmed) ?: return null
        val cmd = match.groupValues[1].lowercase()
        val args = match.groupValues.getOrNull(2)?.trim().orEmpty()
        return ParsedSlashCommand(command = cmd, args = args)
    }

    fun extractReferenceTokens(text: String): List<String> {
        val tokens = LinkedHashSet<String>()
        for (m in atReferenceRegex.findAll(text)) {
            val raw = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
                .trim()
                .trimEnd('.', ',', ';', ':', '?', '!', ')', ']')
            if (raw.isNotEmpty() && !raw.contains("@")) {
                tokens.add(raw)
            }
        }
        return tokens.toList()
    }

    fun resolveVaultReferences(text: String, vault: KnowledgeVault?): ResolvedVaultReferences {
        val tokens = extractReferenceTokens(text)
        if (tokens.isEmpty() || vault == null) {
            return ResolvedVaultReferences(
                originalText = text,
                normalizedPrompt = text,
                matchedScopePaths = emptyList(),
                unresolvedTokens = if (vault == null) tokens else emptyList()
            )
        }

        val allDocs = runCatching { vault.listDocumentsInScope(emptyList()) }.getOrDefault(emptyList())
        val matchedScopes = LinkedHashSet<String>()
        val unresolved = mutableListOf<String>()

        for (rawToken in tokens) {
            val needle = rawToken.replace('\\', '/').trim().trimStart('/')
            if (needle.isEmpty()) continue

            // 1. Exact file relative path or id
            val exactDoc = allDocs.firstOrNull {
                it.relativePath.equals(needle, ignoreCase = true) ||
                    it.id.equals(needle, ignoreCase = true)
            }
            if (exactDoc != null) {
                matchedScopes.add(exactDoc.relativePath)
                continue
            }

            // 2. Folder prefix match (e.g. @expenses or @Documents/Q4)
            val folderPrefix = "${needle.trimEnd('/')}/"
            val folderDocs = allDocs.filter {
                it.relativePath.startsWith(folderPrefix, ignoreCase = true)
            }
            if (folderDocs.isNotEmpty()) {
                matchedScopes.add(folderPrefix)
                continue
            }

            // 3. Exact filename suffix or title match (e.g. @budget.md or @q4-report)
            val fileMatches = allDocs.filter {
                it.relativePath.endsWith("/$needle", ignoreCase = true) ||
                    it.title.equals(needle, ignoreCase = true) ||
                    it.relativePath.substringAfterLast('/').substringBeforeLast('.').equals(needle, ignoreCase = true)
            }
            if (fileMatches.isNotEmpty()) {
                fileMatches.forEach { matchedScopes.add(it.relativePath) }
                continue
            }

            // 4. Case-insensitive path/title substring fallback
            val fuzzyMatches = allDocs.filter {
                it.relativePath.contains(needle, ignoreCase = true) ||
                    it.title.contains(needle, ignoreCase = true)
            }
            if (fuzzyMatches.isNotEmpty()) {
                fuzzyMatches.take(5).forEach { matchedScopes.add(it.relativePath) }
                continue
            }

            unresolved.add(rawToken)
        }

        val normalizedPrompt = buildString {
            append(text.trim())
            if (matchedScopes.isNotEmpty()) {
                append("\n\n[Referenced Knowledge Vault Scope: ")
                append(matchedScopes.joinToString(", "))
                append("]")
            }
        }

        return ResolvedVaultReferences(
            originalText = text,
            normalizedPrompt = normalizedPrompt,
            matchedScopePaths = matchedScopes.toList(),
            unresolvedTokens = unresolved
        )
    }

    const val FOOTER_HINT: String =
        "Tip: Use @file to reference Vault docs, or send /help for commands (/status, /files, /model, /stop, /kill)."

    fun appendHintFooter(reply: String, isHelpCommand: Boolean = false): String {
        val trimmed = reply.trim()
        if (isHelpCommand || trimmed.isEmpty() || trimmed.contains("/help", ignoreCase = true)) {
            return trimmed
        }
        return "$trimmed\n\n---\n$FOOTER_HINT"
    }

    fun helpText(): String = buildString {
        appendLine("Aegin Text Commands & @References:")
        appendLine()
        appendLine("Commands:")
        appendLine("  /status             — Active model, running/waiting tasks, pending approvals, Vault stats")
        appendLine("  /tasks              — List active, scheduled, and waiting-approval background tasks")
        appendLine("  /files [folder]     — List files in your Knowledge Vault (alias: /vault)")
        appendLine("  /model [name|list]  — Show, list, or switch your active model (e.g. /model DeepSeek, /model Auto)")
        appendLine("  /stop               — Abort active on-device inference immediately")
        appendLine("  /kill [taskId|all]  — Stop active inference, kill a background task, or engage Global Kill Switch")
        appendLine("  /approve <code>     — Approve a pending tool, governance, or task request")
        appendLine("  /deny <code>        — Cancel a pending request")
        appendLine("  /help               — Show this command reference")
        appendLine()
        appendLine("File & Folder References:")
        appendLine("  Use @file or @folder in any prompt to focus Aegin on specific Knowledge Vault items:")
        append("  e.g. \"Summarize @expenses/q4.pdf\" or \"Extract action items from @\"Project Plan.docx\"\"")
    }
}
