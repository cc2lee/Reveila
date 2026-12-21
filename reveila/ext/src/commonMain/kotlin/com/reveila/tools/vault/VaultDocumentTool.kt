package com.reveila.tools.vault
import com.reveila.ai.ReveilaTool
import com.reveila.system.io.PlatformFileSystem
import com.reveila.util.json.JsonUtil

/**
 * Sandboxed document & persistent AI memory tool for AI-generated artifacts (personal info,
 * resumes/CVs, to-do lists, summaries, reports, markdown/JSON/text exports).
 *
 * Writes and reads inside the dedicated AI Generated Docs root (`<aiDocsRoot>`) which is
 * decoupled from the user's swappable Knowledge Vault folder, so AI memory and generated
 * documents persist even when the user switches their Knowledge Vault to a different project.
 */
class VaultDocumentTool(
    private val aiDocsRootProvider: () -> String,
    private val extraAllowedRootsProvider: () -> List<String> = { emptyList() },
    private val fs: PlatformFileSystem = PlatformFileSystem()
) : ReveilaTool {

    override fun getName(): String = "vault_save_document"

    override fun getDescription(): String = """
        Persistent AI Generated Docs & AI Memory folder — stored SEPARATELY from the swappable Knowledge Vault so documents here are NEVER lost when the user switches project vault folders.
        Use this tool to store, list, search, and read:
        - Reusable personal memory (e.g. personal-info.md, resume.md / CV, bio, preferences)
        - AI-generated documents (txt, md, json, csv, summaries, reports, to-do lists)
        For tasks needing personal info or a resume (e.g. applying for a job online): ALWAYS check this folder first via 'list' or 'search' (and 'read'). If not found, ask the user in chat to provide the info or resume, then immediately save it here so you remember it next time.
        ALWAYS use this tool instead of 'terminal' when saving generated documents or AI memory files.
        Actions:
        - list: { "action": "list", "subfolder": "(optional subfolder)" } (lists all files in AI Generated Docs)
        - search: { "action": "search", "query": "resume", "subfolder": "(optional subfolder)" } (searches filenames and text contents across AI Generated Docs)
        - read: { "action": "read", "filename": "resume.md", "subfolder": "(optional subfolder)", "maxChars": 12000 } (reads full text of a saved AI doc)
        - save: { "action": "save", "filename": "personal-info.md", "content": "...", "subfolder": "(optional subfolder)", "targetDir": "(optional allowed dir)", "overwrite": true }
        - save_batch: { "action": "save_batch", "subfolder": "(optional subfolder)", "files": [ { "filename": "todo.txt", "content": "..." }, { "filename": "todo.md", "content": "..." } ] }
        - delete: { "action": "delete", "filename": "old-draft.md", "subfolder": "(optional subfolder)" }
        - info: { "action": "info" } (returns the AI Generated Docs root directory and allowed sandbox roots)
    """.trimIndent()

    override fun execute(args: Map<String, Any?>): String {
        val action = (args["action"] as? String)?.trim()?.lowercase() ?: when {
            args.containsKey("files") -> "save_batch"
            args.containsKey("content") && (args.containsKey("filename") || args.containsKey("path")) -> "save"
            args.containsKey("query") || args.containsKey("q") -> "search"
            args.containsKey("filename") || args.containsKey("path") -> "read"
            else -> "list"
        }

        val aiDocsRoot = aiDocsRootProvider().trim()
        if (aiDocsRoot.isBlank()) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to "AI Generated Docs directory is not configured."
                )
            )
        }
        val extraRoots = extraAllowedRootsProvider().filter { it.isNotBlank() }

        return try {
            when (action) {
                "save", "write", "create" -> handleSaveSingle(args, aiDocsRoot, extraRoots)
                "save_batch", "batch", "save_all" -> handleSaveBatch(args, aiDocsRoot, extraRoots)
                "list", "list_files" -> handleList(args, aiDocsRoot)
                "read", "read_file", "get", "open" -> handleRead(args, aiDocsRoot, extraRoots)
                "search", "find", "lookup" -> handleSearch(args, aiDocsRoot)
                "delete", "remove" -> handleDelete(args, aiDocsRoot, extraRoots)
                "info" -> handleInfo(aiDocsRoot, extraRoots)
                else -> JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Unsupported vault_save_document action '$action'.")
                )
            }
        } catch (se: SecurityException) {
            JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "blocked" to true,
                    "error" to (se.message ?: "Path outside allowed AI Generated Docs roots.")
                )
            )
        } catch (e: Exception) {
            JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "error" to (e.message ?: "Failed to access AI Generated Docs.")
                )
            )
        }
    }

    private fun handleSaveSingle(
        args: Map<String, Any?>,
        aiDocsRoot: String,
        extraRoots: List<String>
    ): String {
        val filename = ((args["filename"] as? String) ?: (args["path"] as? String))?.trim().orEmpty()
        val content = (args["content"] as? String)
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'content' parameter is required."))
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val targetDir = (args["targetDir"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val overwrite = (args["overwrite"] as? Boolean) ?: true

        val savedPath = saveOneFile(
            aiDocsRoot = aiDocsRoot,
            extraRoots = extraRoots,
            filename = filename,
            content = content,
            subfolder = subfolder,
            targetDir = targetDir,
            overwrite = overwrite
        )
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "save",
                "savedPath" to savedPath,
                "defaultOutputDir" to VaultPathGuard.resolveAiDocsDir(aiDocsRoot, subfolder, fs),
                "bytesWritten" to content.encodeToByteArray().size
            )
        )
    }

    private fun handleSaveBatch(
        args: Map<String, Any?>,
        aiDocsRoot: String,
        extraRoots: List<String>
    ): String {
        val rawFiles = args["files"] as? List<*>
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'files' array is required for save_batch."))
        if (rawFiles.isEmpty()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'files' array must not be empty."))
        }
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val targetDir = (args["targetDir"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val overwrite = (args["overwrite"] as? Boolean) ?: true

        val saved = mutableListOf<Map<String, Any>>()
        for (entry in rawFiles) {
            val map = entry as? Map<*, *> ?: continue
            val filename = (map["filename"] as? String)?.trim().orEmpty()
            val content = (map["content"] as? String) ?: ""
            val path = saveOneFile(
                aiDocsRoot = aiDocsRoot,
                extraRoots = extraRoots,
                filename = filename,
                content = content,
                subfolder = subfolder,
                targetDir = targetDir,
                overwrite = overwrite
            )
            saved.add(
                mapOf(
                    "filename" to filename,
                    "savedPath" to path,
                    "bytesWritten" to content.encodeToByteArray().size
                )
            )
        }

        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "save_batch",
                "count" to saved.size,
                "outputDir" to (targetDir ?: VaultPathGuard.resolveAiDocsDir(aiDocsRoot, subfolder, fs)),
                "files" to saved
            )
        )
    }

    private fun saveOneFile(
        aiDocsRoot: String,
        extraRoots: List<String>,
        filename: String,
        content: String,
        subfolder: String,
        targetDir: String?,
        overwrite: Boolean
    ): String {
        val safePath = VaultPathGuard.resolveSafeAiDocsSavePath(
            aiDocsRoot = aiDocsRoot,
            filename = filename,
            subfolder = subfolder,
            explicitTargetDir = targetDir,
            extraAllowedRoots = extraRoots,
            fs = fs
        )
        if (!overwrite && fs.exists(safePath)) {
            throw IllegalStateException("File '$filename' already exists and overwrite=false.")
        }
        val parentDir = safePath.replace('\\', '/').substringBeforeLast('/', "")
        if (parentDir.isNotBlank() && !fs.exists(parentDir)) {
            fs.createDirectories(parentDir)
        }
        fs.writeText(safePath, content, append = false)
        return safePath
    }

    private fun handleList(args: Map<String, Any?>, aiDocsRoot: String): String {
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val dir = VaultPathGuard.resolveAiDocsDir(aiDocsRoot, subfolder, fs)
        val files = if (fs.exists(dir)) fs.listRelativePaths(dir).sorted() else emptyList()
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "list",
                "outputDir" to dir,
                "count" to files.size,
                "files" to files
            )
        )
    }

    private fun handleRead(
        args: Map<String, Any?>,
        aiDocsRoot: String,
        extraRoots: List<String>
    ): String {
        val rawPath = ((args["filename"] as? String)
            ?: (args["path"] as? String)
            ?: (args["file"] as? String))?.trim().orEmpty()
        if (rawPath.isBlank()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'filename' or 'path' is required for read."))
        }
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val maxChars = (args["maxChars"] as? Number)?.toInt()?.coerceIn(500, 48_000) ?: 16_000
        val resolved = VaultPathGuard.resolveSafeAiDocsReadPath(
            aiDocsRoot = aiDocsRoot,
            rawPath = rawPath,
            subfolder = subfolder,
            extraAllowedRoots = extraRoots,
            fs = fs
        )
        if (!fs.exists(resolved)) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to false,
                    "found" to false,
                    "path" to resolved,
                    "error" to "File '$rawPath' not found in AI Generated Docs."
                )
            )
        }
        val fullText = fs.readText(resolved)
        val truncated = fullText.length > maxChars
        val content = if (truncated) fullText.take(maxChars) else fullText
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "read",
                "found" to true,
                "path" to resolved,
                "truncated" to truncated,
                "totalChars" to fullText.length,
                "content" to content
            )
        )
    }

    private fun handleSearch(args: Map<String, Any?>, aiDocsRoot: String): String {
        val query = ((args["query"] as? String)
            ?: (args["q"] as? String)
            ?: (args["text"] as? String))?.trim().orEmpty()
        if (query.isBlank()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'query' is required for search."))
        }
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val limit = (args["limit"] as? Number)?.toInt()?.coerceIn(1, 25) ?: 10
        val dir = VaultPathGuard.resolveAiDocsDir(aiDocsRoot, subfolder, fs)
        if (!fs.exists(dir)) {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to true,
                    "action" to "search",
                    "query" to query,
                    "outputDir" to dir,
                    "matchCount" to 0,
                    "matches" to emptyList<Any>()
                )
            )
        }

        val terms = query.lowercase()
            .split(Regex("[\\s,;_/\\-]+"))
            .map { it.trim() }
            .filter { it.length >= 2 }
            .ifEmpty { listOf(query.lowercase()) }

        val matches = mutableListOf<Map<String, Any>>()
        val relPaths = fs.listRelativePaths(dir).sorted()
        for (rel in relPaths) {
            val fullPath = fs.toSafePath(dir, rel)
            val lowerRel = rel.lowercase()
            val nameHits = terms.count { lowerRel.contains(it) }
            val text = try {
                fs.readText(fullPath)
            } catch (_: Exception) {
                ""
            }
            val lowerText = text.lowercase()
            val contentHits = terms.count { lowerText.contains(it) }
            val score = nameHits * 3 + contentHits
            if (score > 0) {
                val firstIdx = terms.mapNotNull { term ->
                    val idx = lowerText.indexOf(term)
                    if (idx >= 0) idx else null
                }.minOrNull() ?: 0
                val start = (firstIdx - 120).coerceAtLeast(0)
                val end = (start + 420).coerceAtMost(text.length)
                val snippet = text.substring(start, end).trim()
                matches.add(
                    mapOf(
                        "relativePath" to rel,
                        "path" to fullPath,
                        "score" to score,
                        "totalChars" to text.length,
                        "snippet" to snippet
                    )
                )
            }
        }
        val ranked = matches.sortedByDescending { (it["score"] as? Int) ?: 0 }.take(limit)
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "search",
                "query" to query,
                "outputDir" to dir,
                "matchCount" to ranked.size,
                "matches" to ranked
            )
        )
    }

    private fun handleDelete(
        args: Map<String, Any?>,
        aiDocsRoot: String,
        extraRoots: List<String>
    ): String {
        val rawPath = ((args["filename"] as? String)
            ?: (args["path"] as? String)
            ?: (args["file"] as? String))?.trim().orEmpty()
        if (rawPath.isBlank()) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "'filename' or 'path' is required for delete."))
        }
        val subfolder = (args["subfolder"] as? String)?.trim().orEmpty()
        val resolved = VaultPathGuard.resolveSafeAiDocsReadPath(
            aiDocsRoot = aiDocsRoot,
            rawPath = rawPath,
            subfolder = subfolder,
            extraAllowedRoots = extraRoots,
            fs = fs
        )
        if (!fs.exists(resolved)) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "deleted" to false, "error" to "File '$rawPath' not found."))
        }
        val deleted = fs.delete(resolved, recursive = false)
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to deleted,
                "action" to "delete",
                "deleted" to deleted,
                "path" to resolved
            )
        )
    }

    private fun handleInfo(aiDocsRoot: String, extraRoots: List<String>): String {
        val defaultOut = VaultPathGuard.resolveAiDocsDir(aiDocsRoot, "", fs)
        return JsonUtil.toJsonString(
            mapOf(
                "ok" to true,
                "action" to "info",
                "aiDocsRoot" to defaultOut,
                "defaultOutputDir" to defaultOut,
                "allowedRoots" to (listOf(defaultOut) + extraRoots.map { fs.normalize(it) }).distinct()
            )
        )
    }

    companion object {
        private val QUERY_SPLIT_REGEX = Regex("[\\s,;_/\\-?.!:;()\\[\\]{}\"']+")
        private val STOP_WORDS = setOf(
            "a", "an", "the", "and", "or", "but", "for", "nor", "with", "from", "into",
            "onto", "upon", "about", "over", "under", "what", "when", "where", "which",
            "who", "whom", "whose", "why", "how", "that", "this", "these", "those",
            "are", "was", "were", "been", "being", "have", "has", "had", "does", "did",
            "will", "would", "should", "could", "can", "may", "might", "must", "shall",
            "you", "your", "yours", "their", "them", "they", "our", "ours", "his", "her",
            "its", "not", "just", "very", "also", "then", "than", "here", "there", "please",
            "tell", "show", "give", "make", "find", "check", "know", "need", "want"
        )
        private val BINARY_EXTENSIONS = setOf(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "heic",
            "pdf", "zip", "tar", "gz", "7z", "rar", "jar", "apk", "aab",
            "mp3", "wav", "ogg", "m4a", "flac", "mp4", "mov", "avi", "mkv", "webm",
            "gguf", "onnx", "bin", "exe", "dll", "so", "dylib", "class", "dex", "db", "sqlite"
        )
        private val MEMORY_INTENT_HINTS = listOf(
            "memory", "remember", "ai doc", "ai-doc", "ai generated", "saved note",
            "saved doc", "my note", "my info", "personal info", "my profile",
            "about me", "resume", "cv", "bio", "preference", "my draft", "my summary"
        )
        private val PRIORITY_MEMORY_NAMES = listOf(
            "personal", "profile", "resume", "cv", "memory", "preference", "bio", "about"
        )
        private const val MAX_SCAN_FILES = 50
        private const val MAX_TEXT_SCAN_CHARS = 120_000

        /**
         * Performs a lightweight, zero-index live scan of the AI Memory folder (`aiDocsRoot`)
         * and formats a token-budgeted context block containing:
         * 1. A compact manifest of saved AI Memory filenames so the model knows what exists on Turn 1.
         * 2. Top live keyword-matched excerpts (or priority previews when the user asks about AI Memory).
         *
         * Returns an empty string if the folder does not exist or contains no visible files.
         */
        fun buildPromptContext(
            aiDocsRoot: String,
            query: String,
            isSmallLocal: Boolean = false,
            fs: PlatformFileSystem = PlatformFileSystem()
        ): String {
            val cleanRoot = aiDocsRoot.trim()
            if (cleanRoot.isBlank()) return ""
            val dir = try {
                VaultPathGuard.resolveAiDocsDir(cleanRoot, "", fs)
            } catch (_: Exception) {
                return ""
            }
            if (!fs.exists(dir)) return ""

            val visiblePaths = try {
                fs.listRelativePaths(dir)
                    .filter { rel ->
                        rel.isNotBlank() &&
                            rel.split('/', '\\').none { seg -> seg.startsWith(".") }
                    }
                    .sorted()
            } catch (_: Exception) {
                return ""
            }
            if (visiblePaths.isEmpty()) return ""

            val maxTotalChars = if (isSmallLocal) 1400 else 3600
            val maxMatchedDocs = if (isSmallLocal) 2 else 3
            val snippetChars = if (isSmallLocal) 420 else 900
            val maxManifestFiles = if (isSmallLocal) 10 else 20

            val shownFiles = visiblePaths.take(maxManifestFiles)
            val extraCount = (visiblePaths.size - shownFiles.size).coerceAtLeast(0)
            val manifestLine = buildString {
                append("Saved AI Memory files (${visiblePaths.size}): ")
                append(shownFiles.joinToString(", "))
                if (extraCount > 0) {
                    append(" (+$extraCount more)")
                }
            }

            val lowerQuery = query.lowercase()
            val terms = lowerQuery
                .split(QUERY_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.length >= 2 && it !in STOP_WORDS }
                .distinct()
            val asksAboutMemory = MEMORY_INTENT_HINTS.any { lowerQuery.contains(it) }

            data class ScoredDoc(
                val relativePath: String,
                val score: Int,
                val snippet: String
            )

            val textPaths = visiblePaths
                .filterNot { isBinaryPath(it) }
                .take(MAX_SCAN_FILES)

            val scored = mutableListOf<ScoredDoc>()
            if (terms.isNotEmpty()) {
                for (rel in textPaths) {
                    val lowerRel = rel.lowercase()
                    val nameHits = terms.count { lowerRel.contains(it) }
                    val text = readSafeText(dir, rel, fs)
                    if (text.isBlank() && nameHits == 0) continue

                    val lowerText = text.lowercase()
                    var distinctContentHits = 0
                    var totalContentHits = 0
                    var firstMatchIdx = -1
                    for (term in terms) {
                        val idx = lowerText.indexOf(term)
                        if (idx >= 0) {
                            distinctContentHits++
                            if (firstMatchIdx < 0 || idx < firstMatchIdx) {
                                firstMatchIdx = idx
                            }
                            var pos = idx
                            var count = 0
                            while (pos >= 0 && count < 4) {
                                count++
                                pos = lowerText.indexOf(term, pos + term.length)
                            }
                            totalContentHits += count
                        }
                    }

                    val score = nameHits * 4 + distinctContentHits * 2 + totalContentHits.coerceAtMost(6)
                    if (score > 0 && text.isNotBlank()) {
                        val snippet = extractSnippet(text, firstMatchIdx, snippetChars)
                        scored.add(ScoredDoc(rel, score, snippet))
                    }
                }
            }

            val selectedDocs: List<ScoredDoc> = if (scored.isNotEmpty()) {
                scored
                    .sortedWith(compareByDescending<ScoredDoc> { it.score }.thenBy { it.relativePath })
                    .take(maxMatchedDocs)
            } else if (asksAboutMemory) {
                textPaths
                    .sortedWith(
                        compareByDescending<String> { rel ->
                            val lower = rel.lowercase()
                            if (PRIORITY_MEMORY_NAMES.any { lower.contains(it) }) 1 else 0
                        }.thenBy { it }
                    )
                    .mapNotNull { rel ->
                        val text = readSafeText(dir, rel, fs)
                        if (text.isBlank()) null
                        else ScoredDoc(rel, 1, extractSnippet(text, 0, snippetChars))
                    }
                    .take(maxMatchedDocs)
            } else {
                emptyList()
            }

            val sb = StringBuilder()
            sb.append(manifestLine)

            for (doc in selectedDocs) {
                val header = "\n\n[AI Memory: ${doc.relativePath}]\n"
                val remaining = maxTotalChars - sb.length - header.length
                if (remaining < 80) break
                sb.append(header)
                if (doc.snippet.length <= remaining) {
                    sb.append(doc.snippet)
                } else {
                    sb.append(doc.snippet.take((remaining - 3).coerceAtLeast(1)).trimEnd())
                    sb.append("...")
                    break
                }
            }

            return sb.toString().trim()
        }

        private fun isBinaryPath(relativePath: String): Boolean {
            val ext = relativePath.substringAfterLast('.', "").lowercase()
            return ext.isNotEmpty() && ext in BINARY_EXTENSIONS
        }

        private fun readSafeText(dir: String, relativePath: String, fs: PlatformFileSystem): String {
            return try {
                val fullPath = fs.toSafePath(dir, relativePath)
                val raw = fs.readText(fullPath)
                if (raw.length > MAX_TEXT_SCAN_CHARS) raw.take(MAX_TEXT_SCAN_CHARS) else raw
            } catch (_: Exception) {
                ""
            }
        }

        private fun extractSnippet(text: String, firstMatchIdx: Int, maxChars: Int): String {
            val trimmed = text.trim()
            if (trimmed.length <= maxChars) return trimmed
            val anchor = if (firstMatchIdx >= 0) firstMatchIdx else 0
            val start = (anchor - (maxChars / 4)).coerceAtLeast(0)
            val end = (start + maxChars).coerceAtMost(trimmed.length)
            val core = trimmed.substring(start, end).trim()
            val prefix = if (start > 0) "..." else ""
            val suffix = if (end < trimmed.length) "..." else ""
            return "$prefix$core$suffix"
        }
    }
}
