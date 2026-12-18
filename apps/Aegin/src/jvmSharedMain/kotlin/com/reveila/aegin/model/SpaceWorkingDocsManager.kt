package com.reveila.aegin.model

import java.io.File

/**
 * Manages per-Space Working Docs folders (`Documents/Reveila-Working/<spaceId>/`),
 * keeping temporary/active working source files strictly isolated from both the
 * read-only Reference Library (Knowledge Vault) and persistent AI Memory (AI Generated Docs).
 *
 * Reads directly from the OS filesystem on demand so files added or deleted externally
 * via Samsung My Files / Windows Explorer / Finder are reflected immediately.
 */
object SpaceWorkingDocsManager {

    fun sanitizeSpaceFolderName(spaceId: String): String {
        val cleaned = spaceId.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .trim('-', '.')
            .take(64)
        return cleaned.ifBlank { "main-space" }
    }

    /**
     * Resolves the Space's dedicated working folder inside [workingRootDir].
     * Creates the folder only when [createIfMissing] is true.
     */
    fun resolveSpaceDir(workingRootDir: File, spaceId: String, createIfMissing: Boolean = false): File {
        val dir = File(workingRootDir, sanitizeSpaceFolderName(spaceId))
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Live-scans a Space's Working Docs directory and builds a clean, size-gated prompt context block.
     * Returns empty string if the Space has no working docs on disk.
     */
    fun buildPromptContext(
        workingRootDir: File,
        spaceId: String,
        maxTotalChars: Int = 20_000,
        maxInlineFiles: Int = 10,
        textExtractor: (File) -> String = { VaultFileScanner.extractFileText(it) }
    ): String {
        val spaceDir = resolveSpaceDir(workingRootDir, spaceId, createIfMissing = false)
        if (!spaceDir.exists() || !spaceDir.isDirectory) return ""

        val files = VaultFileScanner.collectSupportedFiles(spaceDir)
        if (files.isEmpty()) return ""

        val extracted = files.map { item ->
            item.relativePath to textExtractor(item.file).trim()
        }
        val totalChars = extracted.sumOf { it.second.length }

        val sb = StringBuilder()
        sb.appendLine("[Space Working Docs Folder: ${spaceDir.absolutePath} | Files: ${files.size}]")
        sb.appendLine("Boundary Rule: These are active Space Working Docs (temporary source inputs for this Space). Do NOT modify the Reference Library; if the user asks to save insights or facts permanently, save them to AI Memory via vault_save_document.")

        if (files.size > maxInlineFiles || totalChars > maxTotalChars * 2) {
            sb.appendLine("Manifest (oversized working set — ask user to narrow or specify which file to focus on):")
            extracted.take(40).forEachIndexed { idx, (relPath, text) ->
                val preview = text.replace(Regex("\\s+"), " ").take(90)
                val status = if (text.isBlank()) "(no extractable text)" else "${text.length} chars — \"$preview\""
                sb.appendLine("${idx + 1}. $relPath ($status)")
            }
            return sb.toString().trim()
        }

        val perFileBudget = (maxTotalChars / files.size.coerceAtLeast(1)).coerceIn(800, 12_000)
        var used = sb.length
        for ((idx, pair) in extracted.withIndex()) {
            val (relPath, text) = pair
            if (text.isBlank()) {
                sb.appendLine("\n[Working File ${idx + 1}/${files.size}: $relPath] (no extractable text — likely image-only/scanned PDF)")
                continue
            }
            val remaining = (maxTotalChars - used).coerceAtLeast(0)
            if (remaining < 160) {
                sb.appendLine("\n[Working File ${idx + 1}/${files.size}: $relPath] (omitted due to context budget)")
                continue
            }
            val limit = minOf(perFileBudget, remaining)
            val body = if (text.length > limit) {
                text.take(limit) + "\n...[+${text.length - limit} chars omitted]"
            } else {
                text
            }
            val block = "\n[Working File ${idx + 1}/${files.size}: $relPath]\n$body\n"
            sb.append(block)
            used += block.length
        }
        return sb.toString().trim()
    }
}
