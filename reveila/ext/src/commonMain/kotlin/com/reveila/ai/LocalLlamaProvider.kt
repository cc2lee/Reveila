package com.reveila.ai

import com.reveila.ai.util.GemmaPromptFormatter
import com.reveila.ai.util.Llama3PromptFormatter
import com.reveila.util.json.JsonUtil
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

open class LocalLlamaProvider : BaseLlmProvider() {

    companion object {
        @Volatile
        var nativeDelegate: OnDeviceInferenceDelegate? = null

        /**
         * Optional platform hook (e.g. Android [PlatformEngineBridge.ensureLocalModelLoadedBlocking])
         * to lazily reload the on-device GGUF model after it was released for memory savings
         * (app backgrounding, OS memory trim, or task kill).
         */
        @Volatile
        var onDemandModelLoader: (() -> Boolean)? = null

        fun registerNativeDelegate(delegate: OnDeviceInferenceDelegate?) {
            nativeDelegate = delegate
        }

        @kotlin.jvm.JvmOverloads
        fun formatMessages(
            messages: List<ReveilaMessage>,
            modelName: String?,
            systemHome: String? = null
        ): Pair<String, String> {
            val trimmed = modelName?.trim().orEmpty()
            val effectiveModel = if (
                trimmed.isEmpty() ||
                trimmed.equals("auto", ignoreCase = true) ||
                trimmed.contains("on-device", ignoreCase = true)
            ) {
                nativeDelegate?.getLoadedModelPath() ?: trimmed
            } else {
                trimmed
            }

            val spec = PromptTemplateRegistry.resolveChatFormattingSpec(effectiveModel, systemHome)
            if (spec.customMarkers != null) {
                return formatWithCustomMarkers(messages, spec.customMarkers) to spec.stopToken
            }

            // For unrecognized local GGUF models without a template file, ask the loaded GGUF header first.
            val hasExplicitTemplate = !spec.matchedTemplateId.startsWith("heuristic:")
            if (!hasExplicitTemplate &&
                effectiveModel.isNotBlank() &&
                PromptTemplateRegistry.inferModelFamily(effectiveModel) == null
            ) {
                val delegate = nativeDelegate
                if (delegate != null && delegate.isModelLoaded()) {
                    delegate.formatChatMessages(messages)?.let { return it }
                }
            }

            return when (spec.chatFormat) {
                ChatFormat.CHATML -> formatChatMl(messages) to spec.stopToken
                ChatFormat.LLAMA3 -> Llama3PromptFormatter.format(messages) to spec.stopToken
                ChatFormat.GEMMA -> GemmaPromptFormatter.format(messages) to spec.stopToken
                ChatFormat.PHI3 -> formatPhi3(messages) to spec.stopToken
                ChatFormat.MISTRAL -> formatMistral(messages) to spec.stopToken
                ChatFormat.CUSTOM -> formatChatMl(messages) to spec.stopToken.ifEmpty { "<|im_end|>" }
            }
        }

        private fun formatChatMl(messages: List<ReveilaMessage>): String {
            val sb = StringBuilder()
            for (msg in messages) {
                val role = when (msg.role) {
                    LlmRole.SYSTEM -> "system"
                    LlmRole.USER -> "user"
                    LlmRole.ASSISTANT -> "assistant"
                    LlmRole.TOOL -> "tool"
                }
                sb.append("<|im_start|>").append(role).append("\n")
                sb.append(msg.content.trim()).append("<|im_end|>\n")
            }
            sb.append("<|im_start|>assistant\n")
            return sb.toString()
        }

        private fun formatPhi3(messages: List<ReveilaMessage>): String {
            val sb = StringBuilder()
            for (msg in messages) {
                val roleTag = when (msg.role) {
                    LlmRole.SYSTEM -> "<|system|>"
                    LlmRole.USER -> "<|user|>"
                    LlmRole.ASSISTANT -> "<|assistant|>"
                    LlmRole.TOOL -> "<|user|>"
                }
                sb.append(roleTag).append("\n")
                    .append(msg.content.trim())
                    .append("<|end|>\n")
            }
            sb.append("<|assistant|>\n")
            return sb.toString()
        }

        private fun formatMistral(messages: List<ReveilaMessage>): String {
            val sb = StringBuilder()
            sb.append("<s>")
            val pendingUser = mutableListOf<String>()
            for (msg in messages) {
                val text = msg.content.trim()
                if (text.isEmpty()) continue
                when (msg.role) {
                    LlmRole.SYSTEM, LlmRole.USER -> pendingUser.add(text)
                    LlmRole.TOOL -> pendingUser.add("[Tool Result]\n$text")
                    LlmRole.ASSISTANT -> {
                        if (pendingUser.isNotEmpty()) {
                            sb.append("[INST] ").append(pendingUser.joinToString("\n\n")).append(" [/INST]")
                            pendingUser.clear()
                        }
                        sb.append(" ").append(text).append("</s>")
                    }
                }
            }
            if (pendingUser.isNotEmpty()) {
                sb.append("[INST] ").append(pendingUser.joinToString("\n\n")).append(" [/INST]")
            } else {
                sb.append("[INST] [/INST]")
            }
            return sb.toString()
        }

        private fun formatWithCustomMarkers(
            messages: List<ReveilaMessage>,
            markers: CustomChatMarkers
        ): String {
            val sb = StringBuilder()
            if (markers.bos.isNotEmpty()) {
                sb.append(markers.bos)
            }
            val userPre = markers.userPrefix ?: "<|im_start|>user\n"
            val userSuf = markers.userSuffix ?: "<|im_end|>\n"
            val sysPre = markers.systemPrefix ?: userPre
            val sysSuf = markers.systemSuffix ?: userSuf
            val asstPre = markers.assistantPrefix ?: "<|im_start|>assistant\n"
            val asstSuf = markers.assistantSuffix ?: "<|im_end|>\n"
            val genPre = markers.assistantGenerationPrefix ?: asstPre

            if (markers.foldSystemIntoUser) {
                val pendingUser = mutableListOf<String>()
                fun flushUser() {
                    if (pendingUser.isNotEmpty()) {
                        sb.append(userPre).append(pendingUser.joinToString("\n\n")).append(userSuf)
                        pendingUser.clear()
                    }
                }
                for (msg in messages) {
                    val content = msg.content.trim()
                    if (content.isEmpty()) continue
                    when (msg.role) {
                        LlmRole.SYSTEM, LlmRole.USER -> pendingUser.add(content)
                        LlmRole.TOOL -> pendingUser.add("[Tool Result]\n$content")
                        LlmRole.ASSISTANT -> {
                            flushUser()
                            sb.append(asstPre).append(content).append(asstSuf)
                        }
                    }
                }
                flushUser()
            } else {
                for (msg in messages) {
                    val content = msg.content.trim()
                    if (content.isEmpty()) continue
                    when (msg.role) {
                        LlmRole.SYSTEM -> sb.append(sysPre).append(content).append(sysSuf)
                        LlmRole.USER -> sb.append(userPre).append(content).append(userSuf)
                        LlmRole.ASSISTANT -> sb.append(asstPre).append(content).append(asstSuf)
                        LlmRole.TOOL -> sb.append(userPre).append("[Tool Result]\n").append(content).append(userSuf)
                    }
                }
            }
            sb.append(genPre)
            return sb.toString()
        }
    }

    init {
        this.endpoint = "local://on-device"
    }

    private fun resolveSystemHome(request: LlmRequest): String? {
        val fromMetadata = request.metadata["system_home"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        return fromMetadata ?: context?.properties?.getProperty("system.home")?.trim()?.takeIf { it.isNotEmpty() }
    }

    @Throws(LlmException::class)
    override fun buildRequestBody(request: LlmRequest): String {
        val (formattedPrompt, stopToken) = formatMessages(request.messages, model, resolveSystemHome(request))
        val maxTokens = (request.metadata["max_tokens"] as? Number)?.toInt() ?: 1024
        val grammar = (request.metadata["gbnf_grammar"] as? String)?.trim() ?: ""

        val json = buildJsonObject {
            put("prompt", formattedPrompt)
            put("temperature", request.temperature ?: temperature)
            put("n_predict", maxTokens)
            put("stream", false)
            if (stopToken.isNotEmpty()) {
                put("stop", buildJsonArray { add(JsonPrimitive(stopToken)) })
            }
            if (grammar.isNotEmpty()) {
                put("grammar", grammar)
            }
        }

        return json.toString()
    }

    @Throws(LlmException::class)
    override fun getHeaders(): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        headers["Content-Type"] = "application/json"
        return headers
    }

    @Throws(LlmException::class)
    override fun parseResponse(json: String): LlmResponse {
        val llmResponse = LlmResponse()
        try {
            val root = Json.parseToJsonElement(json).jsonObject
            val content = root["content"]?.jsonPrimitive?.content?.trim()
                ?: root["choices"]?.let {
                    try {
                        val choicesArr = it as? kotlinx.serialization.json.JsonArray
                        choicesArr?.getOrNull(0)?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.content?.trim()
                    } catch (e: Exception) {
                        null
                    }
                }
                ?: ""
            llmResponse.content = content
        } catch (e: Exception) {
            llmResponse.content = ""
        }
        return llmResponse
    }

    @Throws(LlmException::class)
    override fun invoke(request: LlmRequest): LlmResponse {
        // 1. Primary path: In-process native JNI engine (zero HTTP overhead).
        // If previously unloaded due to Android memory trim / backgrounding / task kill, lazily reload.
        var delegate = nativeDelegate
        if (delegate == null || !delegate.isModelLoaded()) {
            val reloaded = try {
                onDemandModelLoader?.invoke() == true
            } catch (_: Exception) {
                false
            }
            if (reloaded) {
                delegate = nativeDelegate
            }
        }
        if (delegate != null && delegate.isModelLoaded()) {
            try {
                val (formattedPrompt, stopToken) = formatMessages(request.messages, model, resolveSystemHome(request))
                val maxTokens = (request.metadata["max_tokens"] as? Number)?.toInt() ?: 1024
                val grammar = (request.metadata["gbnf_grammar"] as? String)?.trim() ?: ""
                val rawText = delegate.generateBlocking(formattedPrompt, stopToken, maxTokens, grammar).trim()
                if (rawText.isNotEmpty()) {
                    if (grammar.isNotEmpty()) {
                        return LlmResponse().apply { content = rawText }
                    }
                    val cleanedCandidate = JsonUtil.clean(rawText)
                    val isAgenticJsonEnvelope = if (!cleanedCandidate.isNullOrBlank() && cleanedCandidate.startsWith("{")) {
                        try {
                            val parsed = JsonUtil.parseJsonStringToMap(cleanedCandidate)
                            parsed.containsKey("status") &&
                                (parsed.containsKey("result") || parsed.containsKey("tool-call") || parsed.containsKey("reasoning"))
                        } catch (_: Exception) {
                            false
                        }
                    } else {
                        false
                    }
                    if (isAgenticJsonEnvelope) {
                        return LlmResponse().apply { content = cleanedCandidate!! }
                    }
                    val jsonResult = buildJsonObject {
                        put("status", "COMPLETED")
                        put("reasoning", "Executed in-process native GGUF inference.")
                        put("result", rawText)
                        put("confidence-score", 0.95)
                    }
                    return LlmResponse().apply { content = jsonResult.toString() }
                }
            } catch (e: Exception) {
                logger.warning("In-process native delegate failed (${e.message}), evaluating fallback.")
            }
        }

        // 2. Optional external HTTP server (only when an explicit http/https endpoint is configured)
        val configuredEp = endpoint?.trim() ?: ""
        if (configuredEp.startsWith("http://") || configuredEp.startsWith("https://")) {
            getHttpClientService()?.let { http ->
                if (http.readTimeout < 240) {
                    http.readTimeout = 240
                }
            }

            var baseEp = configuredEp
            if (!baseEp.endsWith("/completion") && !baseEp.endsWith("/v1/chat/completions")) {
                baseEp = if (baseEp.endsWith("/")) "${baseEp}completion" else "$baseEp/completion"
            }

            // Only probe the configured endpoint (avoid hanging 21s on Android-emulator 10.0.2.2 on Desktop)
            val candidateEndpoints = listOf(baseEp).distinct()

            var lastError: String? = null
            for (ep in candidateEndpoints) {
                try {
                    this.endpoint = ep
                    val res = super.invoke(request)
                    if (!res.content.isNullOrBlank()) {
                        this.endpoint = configuredEp
                        return res
                    }
                    logger.warning("LocalLlamaProvider received empty content from $ep")
                } catch (e: Exception) {
                    lastError = e.message
                    logger.warning("LocalLlamaProvider HTTP call to $ep failed: ${e.message}")
                }
            }
            this.endpoint = configuredEp

            if (lastError != null && lastError.contains("timed out", ignoreCase = true)) {
                val jsonTimeout = buildJsonObject {
                    put("status", "COMPLETED")
                    put("reasoning", "Local llama-server timed out during inference.")
                    put(
                        "result",
                        "Local llama-server at $baseEp is running, but timed out while evaluating your prompt. " +
                            "CPU-only inference on large models (e.g. 14B) can be slow—try a smaller 3B/7B GGUF model, " +
                            "or connect a GPU-accelerated Ollama model in Settings."
                    )
                    put("confidence-score", 0.5)
                }
                return LlmResponse().apply { content = jsonTimeout.toString() }
            }
        }

        // 3. Sovereign on-device KnowledgeVault RAG synthesis fallback
        logger.info("Executing sovereign on-device RAG reasoning fallback.")
        return executeOnDeviceInference(request)
    }

    private fun executeOnDeviceInference(request: LlmRequest): LlmResponse {
        val userMsg = request.messages.lastOrNull { it.role() == LlmRole.USER }?.content()?.trim() ?: ""
        val systemMsg = request.messages.firstOrNull { it.role() == LlmRole.SYSTEM }?.content() ?: ""

        val rawVaultContext = when {
            systemMsg.contains("<vault_context>") && systemMsg.contains("</vault_context>") ->
                systemMsg.substringAfter("<vault_context>").substringBefore("</vault_context>").trim()
            systemMsg.contains("[Reference Documents]") && systemMsg.contains("[/Reference Documents]") ->
                systemMsg.substringAfter("[Reference Documents]").substringBefore("[/Reference Documents]").trim()
            systemMsg.contains("Related Documents:") ->
                systemMsg.substringAfter("Related Documents:")
                    .substringBefore("</context_boundary>")
                    .substringBefore("\n## ")
                    .substringBefore("Always follow")
                    .trim()
            else -> ""
        }

        val rawAiMemoryContext = when {
            systemMsg.contains("<ai_memory>") && systemMsg.contains("</ai_memory>") ->
                systemMsg.substringAfter("<ai_memory>").substringBefore("</ai_memory>").trim()
            systemMsg.contains("[AI Memory]") && systemMsg.contains("[/AI Memory]") ->
                systemMsg.substringAfter("[AI Memory]").substringBefore("[/AI Memory]").trim()
            else -> ""
        }

        val combinedVaultContext = listOf(rawVaultContext, rawAiMemoryContext)
            .filter { it.isNotBlank() && !it.contains("No relevant internal documents found.") }
            .joinToString("\n\n")

        val vaultSnippets = if (combinedVaultContext.isNotBlank()) {
            combinedVaultContext
        } else {
            try {
                val kv = context?.getProxy("KnowledgeVault")
                val searched = kv?.invoke("search", arrayOf<Any?>(userMsg.ifBlank { "overview" }, 4))?.toString()?.trim() ?: ""
                if (searched.isNotBlank() && !searched.contains("No relevant internal documents found.")) searched else ""
            } catch (_: Exception) {
                ""
            }
        }

        val answerText = synthesizePromptResponse(userMsg, vaultSnippets)

        val jsonResult = buildJsonObject {
            put("status", "COMPLETED")
            put("reasoning", "Synthesized response from user prompt and indexed Reference Documents.")
            put("result", answerText)
            put("confidence-score", 0.95)
        }

        val response = LlmResponse()
        response.content = jsonResult.toString()
        return response
    }

    private fun synthesizePromptResponse(userPrompt: String, vaultSnippets: String): String {
        val promptLower = userPrompt.lowercase().trim()
        val stopWords = setOf(
            "the", "a", "an", "is", "are", "was", "were", "be", "been", "being",
            "in", "on", "at", "to", "for", "of", "with", "by", "from", "about",
            "what", "which", "who", "whom", "whose", "where", "when", "why", "how",
            "can", "could", "would", "should", "do", "does", "did", "have", "has",
            "had", "my", "your", "our", "their", "this", "that", "these", "those",
            "me", "tell", "give", "show", "please", "and", "or", "but", "if", "you"
        )
        val queryTokens = promptLower
            .split(Regex("[^a-z0-9_-]+"))
            .filter { it.length >= 2 && it !in stopWords }

        // Parse individual document entries from vaultSnippets
        data class DocExcerpt(
            val header: String,
            val fileName: String,
            val body: String,
            val isPriority: Boolean
        )

        val excerpts = mutableListOf<DocExcerpt>()
        if (vaultSnippets.isNotBlank()) {
            val blocks = vaultSnippets.split(Regex("(?=\\[Doc \\d+)"))
                .map { it.trim() }
                .filter { it.isNotBlank() }

            for (block in blocks) {
                val headerEnd = block.indexOf("]:")
                val header = if (headerEnd > 0) block.substring(0, headerEnd + 1) else "[Document]"
                val isPriority = header.contains("Priority Keyword", ignoreCase = true)
                val remainder = if (headerEnd > 0) block.substring(headerEnd + 2).trim() else block
                val fileEnd = remainder.indexOf(']')
                val fileName = if (remainder.startsWith("[") && fileEnd > 1) {
                    remainder.substring(1, fileEnd).trim()
                } else {
                    "Reference Document"
                }
                val body = if (remainder.startsWith("[") && fileEnd > 1) {
                    remainder.substring(fileEnd + 1).trim()
                } else {
                    remainder
                }
                if (body.isNotBlank()) {
                    excerpts.add(DocExcerpt(header, fileName, body, isPriority))
                }
            }
        }

        // Check if greeting
        val normalizedPrompt = promptLower.replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val isGreeting = normalizedPrompt in setOf(
            "hi", "hello", "hey", "greetings", "good morning", "good afternoon", "good evening"
        )
        if (isGreeting) {
            return if (excerpts.isNotEmpty()) {
                val docNames = excerpts.map { it.fileName }.distinct().joinToString(", ")
                "Hello! I'm Aegis, your assistant in the Aegin app. I currently have ${excerpts.map { it.fileName }.distinct().size} reference document(s) indexed ($docNames). What would you like to analyze or ask about?"
            } else {
                "Hello! I'm Aegis, your assistant in the Aegin app. Ask me a question or add documents to Documents/Reveila to analyze them."
            }
        }

        // Check if identity / self-introduction / capability intent
        val isIdentityQuestion = normalizedPrompt in setOf(
            "who are you", "what are you", "who is aegin", "what is aegin", "who is aegis", "what is aegis",
            "tell me about yourself", "introduce yourself", "your name", "what is your name"
        ) || normalizedPrompt.startsWith("who are you ") || normalizedPrompt.startsWith("what are you ")
        if (isIdentityQuestion) {
            val docCount = excerpts.map { it.fileName }.distinct().size
            return buildString {
                append("I'm Aegis, your assistant in the Aegin app powered by Reveila. ")
                append("I run privately on your device to help you search and synthesize your Knowledge Vault, answer questions, and automate tasks—with optional Cloud AI support when you choose (available capabilities are subject to the configured LLM).")
                if (docCount > 0) {
                    append(" ($docCount reference document(s) currently indexed.)")
                }
            }
        }

        val isCapabilityQuestion = normalizedPrompt in setOf(
            "what can you do", "how can you help", "how do you work", "help", "how are you"
        )
        if (isCapabilityQuestion) {
            return if (normalizedPrompt == "how are you") {
                "I'm running smoothly on-device and ready to help! Ask me about your indexed documents or launch a workflow in Spaces."
            } else {
                "I can search and summarize documents in your Knowledge Vault, answer questions using on-device or cloud AI, and run scheduled automations in Spaces with Human-in-the-Loop approval (specific capabilities are subject to the configured LLM)."
            }
        }

        // Check if the user is asking to list/summarize all documents
        val isSummaryOrListIntent = queryTokens.any {
            it in setOf("summarize", "summary", "documents", "files", "folder", "list", "overview", "all", "content", "contents", "vault")
        }

        // If no relevant documents matched and no local LLM engine is loaded/running
        if (excerpts.isEmpty()) {
            return if (isSummaryOrListIntent) {
                "No matching documents were found in your Knowledge Vault (and no on-device GGUF model is currently running). Add your .md, .txt, .docx, or .json files to your Vault folder and tap Scan Vault, or select an On-Device / Cloud LLM in Settings."
            } else {
                "No on-device GGUF model is loaded and no local llama-server is running to answer this question. Download/load an on-device model or select a Cloud LLM in Settings (or add relevant files to your Knowledge Vault)."
            }
        }

        if (queryTokens.isEmpty() && !isSummaryOrListIntent) {
            val docNames = excerpts.map { it.fileName }.distinct().joinToString(", ")
            return "Could you share a bit more detail about what you'd like to know? I can answer questions or search your indexed documents ($docNames)."
        }

        // Extract and score individual lines/sentences from all excerpts against queryTokens
        data class ScoredLine(
            val fileName: String,
            val text: String,
            val score: Int,
            val isPriority: Boolean
        )

        val scoredLines = mutableListOf<ScoredLine>()
        for (ex in excerpts) {
            val rawLines = ex.body
                .split(Regex("[\\r\\n]+|(?<=[.!?])\\s+"))
                .map { it.trim().removePrefix("#").trim() }
                .filter { it.length > 3 }

            for (line in rawLines) {
                val lineLower = line.lowercase()
                val fileLower = ex.fileName.lowercase()
                val tokenHits = queryTokens.count { tok ->
                    lineLower.contains(tok) || fileLower.contains(tok)
                }
                val exactPhraseBonus = if (promptLower.length >= 4 && lineLower.contains(promptLower)) 3 else 0
                val priorityBonus = if (ex.isPriority) 1 else 0
                scoredLines.add(
                    ScoredLine(
                        fileName = ex.fileName,
                        text = line,
                        score = tokenHits * 2 + exactPhraseBonus + priorityBonus,
                        isPriority = ex.isPriority
                    )
                )
            }
        }

        val directMatches = scoredLines
            .filter { it.score >= 2 }
            .sortedByDescending { it.score }
            .distinctBy { it.text }
            .take(5)

        return buildString {
            if (directMatches.isNotEmpty() && !isSummaryOrListIntent) {
                appendLine("Based on your Reference Documents for \"$userPrompt\":")
                appendLine()
                for (match in directMatches) {
                    appendLine("• [${match.fileName}] ${match.text}")
                }
                val priorityDocs = excerpts.filter { it.isPriority }.map { it.fileName }.distinct()
                if (priorityDocs.isNotEmpty()) {
                    appendLine()
                    append("Priority keyword documents included: ${priorityDocs.joinToString(", ")}")
                }
            } else if (isSummaryOrListIntent || directMatches.isNotEmpty()) {
                val docNames = excerpts.map { it.fileName }.distinct()
                appendLine("Summary of indexed documents (${docNames.joinToString(", ")}):")
                appendLine()
                for (ex in excerpts.distinctBy { it.fileName to it.body }) {
                    val previewLines = ex.body
                        .lines()
                        .map { it.trim().removePrefix("#").trim() }
                        .filter { it.isNotBlank() }
                        .take(4)
                    appendLine("📄 ${ex.fileName}${if (ex.isPriority) " (Priority Keyword Match)" else ""}:")
                    for (pLine in previewLines) {
                        appendLine("  • $pLine")
                    }
                }
            } else {
                val docNames = excerpts.map { it.fileName }.distinct().joinToString(", ")
                appendLine("No exact match for \"$userPrompt\" was found in the indexed documents ($docNames).")
                appendLine()
                appendLine("Closest available context from your Reference Documents Folder:")
                for (ex in excerpts.take(2)) {
                    val preview = ex.body.lines()
                        .map { it.trim().removePrefix("#").trim() }
                        .filter { it.isNotBlank() }
                        .take(3)
                        .joinToString(" — ")
                    appendLine("• [${ex.fileName}] $preview")
                }
            }
        }.trim()
    }

    override fun isConfigured(): Boolean {
        val ep = endpoint?.trim().orEmpty()
        if (ep.isEmpty()) return false
        if (nativeDelegate?.isModelLoaded() == true) return true

        val sysHome = context?.properties?.getProperty("system.home")?.trim().orEmpty()
        val isHttpEndpoint = ep.startsWith("http://", ignoreCase = true) ||
            ep.startsWith("https://", ignoreCase = true)
        if (isHttpEndpoint) {
            // A loopback llama-server endpoint only represents a usable on-device model when the
            // GGUF it serves is actually present on this device (or a native JNI model is loaded).
            // Otherwise "Auto" routing selects On-Device Model and inference fails with
            // "model not found" (e.g. Aegin Mobile has no downloaded model but still carries
            // Endpoint=http://127.0.0.1:8888/completion from the bundled llm.json).
            val isLoopback = ep.contains("127.0.0.1", ignoreCase = true) ||
                ep.contains("localhost", ignoreCase = true)
            if (!isLoopback) return true
            if (sysHome.isEmpty()) {
                // Context-less unit tests without a system.home filesystem attached
                return true
            }
            return hasLocalModelFile(sysHome)
        }

        if (sysHome.isEmpty()) {
            // Context-less unit tests without a system.home filesystem attached
            return true
        }
        return hasLocalModelFile(sysHome)
    }

    private fun hasLocalModelFile(sysHome: String): Boolean {
        val fs = com.reveila.system.io.PlatformFileSystem()
        val modelName = model?.trim().orEmpty()
        if (modelName.isNotEmpty() && !modelName.equals("auto", ignoreCase = true)) {
            val exactPath = fs.resolve(sysHome, "models/$modelName")
            if (fs.exists(exactPath)) return true
        }
        val modelsDir = fs.resolve(sysHome, "models")
        return fs.exists(modelsDir) && fs.listRelativePaths(modelsDir, ".gguf").isNotEmpty()
    }

    override fun testConnection(timeoutSeconds: Long): Pair<Boolean, String> {
        val modelName = model?.trim().orEmpty()
        if (modelName.isBlank()) {
            return false to "Embedded GGUF model name is required."
        }
        if (nativeDelegate?.isModelLoaded() == true) {
            return true to "On-device native GGUF runtime loaded ($modelName)."
        }

        val ep = endpoint?.trim().orEmpty()
        if (ep.startsWith("http://") || ep.startsWith("https://")) {
            val targetUrl = when {
                ep.endsWith("/completion") || ep.endsWith("/v1/chat/completions") -> ep
                ep.endsWith("/") -> "${ep}completion"
                else -> "$ep/completion"
            }
            val originalEndpoint = this.endpoint
            val (ok, msg) = try {
                this.endpoint = targetUrl
                super.testConnection(timeoutSeconds)
            } finally {
                this.endpoint = originalEndpoint
            }
            if (ok) {
                return true to "Local llama-server verified ($modelName) at $targetUrl."
            }
            val sysHome = context?.properties?.getProperty("system.home")?.trim().orEmpty()
            if (sysHome.isNotEmpty()) {
                val fs = com.reveila.system.io.PlatformFileSystem()
                val modelPath = fs.resolve(sysHome, "models/$modelName")
                if (fs.exists(modelPath)) {
                    return false to "GGUF file '$modelName' is downloaded, but no local llama-server responded at $targetUrl ($msg). Install/start llama-server or use a Self-Hosted / Cloud AI."
                }
            }
            return false to "Local llama-server did not respond at $targetUrl ($msg)."
        }

        val sysHome = context?.properties?.getProperty("system.home")?.trim().orEmpty()
        if (sysHome.isNotEmpty()) {
            val fs = com.reveila.system.io.PlatformFileSystem()
            val modelPath = fs.resolve(sysHome, "models/$modelName")
            if (fs.exists(modelPath)) {
                return false to "GGUF file '$modelName' is staged on disk, but no local inference runtime (JNI or llama-server) is active."
            }
        }
        return false to "GGUF model '$modelName' is not downloaded locally and no local inference runtime responded."
    }
}
