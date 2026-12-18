package com.reveila.ai

import com.reveila.data.Entity
import com.reveila.persistence.DefaultVectorStore
import com.reveila.persistence.VectorMatch
import com.reveila.persistence.VectorStore
import com.reveila.service.DataService
import com.reveila.service.EntityMutationListener
import com.reveila.service.MutationType
import com.reveila.system.SystemComponent
import com.reveila.system.concurrency.PlatformLock
import com.reveila.system.io.createPlatformFileSystem
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * KnowledgeVault: The sovereign document and knowledge management component.
 * Integrates on-device text chunking, semantic embedding generation,
 * and vector similarity search.
 *
 * Consulted automatically by AgenticFabric during reasoning to augment prompts
 * with enterprise / local document context (RAG).
 */
open class KnowledgeVault(
    private var vectorStore: VectorStore = DefaultVectorStore(),
    private val embeddingModel: ReveilaEmbeddingModel = DefaultEmbeddingModel(128)
) : SystemComponent() {

    // Tracks indexed documents: docId -> DocumentMeta
    private val documentIndex = mutableMapOf<String, DocumentMeta>()
    // Tracks raw document content by docId for keyword & priority focus matching
    private val documentContents = mutableMapOf<String, String>()
    // Tracks content hash by docId to avoid redundant re-embeddings
    private val documentHashes = mutableMapOf<String, Int>()
    private var focusKeywords: List<String> = listOf("strategy", "confidential", "roadmap", "architectural")
    private var searchScopePaths: List<String> = emptyList()
    private val persistedFileMtimes = mutableMapOf<String, Long>()
    private val changeHistory = mutableListOf<VaultChangeEvent>()
    private var lastWatchCheckpoint: Long = 0L
    private val fs by lazy { createPlatformFileSystem() }
    private val lock = PlatformLock()

    data class DocumentMeta(
        val id: String,
        val title: String,
        val relativePath: String,
        val chunkCount: Int,
        val length: Int,
        val timestamp: Long,
        val lastModified: Long = timestamp,
        val firstIndexedAt: Long = timestamp,
        val changeStatus: String = "NEW"
    )

    data class VaultChangeEvent(
        val relativePath: String,
        val changeType: String, // "ADDED" | "UPDATED" | "DELETED"
        val fileLastModified: Long,
        val detectedAt: Long,
        val length: Int = 0
    )

    override fun onStart() {
        val propKeywords = context?.properties?.getProperty("vault.focus.keywords")
        if (!propKeywords.isNullOrBlank()) {
            setFocusKeywords(propKeywords)
        }
        loadChangeLogFromDisk()
        logger.info("KnowledgeVault started. Ready for document embeddings and semantic retrieval.")
    }

    override fun onStop() {
        logger.info("KnowledgeVault stopped.")
    }

    open fun setFocusKeywords(keywordsCsv: String): Boolean {
        lock.withLock {
            focusKeywords = keywordsCsv
                .split(",")
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
        }
        logger.info("Updated priority focus keywords: $focusKeywords")
        return true
    }

    open fun getFocusKeywords(): String {
        return lock.withLock {
            focusKeywords.joinToString(", ")
        }
    }

    /**
     * Swaps the active vector store implementation (e.g. DefaultVectorStore vs PgVectorStore).
     */
    open fun setVectorStore(store: VectorStore) {
        lock.withLock {
            this.vectorStore = store
        }
        logger.info("KnowledgeVault vector store updated to: ${store::class.simpleName}")
    }

    /**
     * Indexes a document into the vector store.
     * Breaks text into semantic chunks and generates embeddings for each chunk.
     * Checks content hash to eliminate redundant re-embeddings when text is unchanged.
     */
    open fun indexDocument(id: String, content: String, metadata: Map<String, Any?> = emptyMap()): Boolean {
        if (id.isBlank() || content.isBlank()) {
            return false
        }

        val contentHash = content.hashCode()
        val skipped = lock.withLock {
            if (documentHashes[id] == contentHash && documentIndex.containsKey(id)) {
                logger.debug("Skipping re-indexing of unmodified document [$id]")
                return@withLock true
            }

            val chunks = chunkText(content, 600, 100)
            // Remove previous chunks for this doc
            val previousMeta = documentIndex[id]
            if (previousMeta != null) {
                for (i in 0 until previousMeta.chunkCount) {
                    vectorStore.delete("${id}_chunk_$i")
                }
            }

            for ((i, chunk) in chunks.withIndex()) {
                val chunkId = "${id}_chunk_$i"
                val vector = embeddingModel.embed(chunk)
                val payload = "[$id] $chunk"
                vectorStore.insert(chunkId, vector, payload)
            }

            val now = PlatformSystem.currentTimeMillis()
            val title = metadata["title"]?.toString() ?: id
            val relativePath = (metadata["relativePath"]?.toString() ?: id).replace('\\', '/').trimStart('/')
            val fileLastModified = (metadata["lastModified"] as? Number)?.toLong()?.takeIf { it > 0L }
                ?: metadata["lastModified"]?.toString()?.toLongOrNull()?.takeIf { it > 0L }
                ?: now
            val prevPersistedMtime = persistedFileMtimes[relativePath]
            val changeStatus = when {
                previousMeta != null -> "UPDATED"
                prevPersistedMtime != null && prevPersistedMtime == fileLastModified -> "UNCHANGED"
                prevPersistedMtime != null -> "UPDATED"
                else -> "NEW"
            }
            val firstIndexedAt = previousMeta?.firstIndexedAt ?: now
            documentIndex[id] = DocumentMeta(
                id = id,
                title = title,
                relativePath = relativePath,
                chunkCount = chunks.size,
                length = content.length,
                timestamp = now,
                lastModified = fileLastModified,
                firstIndexedAt = firstIndexedAt,
                changeStatus = changeStatus
            )
            documentContents[id] = content
            documentHashes[id] = contentHash
            persistedFileMtimes[relativePath] = fileLastModified
            if (changeStatus == "NEW" || changeStatus == "UPDATED") {
                recordChangeEventLocked(
                    VaultChangeEvent(
                        relativePath = relativePath,
                        changeType = if (changeStatus == "NEW") "ADDED" else "UPDATED",
                        fileLastModified = fileLastModified,
                        detectedAt = now,
                        length = content.length
                    )
                )
            }
            persistChangeLogLocked()

            logger.info("Indexed document [$id] (${chunks.size} chunks, ${content.length} chars, status=$changeStatus) into vector store.")
            false
        }

        if (skipped) return true
        return true
    }

    /**
     * Removes an indexed document and all of its associated vector chunks from the store.
     */
    open fun removeDocument(id: String): Boolean {
        if (id.isBlank()) return false
        return lock.withLock {
            val meta = documentIndex.remove(id)
            documentContents.remove(id)
            documentHashes.remove(id)
            if (meta != null) {
                for (i in 0 until meta.chunkCount) {
                    vectorStore.delete("${id}_chunk_$i")
                }
                val now = PlatformSystem.currentTimeMillis()
                persistedFileMtimes.remove(meta.relativePath)
                recordChangeEventLocked(
                    VaultChangeEvent(
                        relativePath = meta.relativePath,
                        changeType = "DELETED",
                        fileLastModified = meta.lastModified,
                        detectedAt = now,
                        length = 0
                    )
                )
                persistChangeLogLocked()
                logger.info("Removed document [$id] (${meta.chunkCount} chunks) from vector store.")
                true
            } else {
                vectorStore.delete(id)
                false
            }
        }
    }

    /**
     * Attaches an EntityMutationListener to DataService to automatically keep vector embeddings
     * synchronized with relational / edge document mutations (Dual Index Synchronization).
     */
    open fun attachDataService(
        dataService: DataService,
        targetEntityTypes: Set<String> = setOf("document", "knowledge", "note", "article", "doc")
    ): EntityMutationListener {
        val listener = EntityMutationListener { mutation ->
            if (mutation.entityType.lowercase() in targetEntityTypes) {
                when (mutation.type) {
                    MutationType.SAVE -> {
                        mutation.entity?.let { entity ->
                            val docId = extractEntityId(entity)
                            val content = extractEntityContent(entity)
                            if (docId.isNotBlank() && content.isNotBlank()) {
                                indexDocument(docId, content, entity.attributes)
                            }
                        }
                    }
                    MutationType.DELETE -> {
                        val docId = extractKeyId(mutation.key)
                        if (!docId.isNullOrBlank()) {
                            removeDocument(docId)
                        }
                    }
                }
            }
        }
        dataService.addMutationListener(listener)
        logger.info("KnowledgeVault attached to DataService for entity types: $targetEntityTypes")
        return listener
    }

    private fun extractEntityId(entity: Entity): String {
        val keyId = extractKeyId(entity.key)
        if (!keyId.isNullOrBlank()) return keyId

        return entity.attributes["id"]?.toString()
            ?: entity.attributes["docId"]?.toString()
            ?: entity.attributes["title"]?.toString()
            ?: ""
    }

    private fun extractKeyId(key: Map<String, Map<String, Any>>?): String? {
        if (key == null) return null
        for (group in key.values) {
            val idVal = group["id"] ?: group["docId"] ?: group["key"]
            if (idVal != null) return idVal.toString()
        }
        return null
    }

    private fun extractEntityContent(entity: Entity): String {
        return entity.attributes["content"]?.toString()
            ?: entity.attributes["text"]?.toString()
            ?: entity.attributes["body"]?.toString()
            ?: entity.attributes["payload"]?.toString()
            ?: ""
    }

    /**
     * Restricts subsequent [search] calls to the given newline/comma-separated scope entries
     * (`__ROOT__` for root-only files, `folder/` prefix for a subfolder tree, or exact relative file path).
     * Passing blank clears any scope filter.
     */
    open fun setSearchScope(scopeSpec: String): Boolean {
        val entries = scopeSpec
            .split('\n', ',', ';')
            .map { it.trim().replace('\\', '/') }
            .filter { it.isNotEmpty() }
            .distinct()
        lock.withLock {
            searchScopePaths = entries
        }
        return true
    }

    open fun getSearchScope(): List<String> = lock.withLock { searchScopePaths.toList() }

    /**
     * Returns all distinct indexed folder prefixes (e.g. "expenses/", "reports/q4/", or "__ROOT__").
     */
    open fun listIndexedFolders(): List<String> = lock.withLock {
        val folders = linkedSetOf<String>()
        for (meta in documentIndex.values) {
            val norm = meta.relativePath.replace('\\', '/').trimStart('/')
            val lastSlash = norm.lastIndexOf('/')
            if (lastSlash < 0) {
                folders.add("__ROOT__")
            } else {
                val parts = norm.substring(0, lastSlash).split('/').filter { it.isNotBlank() }
                var prefix = ""
                for (part in parts) {
                    prefix += "$part/"
                    folders.add(prefix)
                }
            }
        }
        folders.toList().sorted()
    }

    /**
     * Lists all indexed documents matching [scopePaths] (or active [searchScopePaths] when empty).
     */
    open fun listDocumentsInScope(scopePaths: List<String> = emptyList()): List<DocumentMeta> = lock.withLock {
        val effectiveScope = if (scopePaths.isNotEmpty()) scopePaths else searchScopePaths
        documentIndex.values
            .filter { meta -> docMatchesScope(meta.relativePath, effectiveScope) || docMatchesScope(meta.id, effectiveScope) }
            .sortedBy { it.relativePath.lowercase() }
    }

    /**
     * Reads indexed text of a single document by exact ID, relative path, or filename,
     * supporting character-offset pagination so agents can inspect complete large files
     * across multiple turns without silent data loss.
     */
    open fun readDocumentContent(
        docIdOrPath: String,
        maxChars: Int = 8000,
        offset: Int = 0
    ): String {
        val needle = docIdOrPath.trim().replace('\\', '/').trimStart('/')
        if (needle.isBlank()) return "Error: document path is required."
        return lock.withLock {
            val matchedMeta = findDocumentLocked(needle)
            if (matchedMeta == null) {
                "Document not found in Knowledge Vault: '$docIdOrPath'."
            } else {
                val body = documentContents[matchedMeta.id].orEmpty()
                val totalLen = body.length
                val safeMax = maxChars.coerceAtLeast(1)
                val safeOffset = offset.coerceIn(0, totalLen)
                val end = (safeOffset + safeMax).coerceAtMost(totalLen)
                val slice = body.substring(safeOffset, end)
                val remaining = totalLen - end
                when {
                    safeOffset == 0 && remaining == 0 ->
                        "[File: ${matchedMeta.relativePath} ($totalLen chars, complete)]\n$slice"
                    remaining > 0 ->
                        "[File: ${matchedMeta.relativePath} (chars $safeOffset..$end of $totalLen)]\n$slice\n...[truncated $remaining remaining chars — call knowledge_vault with action=\"read_file\", path=\"${matchedMeta.relativePath}\", offset=$end to continue, or action=\"grep\" to search all lines]"
                    else ->
                        "[File: ${matchedMeta.relativePath} (chars $safeOffset..$end of $totalLen, end of file)]\n$slice"
                }
            }
        }
    }

    /**
     * Searches every line of a single document (regardless of file size) for one or more
     * case-insensitive terms (supports '|' OR-separated terms such as "RaceTrac|Walmart|fee").
     */
    open fun searchInDocument(
        docIdOrPath: String,
        query: String,
        maxMatches: Int = 40,
        contextLines: Int = 1
    ): String {
        val needle = docIdOrPath.trim().replace('\\', '/').trimStart('/')
        if (needle.isBlank()) return "Error: document path is required."
        val terms = query.split('|')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        if (terms.isEmpty()) return "Error: 'query' parameter is required for grep."

        return lock.withLock {
            val matchedMeta = findDocumentLocked(needle)
                ?: return@withLock "Document not found in Knowledge Vault: '$docIdOrPath'."
            val body = documentContents[matchedMeta.id].orEmpty()
            val lines = body.lines()
            val matchedLineIndices = mutableListOf<Int>()
            for (idx in lines.indices) {
                val lower = lines[idx].lowercase()
                if (terms.any { lower.contains(it) }) {
                    matchedLineIndices.add(idx)
                }
            }
            if (matchedLineIndices.isEmpty()) {
                return@withLock "[Grep: ${matchedMeta.relativePath} (${lines.size} lines, ${body.length} chars)] No matches for '$query'."
            }
            val safeMax = maxMatches.coerceIn(1, 200)
            val safeCtx = contextLines.coerceIn(0, 3)
            val shownMatches = matchedLineIndices.take(safeMax)
            val includedLines = linkedSetOf<Int>()
            for (mIdx in shownMatches) {
                val start = (mIdx - safeCtx).coerceAtLeast(0)
                val end = (mIdx + safeCtx).coerceAtMost(lines.lastIndex)
                for (i in start..end) {
                    includedLines.add(i)
                }
            }
            val sortedIncluded = includedLines.sorted()
            val sb = StringBuilder()
            sb.appendLine("[Grep: ${matchedMeta.relativePath} (${lines.size} lines, ${body.length} chars) — ${matchedLineIndices.size} matching line(s) for '$query'${if (matchedLineIndices.size > safeMax) ", showing first $safeMax" else ""}]")
            var prevLine = -2
            for (lineIdx in sortedIncluded) {
                if (prevLine >= 0 && lineIdx > prevLine + 1) {
                    sb.appendLine("---")
                }
                val marker = if (lineIdx in shownMatches) ">" else " "
                sb.appendLine("$marker L${lineIdx + 1}: ${lines[lineIdx]}")
                prevLine = lineIdx
            }
            sb.toString().trimEnd()
        }
    }

    private fun findDocumentLocked(needle: String): DocumentMeta? {
        return documentIndex[needle]
            ?: documentIndex.values.firstOrNull {
                it.relativePath.equals(needle, ignoreCase = true) ||
                    it.id.equals(needle, ignoreCase = true)
            }
            ?: documentIndex.values.firstOrNull {
                it.relativePath.endsWith("/$needle", ignoreCase = true) ||
                    it.title.equals(needle, ignoreCase = true)
            }
    }

    /**
     * Auto-infers indexed subfolder scopes referenced in a user's general prompt
     * (e.g. "in my expenses folder", "expenses/", or "bills" matching indexed folder "finance/bills/").
     */
    open fun inferFolderScopesFromPrompt(prompt: String): List<String> {
        val lowerPrompt = prompt.lowercase().replace('\\', '/')
        if (lowerPrompt.isBlank()) return emptyList()
        val indexedFolders = listIndexedFolders().filter { it != "__ROOT__" }
        if (indexedFolders.isEmpty()) return emptyList()

        val promptWords = lowerPrompt.split(Regex("[^a-z0-9_-]+")).filter { it.length >= 3 }.toSet()
        val matched = linkedSetOf<String>()
        for (folder in indexedFolders) {
            val cleanFolder = folder.trimEnd('/').lowercase()
            val leaf = cleanFolder.substringAfterLast('/')
            val exactPathMentioned = lowerPrompt.contains(cleanFolder) || lowerPrompt.contains("$cleanFolder/")
            val leafFolderMentioned = leaf.length >= 3 && (
                leaf in promptWords ||
                    (leaf.endsWith("s") && leaf.dropLast(1) in promptWords && lowerPrompt.contains("folder"))
                )
            if (exactPathMentioned || leafFolderMentioned) {
                matched.add(folder)
            }
        }
        // Prefer more specific nested folder if both parent and child matched
        return matched.filter { candidate ->
            matched.none { other -> other != candidate && other.startsWith(candidate, ignoreCase = true) }
        }
    }

    /**
     * Detects aggregation, ranking, comparison, or relationship / cause-effect queries
     * that require inspecting every file in a folder rather than top-3 similarity chunks.
     */
    open fun isAnalyticalOrFolderWideQuery(query: String): Boolean {
        val lower = query.lowercase()
        val analyticalSignals = listOf(
            "top ", "total", "sum ", "spend", "spent", "expense", "expenses", "cost", "costs",
            "bill", "bills", "invoice", "invoices", "receipt", "receipts", "budget",
            "compare", "comparison", "relationship", "relationships", "cause", "effect", "causal",
            "why did", "correlat", "trend", "trends", "pattern", "patterns", "breakdown",
            "rank", "highest", "largest", "biggest", "most expensive", "all files", "every file",
            "across", "contradict", "timeline", "analyze", "analysis", "audit"
        )
        return analyticalSignals.any { lower.contains(it) }
    }

    /**
     * Builds a multi-file dossier across [scopePaths] (or active scope) with a pre-flight size gate:
     * - When the scope fits cleanly within [maxInlineFiles] and [maxTotalChars] * 2, includes
     *   budgeted content from every file for direct aggregation and relationship analysis.
     * - When the scope is oversized (too many files or too much text for a single context window),
     *   switches automatically to Catalog-First Manifest Mode so the agent can pick the exact
     *   relevant files to `read_file` / `grep` or ask the user to narrow scope instead of swimming
     *   in truncated fragments.
     */
    open fun buildFolderDossier(
        scopePaths: List<String> = emptyList(),
        maxTotalChars: Int = 24_000,
        maxPerFileChars: Int = 3_200,
        maxInlineFiles: Int = 12
    ): String {
        val docs = listDocumentsInScope(scopePaths)
        if (docs.isEmpty()) {
            return "No indexed files found in the requested folder scope."
        }
        val scopeLabel = (if (scopePaths.isNotEmpty()) scopePaths else getSearchScope())
            .joinToString(", ")
            .ifBlank { "Reference Library (Unscoped)" }
        val totalChars = docs.sumOf { it.length }

        // Pre-flight size gate: avoid dumping oversized folders into the LLM context
        val isOversized = docs.size > maxInlineFiles || totalChars > (maxTotalChars * 2)
        if (isOversized) {
            return buildCatalogManifest(docs = docs, scopeLabel = scopeLabel, totalChars = totalChars)
        }

        val perFileBudget = (maxTotalChars / docs.size).coerceIn(450, maxPerFileChars)

        val sb = StringBuilder()
        sb.appendLine("[Scoped Folder Analysis: $scopeLabel | Files: ${docs.size} | Total: $totalChars chars]")
        sb.appendLine("File Manifest: ${docs.joinToString(", ") { it.relativePath }}")

        var usedChars = sb.length
        for ((idx, meta) in docs.withIndex()) {
            val content = lock.withLock { documentContents[meta.id].orEmpty() }.trim()
            val remaining = (maxTotalChars - usedChars).coerceAtLeast(0)
            if (remaining < 120) {
                sb.appendLine("\n[File ${idx + 1}/${docs.size}: ${meta.relativePath}] (omitted due to context budget; use knowledge_vault read_file with offset or grep to inspect)")
                continue
            }
            val sliceLen = minOf(perFileBudget, remaining)
            val snippet = if (content.length > sliceLen) {
                content.take(sliceLen) + " ...[+${content.length - sliceLen} chars; call read_file(path=\"${meta.relativePath}\", offset=$sliceLen) to continue]"
            } else {
                content
            }
            val block = "\n[File ${idx + 1}/${docs.size}: ${meta.relativePath}]\n$snippet\n"
            sb.append(block)
            usedChars += block.length
        }
        return sb.toString().trim()
    }

    /**
     * Catalog-first manifest for large folders / unscoped Reference Library queries.
     * Gives the LLM complete visibility into what files exist (path, size, modified date,
     * and 1-line preview) without flooding the context window.
     */
    open fun buildCatalogManifest(
        docs: List<DocumentMeta>,
        scopeLabel: String,
        totalChars: Int,
        maxEntries: Int = 60
    ): String {
        val sb = StringBuilder()
        sb.appendLine("[Vault Catalog Manifest — Scope Too Large for Inline Dump]")
        sb.appendLine("Scope: $scopeLabel | Total Files: ${docs.size} | Total Size: $totalChars chars")
        sb.appendLine("Guidance: Do NOT guess from partial text. Select the 2-5 most relevant files below and call knowledge_vault(action=\"read_file\", path=..., offset=0) or knowledge_vault(action=\"grep\", path=..., query=...), OR ask the user to narrow to a specific subfolder/working files (or run a Background Task).")
        val folderCounts = docs.groupingBy { meta ->
            val slash = meta.relativePath.lastIndexOf('/')
            if (slash > 0) meta.relativePath.substring(0, slash + 1) else "__ROOT__"
        }.eachCount()
        if (folderCounts.size > 1) {
            sb.appendLine("Subfolders: ${folderCounts.entries.joinToString(", ") { "${it.key} (${it.value})" }}")
        }
        sb.appendLine("Files:")
        val shown = docs.take(maxEntries)
        for ((idx, meta) in shown.withIndex()) {
            val preview = lock.withLock { documentContents[meta.id].orEmpty() }
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(100)
                .let { if (it.length == 100) "$it…" else it }
            sb.appendLine("${idx + 1}. ${meta.relativePath} (${meta.length} chars, modified=${formatTimestamp(meta.lastModified)}) — \"$preview\"")
        }
        if (docs.size > maxEntries) {
            sb.appendLine("...and ${docs.size - maxEntries} more file(s). Narrow with folder=\"subfolder/\" or use action=\"search\".")
        }
        return sb.toString().trim()
    }

    private fun docMatchesScope(docId: String, scopeEntries: List<String>): Boolean {
        if (scopeEntries.isEmpty()) return true
        val normDoc = docId.replace('\\', '/').trimStart('/')
        return scopeEntries.any { raw ->
            val entry = raw.replace('\\', '/').trimStart('/')
            when {
                entry == "__ROOT__" -> !normDoc.contains('/')
                entry.endsWith('/') -> normDoc.startsWith(entry, ignoreCase = true)
                else -> normDoc.equals(entry, ignoreCase = true) ||
                    normDoc.startsWith("$entry/", ignoreCase = true)
            }
        }
    }

    /**
     * Semantic + lexical + priority-keyword search over the indexed documents.
     * Always includes documents that match the configured Priority Focus Keywords,
     * plus the top semantically and lexically relevant chunks for the user's query.
     */
    open fun search(query: String, limit: Int = 3): String {
        if (query.isBlank() || vectorStore.count() == 0) {
            return "No relevant internal documents found."
        }

        val activeScope: List<String> = lock.withLock {
            searchScopePaths.toList()
        }
        val effectiveScope = activeScope.ifEmpty { inferFolderScopesFromPrompt(query) }

        if (effectiveScope.isNotEmpty() && isAnalyticalOrFolderWideQuery(query)) {
            val dossier = buildFolderDossier(effectiveScope)
            if (!dossier.startsWith("No indexed files")) {
                return dossier
            }
        }

        val stopWords = setOf(
            "the", "a", "an", "is", "are", "was", "were", "be", "been", "being",
            "in", "on", "at", "to", "for", "of", "with", "by", "from", "about",
            "what", "which", "who", "whom", "whose", "where", "when", "why", "how",
            "can", "could", "would", "should", "do", "does", "did", "have", "has",
            "had", "my", "your", "our", "their", "this", "that", "these", "those",
            "me", "tell", "give", "show", "please", "and", "or", "but", "if"
        )
        val queryTokens = query.lowercase()
            .split(Regex("[^a-z0-9_-]+"))
            .filter { it.length >= 2 && it !in stopWords }

        val overviewKeywords = setOf(
            "vault", "document", "documents", "doc", "docs", "file", "files",
            "note", "notes", "workspace",
            "folder", "indexed", "overview", "summarize", "summary", "list", "contents"
        )
        val isVaultOverviewQuery = queryTokens.any { it in overviewKeywords } || effectiveScope.isNotEmpty()

        val searchWindow = if (isVaultOverviewQuery || effectiveScope.isNotEmpty()) {
            maxOf(vectorStore.count(), 100)
        } else {
            maxOf(limit * 4, 20)
        }

        val queryVector = embeddingModel.embed(query)
        val rawMatches = vectorStore.search(queryVector, searchWindow)
        val allMatches = if (effectiveScope.isEmpty()) {
            rawMatches
        } else {
            rawMatches.filter { match ->
                val docId = match.id.substringBeforeLast("_chunk_", match.id)
                docMatchesScope(docId, effectiveScope)
            }
        }
        if (allMatches.isEmpty()) {
            return "No relevant internal documents found."
        }

        val activeKeywords: List<String> = lock.withLock {
            focusKeywords.toList()
        }

        data class RankedChunk(
            val match: VectorMatch,
            val combinedScore: Double,
            val isPriorityKeywordMatch: Boolean,
            val matchedQueryTokens: Int,
            val passesRelevanceGate: Boolean
        )

        val ranked = allMatches.map { match ->
            val payloadLower = match.payload.lowercase()
            val matchedQueryTokens = if (queryTokens.isEmpty()) {
                0
            } else {
                queryTokens.count { token -> payloadLower.contains(token) }
            }
            val lexicalBoost = if (queryTokens.isEmpty()) {
                0.0
            } else {
                (matchedQueryTokens.toDouble() / queryTokens.size.toDouble()) * 0.45
            }

            val hasPriorityKeyword = activeKeywords.any { kw -> kw.isNotBlank() && payloadLower.contains(kw) }
            val queryMentionsPriority = activeKeywords.any { kw -> kw.isNotBlank() && query.lowercase().contains(kw) }
            val passesGate = isVaultOverviewQuery ||
                matchedQueryTokens >= 1 ||
                match.score >= 0.40 ||
                (hasPriorityKeyword && queryMentionsPriority)

            val priorityBoost = if (hasPriorityKeyword && (passesGate || isVaultOverviewQuery)) 0.20 else 0.0

            val combined = (match.score.coerceAtLeast(0.0) + lexicalBoost + priorityBoost).coerceAtMost(0.99)
            RankedChunk(match, combined, hasPriorityKeyword, matchedQueryTokens, passesGate)
        }.sortedByDescending { it.combinedScore }

        val relevantRanked = ranked.filter { it.passesRelevanceGate }
        if (relevantRanked.isEmpty()) {
            return "No relevant internal documents found."
        }

        val selected = mutableListOf<RankedChunk>()
        if (isVaultOverviewQuery) {
            val maxOverviewChunks = maxOf(limit * 3, 10)
            val seenDocIds = mutableSetOf<String>()
            // 1. Include the top chunk from each distinct indexed document first
            for (item in relevantRanked) {
                if (selected.size >= maxOverviewChunks) break
                val docId = item.match.id.substringBeforeLast("_chunk_", item.match.id)
                if (seenDocIds.add(docId)) {
                    selected.add(item)
                }
            }
            // 2. Fill remaining slots with top ranked/priority chunks
            for (item in relevantRanked) {
                if (selected.size >= maxOverviewChunks) break
                if (selected.none { it.match.id == item.match.id }) {
                    selected.add(item)
                }
            }
        } else {
            // 1. Take top relevant ranked matches up to limit
            for (item in relevantRanked) {
                if (selected.size < limit) {
                    selected.add(item)
                }
            }
            // 2. Ensure relevant documents containing Priority Focus Keywords are included
            for (item in relevantRanked) {
                if (item.isPriorityKeywordMatch && selected.none { it.match.id == item.match.id } && selected.size < limit + 2) {
                    selected.add(item)
                }
            }
        }

        if (selected.isEmpty()) {
            return "No relevant internal documents found."
        }

        val sb = StringBuilder()
        for ((idx, item) in selected.withIndex()) {
            val pct = maxOf((item.combinedScore * 100).toInt(), 15)
            val tag = if (item.isPriorityKeywordMatch) " [Priority Keyword Match]" else ""
            sb.append("\n[Doc ${idx + 1}$tag (relevance: $pct%)]: ")
            sb.append(item.match.payload.trim())
        }

        return sb.toString().trim()
    }

    open fun searchMatches(query: String, limit: Int = 5): List<Map<String, Any?>> {
        val queryVector = embeddingModel.embed(query)
        val matches = vectorStore.search(queryVector, limit)
        return matches.map { match ->
            mapOf(
                "id" to match.id,
                "score" to match.score,
                "payload" to match.payload
            )
        }
    }

    open fun getDocumentCount(): Int {
        return lock.withLock {
            documentIndex.size
        }
    }

    open fun getChunkCount(): Int {
        return vectorStore.count()
    }

    open fun getDocuments(): List<Map<String, Any?>> {
        return lock.withLock {
            documentIndex.values
                .sortedBy { it.relativePath.lowercase() }
                .map { meta ->
                    mapOf(
                        "id" to meta.id,
                        "title" to meta.title,
                        "relativePath" to meta.relativePath,
                        "chunkCount" to meta.chunkCount,
                        "length" to meta.length,
                        "timestamp" to meta.timestamp
                    )
                }
        }
    }

    open fun getDocumentsJson(): String {
        val docs = getDocuments()
        fun esc(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
        val items = docs.joinToString(",") { meta ->
            val id = esc(meta["id"]?.toString().orEmpty())
            val title = esc(meta["title"]?.toString().orEmpty())
            val relPath = esc(meta["relativePath"]?.toString().orEmpty())
            val chunkCount = (meta["chunkCount"] as? Number)?.toInt() ?: 0
            val length = (meta["length"] as? Number)?.toInt() ?: 0
            val ts = (meta["timestamp"] as? Number)?.toLong() ?: 0L
            """{"id":"$id","title":"$title","relativePath":"$relPath","chunkCount":$chunkCount,"length":$length,"timestamp":$ts}"""
        }
        return "[$items]"
    }

    open fun formatTimestamp(epochMs: Long): String {
        if (epochMs <= 0L) return "unknown"
        return try {
            val ldt = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(TimeZone.currentSystemDefault())
            val month = ldt.monthNumber.toString().padStart(2, '0')
            val day = ldt.dayOfMonth.toString().padStart(2, '0')
            val hour = ldt.hour.toString().padStart(2, '0')
            val minute = ldt.minute.toString().padStart(2, '0')
            "${ldt.year}-$month-$day $hour:$minute"
        } catch (_: Exception) {
            epochMs.toString()
        }
    }

    /**
     * Returns a deterministic change report (Added / Updated / Deleted files with modification timestamps)
     * since [sinceEpochMs] or since the last saved watch checkpoint.
     */
    open fun getRecentChangesReport(
        scopePaths: List<String> = emptyList(),
        sinceEpochMs: Long? = null,
        advanceCheckpoint: Boolean = false
    ): String = lock.withLock {
        val now = PlatformSystem.currentTimeMillis()
        val effectiveSince = sinceEpochMs ?: lastWatchCheckpoint
        val normalizedScopes = scopePaths
            .map { it.trim().replace('\\', '/').trimStart('/').lowercase() }
            .filter { it.isNotEmpty() }

        fun inScope(path: String): Boolean {
            if (normalizedScopes.isEmpty()) return true
            val lp = path.replace('\\', '/').trimStart('/').lowercase()
            return normalizedScopes.any { s ->
                if (s == "__root__") !lp.contains('/')
                else if (s.endsWith("/")) lp.startsWith(s)
                else lp == s || lp.startsWith("$s/")
            }
        }

        val matchingEvents = changeHistory.filter { ev ->
            ev.detectedAt > effectiveSince && inScope(ev.relativePath)
        }

        // Collapse multiple events for the same file within the window to its latest event
        val latestByPath = linkedMapOf<String, VaultChangeEvent>()
        for (ev in matchingEvents) {
            latestByPath[ev.relativePath] = ev
        }

        val added = latestByPath.values.filter { it.changeType == "ADDED" }
        val updated = latestByPath.values.filter { it.changeType == "UPDATED" }
        val deleted = latestByPath.values.filter { it.changeType == "DELETED" }

        if (advanceCheckpoint) {
            lastWatchCheckpoint = now
            persistChangeLogLocked()
        }

        buildString {
            val sinceLabel = if (effectiveSince > 0L) formatTimestamp(effectiveSince) else "initial baseline"
            appendLine("Knowledge Vault Change Report (since $sinceLabel, checked at ${formatTimestamp(now)}):")
            appendLine("Summary: ${added.size} new, ${updated.size} updated, ${deleted.size} deleted (total indexed files: ${documentIndex.size})")
            if (added.isNotEmpty()) {
                appendLine("\nNew Files (${added.size}):")
                added.forEachIndexed { idx, ev ->
                    appendLine("${idx + 1}. ${ev.relativePath} (modified=${formatTimestamp(ev.fileLastModified)}, ${ev.length} chars)")
                }
            }
            if (updated.isNotEmpty()) {
                appendLine("\nUpdated Files (${updated.size}):")
                updated.forEachIndexed { idx, ev ->
                    appendLine("${idx + 1}. ${ev.relativePath} (modified=${formatTimestamp(ev.fileLastModified)}, ${ev.length} chars)")
                }
            }
            if (deleted.isNotEmpty()) {
                appendLine("\nDeleted Files (${deleted.size}):")
                deleted.forEachIndexed { idx, ev ->
                    appendLine("${idx + 1}. ${ev.relativePath} (deleted at ${formatTimestamp(ev.detectedAt)})")
                }
            }
            if (added.isEmpty() && updated.isEmpty() && deleted.isEmpty()) {
                appendLine("\nNo file additions, modifications, or deletions detected since $sinceLabel.")
            }
        }.trim()
    }

    private fun resolveChangeLogPath(): String? {
        val home = context?.properties?.getProperty("system.home")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return fs.resolve(home, "data/vault-change-log.json")
    }

    private fun recordChangeEventLocked(event: VaultChangeEvent) {
        changeHistory.add(event)
        while (changeHistory.size > 500) {
            changeHistory.removeAt(0)
        }
    }

    private fun loadChangeLogFromDisk() {
        val path = resolveChangeLogPath() ?: return
        if (!fs.exists(path)) return
        try {
            val raw = fs.readText(path)
            if (raw.isBlank()) return
            val map = JsonUtil.parseJsonStringToMap(raw)
            lock.withLock {
                lastWatchCheckpoint = (map["lastWatchCheckpoint"] as? Number)?.toLong() ?: 0L
                persistedFileMtimes.clear()
                val snaps = map["fileMtimes"] as? Map<*, *>
                snaps?.forEach { (k, v) ->
                    val key = k?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
                    val mtime = (v as? Number)?.toLong() ?: return@forEach
                    persistedFileMtimes[key] = mtime
                }
                changeHistory.clear()
                val events = (map["events"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
                for (ev in events) {
                    val rp = ev["relativePath"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
                    val ct = ev["changeType"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
                    val lm = (ev["fileLastModified"] as? Number)?.toLong() ?: 0L
                    val dt = (ev["detectedAt"] as? Number)?.toLong() ?: 0L
                    val len = (ev["length"] as? Number)?.toInt() ?: 0
                    changeHistory.add(VaultChangeEvent(rp, ct, lm, dt, len))
                }
            }
        } catch (e: Exception) {
            logger.warning("Failed to load vault change log from [$path]: ${e.message}")
        }
    }

    private fun persistChangeLogLocked() {
        val path = resolveChangeLogPath() ?: return
        try {
            val parent = path.substringBeforeLast('/').substringBeforeLast('\\')
            if (parent.isNotBlank()) fs.createDirectories(parent)
            val payload = mapOf(
                "lastWatchCheckpoint" to lastWatchCheckpoint,
                "fileMtimes" to persistedFileMtimes.toMap(),
                "events" to changeHistory.takeLast(500).map { ev ->
                    mapOf(
                        "relativePath" to ev.relativePath,
                        "changeType" to ev.changeType,
                        "fileLastModified" to ev.fileLastModified,
                        "detectedAt" to ev.detectedAt,
                        "length" to ev.length
                    )
                }
            )
            fs.writeText(path, JsonUtil.toPrettyJsonString(payload), append = false)
        } catch (_: Exception) {
        }
    }

    open fun clear(): Boolean {
        lock.withLock {
            documentIndex.clear()
            documentContents.clear()
            documentHashes.clear()
            searchScopePaths = emptyList()
            vectorStore.clear()
        }
        logger.info("KnowledgeVault cleared.")
        return true
    }

    open fun getVectorStore(): VectorStore = vectorStore

    open fun getEmbeddingModel(): ReveilaEmbeddingModel = embeddingModel

    /**
     * Splits long text into chunks with overlap for contextual integrity.
     */
    private fun chunkText(text: String, chunkSize: Int = 600, overlap: Int = 100): List<String> {
        if (text.length <= chunkSize) {
            return listOf(text.trim())
        }

        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + chunkSize, text.length)
            // Try not to cut words in half
            if (end < text.length) {
                val lastSpace = text.lastIndexOf(' ', end)
                if (lastSpace > start + chunkSize / 2) {
                    end = lastSpace
                }
            }

            val chunk = text.substring(start, end).trim()
            if (chunk.isNotBlank()) {
                chunks.add(chunk)
            }

            if (end >= text.length) break
            start = maxOf(start + 1, end - overlap)
        }

        return if (chunks.isEmpty()) listOf(text.trim()) else chunks
    }
}
