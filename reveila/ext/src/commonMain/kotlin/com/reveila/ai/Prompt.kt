package com.reveila.ai

import com.reveila.system.Constants
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.TimeFormat
import kotlinx.datetime.TimeZone

data class RenderedPrompt(
    val systemPrompt: String,
    val resolvedTemplate: ResolvedPromptTemplate
)

class Prompt private constructor() {

    companion object {
        private val NO_DOCS_SENTINEL_REGEX = Regex(
            "No relevant internal documents(?: found)?\\.?",
            RegexOption.IGNORE_CASE
        )

        @kotlin.jvm.JvmOverloads
        fun getSystemPrompt(
            role: String?,
            context: String?,
            constraints: String?,
            modelName: String? = null,
            systemHome: String? = null,
            mode: PromptMode = PromptMode.AGENTIC_JSON
        ): String {
            val rawContext = context?.trim().orEmpty()
            var extractedToolsText = ""
            var extractedVaultText = ""

            if (rawContext.isNotEmpty()) {
                if (rawContext.contains("Related Documents:", ignoreCase = true)) {
                    val beforeDocs = rawContext.substringBefore("Related Documents:").trim()
                    val afterDocs = rawContext.substringAfter("Related Documents:").trim()
                    if (beforeDocs.isNotEmpty()) {
                        extractedToolsText = beforeDocs.removePrefix("Available Tools:").trim()
                    }
                    extractedVaultText = afterDocs
                } else if (rawContext.startsWith("Available Tools:", ignoreCase = true)) {
                    extractedToolsText = rawContext.removePrefix("Available Tools:").trim()
                } else {
                    extractedVaultText = rawContext
                }
            }

            val syntheticTools = if (extractedToolsText.isNotBlank() && !extractedToolsText.equals("none", ignoreCase = true)) {
                extractedToolsText.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { toolName -> LlmTool().apply { name = toolName } }
            } else {
                emptyList()
            }

            return buildSystemPrompt(
                role = role,
                spaceName = null,
                tools = syntheticTools,
                vaultContext = extractedVaultText,
                constraints = constraints,
                modelName = modelName,
                systemHome = systemHome,
                mode = mode
            ).systemPrompt
        }

        fun buildSystemPrompt(
            role: String? = null,
            spaceName: String? = null,
            tools: List<LlmTool> = emptyList(),
            vaultContext: String? = null,
            aiMemoryContext: String? = null,
            constraints: String? = null,
            modelName: String? = null,
            systemHome: String? = null,
            mode: PromptMode = PromptMode.AGENTIC_JSON
        ): RenderedPrompt {
            val resolved = PromptTemplateRegistry.resolvePromptTemplate(
                modelName = modelName,
                systemHome = systemHome,
                mode = mode
            )

            val effectiveRole = role?.trim()?.takeIf { it.isNotEmpty() } ?: "generalist AI assistant"
            val effectiveSpace = spaceName?.trim()?.takeIf { it.isNotEmpty() } ?: AgentSession.DEFAULT_SPACE_NAME
            val cleanVault = cleanVaultContext(vaultContext)
            val hasVault = cleanVault.isNotEmpty()
            val cleanAiMemory = aiMemoryContext?.trim().orEmpty()
            val hasAiMemory = cleanAiMemory.isNotEmpty()

            val vaultOnlySection = if (hasVault) {
                """
## REFERENCE DOCUMENTS (OPTIONAL VAULT CONTEXT)
<vault_context>
$cleanVault
</vault_context>
""".trim()
            } else {
                ""
            }

            val aiMemorySection = if (hasAiMemory) {
                """
## AI MEMORY (PERSISTENT AI GENERATED DOCS)
<ai_memory>
$cleanAiMemory
</ai_memory>
""".trim()
            } else {
                ""
            }

            val vaultOnlyPlainSection = if (hasVault) {
                """
[Reference Documents]
$cleanVault
[/Reference Documents]
""".trim()
            } else {
                ""
            }

            val aiMemoryPlainSection = if (hasAiMemory) {
                """
[AI Memory]
$cleanAiMemory
[/AI Memory]
""".trim()
            } else {
                ""
            }

            val templateHasExplicitAiMemorySlot =
                resolved.body.contains("{{ai_memory_section}}") ||
                    resolved.body.contains("\${ai_memory_section}") ||
                    resolved.body.contains("{{ai_memory_plain_section}}") ||
                    resolved.body.contains("\${ai_memory_plain_section}")

            val vaultSection = if (templateHasExplicitAiMemorySlot) {
                vaultOnlySection
            } else {
                listOf(vaultOnlySection, aiMemorySection).filter { it.isNotEmpty() }.joinToString("\n\n")
            }

            val vaultPlainSection = if (templateHasExplicitAiMemorySlot) {
                vaultOnlyPlainSection
            } else {
                listOf(vaultOnlyPlainSection, aiMemoryPlainSection).filter { it.isNotEmpty() }.joinToString("\n\n")
            }

            val vaultConstraintsLine = when {
                hasVault && hasAiMemory ->
                    "- If the user asks about their private/internal files, workspace data, or saved AI memory/notes, prioritize and cite the Reference Documents inside <vault_context> and persistent AI Memory inside <ai_memory>; ignore unrelated excerpts on general questions. Only return status \"${Constants.AI_STATUS_INSUFFICIENT_CONTEXT}\" if the user explicitly asks about private records not present in <vault_context> or <ai_memory>."
                hasVault ->
                    "- If the user asks about their private/internal files or workspace data, prioritize and cite the Reference Documents inside <vault_context>; ignore unrelated excerpts on general questions. Only return status \"${Constants.AI_STATUS_INSUFFICIENT_CONTEXT}\" if the user explicitly asks about private records not present in <vault_context>."
                hasAiMemory ->
                    "- If the user asks about personal info, preferences, or saved notes/drafts, prioritize the persistent AI Memory inside <ai_memory>; ignore unrelated excerpts on general questions. Only return status \"${Constants.AI_STATUS_INSUFFICIENT_CONTEXT}\" if the user explicitly asks about private records not present in <ai_memory>."
                else ->
                    "- Only return status \"${Constants.AI_STATUS_INSUFFICIENT_CONTEXT}\" if the user explicitly asks about private workspace documents or files that have not been provided."
            }

            val validTools = tools.filter { !it.name.isNullOrBlank() }
            val toolsList = if (validTools.isNotEmpty()) {
                validTools.joinToString(", ") { it.name!!.trim() }
            } else {
                "None"
            }

            val toolsSection = if (validTools.isNotEmpty()) {
                val formattedTools = validTools.joinToString("\n") { tool ->
                    val desc = tool.description?.trim().orEmpty()
                    if (desc.isNotEmpty()) "- ${tool.name}: $desc" else "- ${tool.name}"
                }
                """
## AVAILABLE TOOLS
<available_tools>
$formattedTools
</available_tools>
""".trim()
            } else {
                ""
            }

            val toolCallFormatLine = if (validTools.isNotEmpty()) {
                """- "tool-call": (required when status is "{{status_tool_call}}"; an object or array of objects formatted as {"name": "<tool_name>", "arguments": {<tool_parameters>}}, e.g. {"name": "virtual_browser", "arguments": {"action": "search", "query": "latest news"}})"""
            } else {
                ""
            }

            val cleanConstraints = constraints?.trim()?.takeIf { it.isNotEmpty() }
            val currentLocalTimeLine = try {
                val nowStr = TimeFormat.timestamp(PlatformSystem.currentTimeMillis()).substringBefore(".")
                val tz = TimeZone.currentSystemDefault().id
                "Current local date/time: $nowStr ($tz). Use this to resolve relative dates/times for reminders and scheduled tasks."
            } catch (_: Exception) {
                null
            }
            val presentationGuidance = ResponsePresentationService.formatPromptGuidance(DeviceFormFactor.COMPACT_MOBILE)
            val hasWorkflowTools = validTools.any {
                val n = it.name.orEmpty()
                n.contains("workflow_plan") || n.contains("user_profile") || n.contains("vault_save_document")
            }
            val multiStepGuidance = if (hasWorkflowTools) {
                "Multi-step, browser & persistent AI memory workflows: " +
                    "(1) If the user explicitly names a website or URL (e.g. 'open weather.com'), ALWAYS navigate to that site first via virtual_browser(action=\"navigate\", url=...) instead of substituting a generic web search. " +
                    "(2) For multi-step goals (applying for a job, multi-page forms, bookings), call workflow_plan(action=\"create_plan\", goal=..., steps=[...]) first so progress is tracked visibly. " +
                    "(3) The AI Generated Docs folder (vault_save_document) is your persistent AI memory stored SEPARATELY from the swappable Knowledge Vault. Before asking the user for personal info or a resume/CV (e.g. when applying for a job online), ALWAYS check vault_save_document(action=\"list\") / vault_save_document(action=\"search\", query=\"resume personal info\") / vault_save_document(action=\"read\", ...) AND user_profile(action=\"get_profile\") first (and optionally knowledge_vault). " +
                    "(4) If personal info or a resume is NOT found in AI Generated Docs or user_profile, ask the user to provide their personal info or resume in chat (or via user_profile(action=\"ask_user\", fieldKey=..., question=...) for individual non-password form fields). Once the user provides personal info or a resume, IMMEDIATELY save it into the AI Generated Docs folder via vault_save_document(action=\"save\", filename=\"personal-info.md\" or \"resume.md\", content=...) AND save structured facts via user_profile(action=\"save_fields\", ...) so you remember them next time even if the user switches their Knowledge Vault folder. " +
                    "(5) Use virtual_browser(action=\"login\", ...) for website sign-in (never ask for passwords in plain text). " +
                    "(6) Call workflow_plan(action=\"update_step\", ...) after each milestone and verify the final confirmation page before calling workflow_plan(action=\"complete_plan\", summary=...)."
            } else {
                null
            }
            val mergedConstraints = listOfNotNull(currentLocalTimeLine, cleanConstraints, multiStepGuidance, presentationGuidance).joinToString("\n")
            val constraintsValue = mergedConstraints.ifBlank { "No additional rules" }
            val constraintsLine = "Additional rules:\n$mergedConstraints"

            val legacyContextSection = buildString {
                if (validTools.isNotEmpty() || hasVault || hasAiMemory) {
                    appendLine("## CONTEXT")
                    appendLine("<context_boundary>")
                    if (validTools.isNotEmpty()) {
                        appendLine("Available Tools: $toolsList")
                    }
                    if (hasVault) {
                        appendLine("Related Documents: $cleanVault")
                    }
                    if (hasAiMemory) {
                        appendLine("AI Memory: $cleanAiMemory")
                    }
                    append("</context_boundary>")
                }
            }.trim()

            val placeholders = mapOf(
                "role" to effectiveRole,
                "space_name" to effectiveSpace,
                "vault_section" to vaultSection,
                "vault_plain_section" to vaultPlainSection,
                "ai_memory_section" to aiMemorySection,
                "ai_memory_plain_section" to aiMemoryPlainSection,
                "ai_memory_docs" to cleanAiMemory,
                "vault_docs" to cleanVault,
                "vault_constraints_line" to vaultConstraintsLine,
                "tools_section" to toolsSection,
                "tools_list" to toolsList,
                "tool_call_format_line" to toolCallFormatLine,
                "constraints" to constraintsValue,
                "constraints_line" to constraintsLine,
                "context_section" to legacyContextSection,
                "insufficient_context_rule" to "",
                "status_completed" to Constants.AI_STATUS_COMPLETED,
                "status_insufficient_context" to Constants.AI_STATUS_INSUFFICIENT_CONTEXT,
                "status_escalate" to Constants.AI_STATUS_ESCALATE,
                "status_tool_call" to Constants.AI_STATUS_TOOL_CALL,
                "status_failed" to Constants.AI_STATUS_FAILED,
                // Legacy ${...} aliases
                "completed" to Constants.AI_STATUS_COMPLETED,
                "insufficient-context" to Constants.AI_STATUS_INSUFFICIENT_CONTEXT,
                "escalate" to Constants.AI_STATUS_ESCALATE,
                "tool-call" to Constants.AI_STATUS_TOOL_CALL,
                "failed" to Constants.AI_STATUS_FAILED
            )

            var rendered = resolved.body
            for ((key, value) in placeholders) {
                rendered = rendered
                    .replace("{{$key}}", value)
                    .replace("\${$key}", value)
            }
            rendered = rendered
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()

            return RenderedPrompt(
                systemPrompt = rendered,
                resolvedTemplate = resolved
            )
        }

        private fun cleanVaultContext(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val trimmed = raw.trim()
            if (NO_DOCS_SENTINEL_REGEX.containsMatchIn(trimmed) && !trimmed.contains("[Doc ")) {
                return ""
            }
            return trimmed
        }
    }
}
