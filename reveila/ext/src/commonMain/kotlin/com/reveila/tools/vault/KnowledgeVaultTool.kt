package com.reveila.tools.vault
import com.reveila.ai.KnowledgeVault
import com.reveila.ai.ReveilaTool

/**
 * ReveilaTool exposing exhaustive Knowledge Vault inspection, multi-file folder dossiers
 * (for relationship, cause-effect, and top-N aggregation analysis), and full document reads.
 */
class KnowledgeVaultTool(
    private val knowledgeVaultProvider: () -> KnowledgeVault?
) : ReveilaTool {

    override fun getName(): String = "knowledge_vault"

    override fun getDescription(): String = """
        PRIMARY tool for inspecting the user's Reference Library (curated, read-only truth docs) and Space Working Docs (active source files like statements, invoices, notes, PDFs, DOCX, CSV).
        Workflow: Use catalog-first navigation — list_files / search / grep to locate the exact relevant files, then read_file (with offset pagination if needed) instead of dumping huge folders.
        Commands:
        - list_files: { "action": "list_files", "folder": "optional subfolder like expenses/" } (lists all indexed folders and files with modification timestamps and NEW/UPDATED/UNCHANGED status)
        - recent_changes: { "action": "recent_changes", "folder": "optional subfolder", "sinceHours": 24, "advanceCheckpoint": true } (returns deterministic New, Updated, and Deleted files since the last watch checkpoint or lookback window)
        - analyze_folder: { "action": "analyze_folder", "folder": "expenses/" } (reads files in a bounded folder; automatically returns a Catalog Manifest if the scope is too large for inline dump)
        - read_file: { "action": "read_file", "path": "expenses/electric-bill.pdf", "offset": 0, "maxChars": 24000 } (reads file content; if truncated, call again with the returned offset to read remaining pages until end of file)
        - grep: { "action": "grep", "path": "expenses/statement.pdf", "query": "RaceTrac|Walmart|fee", "maxMatches": 40, "contextLines": 1 } (searches EVERY line of a large file regardless of length — supports '|' OR terms)
        - search: { "action": "search", "query": "cloud hosting charges", "folder": "optional subfolder" }
    """.trimIndent()

    override fun execute(args: Map<String, Any?>): String {
        val vault = knowledgeVaultProvider()
            ?: return "KnowledgeVault is not initialized."

        val action = (args["action"] as? String)?.lowercase()?.trim()
            ?: when {
                args.containsKey("path") || args.containsKey("file") -> "read_file"
                args.containsKey("query") -> "search"
                args.containsKey("folder") -> "analyze_folder"
                else -> "list_files"
            }

        val folderArg = ((args["folder"] as? String)
            ?: (args["scope"] as? String)
            ?: (args["directory"] as? String))
            ?.trim()
            ?.replace('\\', '/')
            ?.trimStart('/')
            .orEmpty()

        val scopeList = if (folderArg.isNotBlank()) {
            val normalized = if (folderArg == "__ROOT__" || folderArg.endsWith("/") || folderArg.contains('.')) {
                folderArg
            } else {
                "$folderArg/"
            }
            listOf(normalized)
        } else {
            emptyList()
        }

        return try {
            when (action) {
                "list_files", "list", "folders" -> {
                    val folders = vault.listIndexedFolders()
                    val docs = vault.listDocumentsInScope(scopeList)
                    buildString {
                        appendLine("Indexed Folders (${folders.size}): ${folders.joinToString(", ").ifBlank { "(none)" }}")
                        appendLine("Files in Scope (${docs.size}):")
                        docs.forEachIndexed { idx, meta ->
                            appendLine("${idx + 1}. ${meta.relativePath} (${meta.length} chars, ${meta.chunkCount} chunks, modified=${vault.formatTimestamp(meta.lastModified)}, status=${meta.changeStatus})")
                        }
                    }.trim()
                }

                "recent_changes", "changes", "diff", "whats_new" -> {
                    val sinceHours = (args["sinceHours"] as? Number)?.toDouble()
                        ?: (args["hours"] as? Number)?.toDouble()
                    val sinceMs = if (sinceHours != null && sinceHours > 0.0) {
                        com.reveila.system.platform.PlatformSystem.currentTimeMillis() - (sinceHours * 3_600_000.0).toLong()
                    } else {
                        null
                    }
                    val advanceCheckpoint = (args["advanceCheckpoint"] as? Boolean)
                        ?: (sinceMs == null)
                    vault.getRecentChangesReport(
                        scopePaths = scopeList,
                        sinceEpochMs = sinceMs,
                        advanceCheckpoint = advanceCheckpoint
                    )
                }

                "analyze_folder", "analyze", "dossier", "read_folder" -> {
                    val isLocalModel = (args["_modelClass"] as? String).equals("local", ignoreCase = true)
                    val defaultBudget = if (isLocalModel) 10_000 else 32_000
                    val maxBudgetCap = if (isLocalModel) 16_000 else 64_000
                    val maxTotal = (args["maxChars"] as? Number)?.toInt()?.coerceIn(4_000, maxBudgetCap) ?: defaultBudget
                    vault.buildFolderDossier(scopePaths = scopeList, maxTotalChars = maxTotal)
                }

                "read_file", "read", "open" -> {
                    val path = (args["path"] as? String)
                        ?: (args["file"] as? String)
                        ?: (args["docId"] as? String)
                        ?: (args["target"] as? String)
                        ?: return "Error: 'path' parameter is required for read_file."
                    val isLocalModel = (args["_modelClass"] as? String).equals("local", ignoreCase = true)
                    val defaultMaxChars = if (isLocalModel) 6_000 else 24_000
                    val maxCharsCap = if (isLocalModel) 10_000 else 60_000
                    val maxChars = (args["maxChars"] as? Number)?.toInt()?.coerceIn(1_000, maxCharsCap) ?: defaultMaxChars
                    val offset = (args["offset"] as? Number)?.toInt()
                        ?: (args["startChar"] as? Number)?.toInt()
                        ?: 0
                    vault.readDocumentContent(path, maxChars = maxChars, offset = offset)
                }

                "grep", "search_document", "search_file", "find_in_file" -> {
                    val path = (args["path"] as? String)
                        ?: (args["file"] as? String)
                        ?: (args["docId"] as? String)
                        ?: (args["target"] as? String)
                        ?: return "Error: 'path' parameter is required for grep."
                    val query = (args["query"] as? String)
                        ?: (args["q"] as? String)
                        ?: (args["pattern"] as? String)
                        ?: (args["text"] as? String)
                        ?: return "Error: 'query' parameter is required for grep."
                    val maxMatches = (args["maxMatches"] as? Number)?.toInt()?.coerceIn(1, 200) ?: 40
                    val contextLines = (args["contextLines"] as? Number)?.toInt()?.coerceIn(0, 3) ?: 1
                    vault.searchInDocument(
                        docIdOrPath = path,
                        query = query,
                        maxMatches = maxMatches,
                        contextLines = contextLines
                    )
                }

                "search", "find" -> {
                    val query = (args["query"] as? String)
                        ?: (args["q"] as? String)
                        ?: (args["text"] as? String)
                        ?: return "Error: 'query' parameter is required for search."
                    val prevScope = vault.getSearchScope()
                    try {
                        if (scopeList.isNotEmpty()) {
                            vault.setSearchScope(scopeList.joinToString("\n"))
                        }
                        vault.search(query, limit = 8)
                    } finally {
                        if (scopeList.isNotEmpty()) {
                            vault.setSearchScope(prevScope.joinToString("\n"))
                        }
                    }
                }

                else -> "Unknown knowledge_vault action: '$action'. Available actions: list_files, recent_changes, analyze_folder, read_file, grep, search."
            }
        } catch (e: Exception) {
            "KnowledgeVault Tool Error [$action]: ${e.message}"
        }
    }
}
