package com.reveila.ai

/**
 * Coordinates Reveila's "Conductor + Specialists" multimodal multi-LLM orchestration.
 *
 * 1. **Attachment Preprocessing**: When a user attaches images, audio, or video to a prompt:
 *    - If the active primary worker LLM natively supports that modality, attachments pass through directly.
 *    - Otherwise, Reveila invokes the configured Specialist LLM (e.g., Vision, Audio STT, Video) first,
 *      collects its structured analysis, and feeds it to the main Worker LLM to finalize the response.
 * 2. **Mid-Turn Specialist Delegation**: Allows the main Worker LLM (Conductor) to call specialist
 *    models (e.g., `IMAGE_GENERATION`, `VISION`, `AUDIO_INPUT`, `AUDIO_OUTPUT`, `VIDEO_INPUT`)
 *    mid-turn via [com.reveila.tools.MultimodalSpecialistTool] and synthesize all outputs into one answer.
 */
open class MultimodalOrchestrator(
    private val llmFactoryProvider: () -> LlmProviderFactory?,
    private val auditLogger: (action: String, details: String) -> Unit = { _, _ -> }
) {
    data class SpecialistResult(
        val ok: Boolean,
        val capability: ModelCapability,
        val providerName: String = "",
        val textOutput: String = "",
        val generatedAttachments: List<MediaAttachment> = emptyList(),
        val error: String? = null
    )

    data class AttachmentPreprocessResult(
        val enrichedPrompt: String,
        val passthroughAttachments: List<MediaAttachment>,
        val specialistResults: List<SpecialistResult>
    )

    /**
     * Evaluates [attachments] against [primaryWorker]'s declared capabilities.
     * Attachments natively supported by [primaryWorker] are preserved in [AttachmentPreprocessResult.passthroughAttachments].
     * Unsupported modalities are routed to their respective configured Specialist LLMs and folded into [AttachmentPreprocessResult.enrichedPrompt].
     */
    open fun preprocessAttachments(
        userPrompt: String,
        attachments: List<MediaAttachment>,
        primaryWorker: LlmProvider?
    ): AttachmentPreprocessResult {
        if (attachments.isEmpty()) {
            return AttachmentPreprocessResult(
                enrichedPrompt = userPrompt,
                passthroughAttachments = emptyList(),
                specialistResults = emptyList()
            )
        }

        val passthrough = mutableListOf<MediaAttachment>()
        val specialistOutputs = mutableListOf<SpecialistResult>()
        val contextBlocks = mutableListOf<String>()

        for (att in attachments) {
            val reqCap = att.modality.requiredInputCapability()
            if (att.modality == MediaModality.DOCUMENT ||
                (primaryWorker != null && primaryWorker.supportsCapability(reqCap))
            ) {
                passthrough.add(att)
                continue
            }

            val instruction = when (att.modality) {
                MediaModality.IMAGE ->
                    "Inspect the attached image carefully and provide a concise, factual visual description and any visible text relevant to the user's request: \"$userPrompt\""
                MediaModality.AUDIO ->
                    "Transcribe and summarize the attached audio clip accurately for the user's request: \"$userPrompt\""
                MediaModality.VIDEO ->
                    "Analyze the attached video clip (key scenes, dialogue, and visual events) relevant to the user's request: \"$userPrompt\""
                MediaModality.DOCUMENT ->
                    "Extract the key facts from the attached document relevant to: \"$userPrompt\""
            }

            val specResult = invokeSpecialist(
                capability = reqCap,
                prompt = instruction,
                attachments = listOf(att)
            )
            specialistOutputs.add(specResult)

            val label = att.fileName.ifBlank { att.id }
            if (specResult.ok && specResult.textOutput.isNotBlank()) {
                contextBlocks.add(
                    "[Specialist ${att.modality.name} Analysis via ${specResult.providerName} | Attachment: $label]\n${specResult.textOutput.trim()}"
                )
            } else {
                contextBlocks.add(
                    "[Attachment Notice | $label (${att.modality.name})]: ${specResult.error ?: "No specialist model configured for ${reqCap.name}."}"
                )
            }
        }

        val finalPrompt = if (contextBlocks.isEmpty()) {
            userPrompt
        } else {
            buildString {
                appendLine(userPrompt.trim())
                appendLine()
                appendLine("## SPECIALIST MEDIA CONTEXT")
                appendLine(contextBlocks.joinToString("\n\n"))
            }.trim()
        }

        return AttachmentPreprocessResult(
            enrichedPrompt = finalPrompt,
            passthroughAttachments = passthrough,
            specialistResults = specialistOutputs
        )
    }

    /**
     * Invokes a configured Specialist LLM for [capability] (e.g., IMAGE_GENERATION, VISION, AUDIO_INPUT, VIDEO_INPUT).
     */
    open fun invokeSpecialist(
        capability: ModelCapability,
        prompt: String,
        attachments: List<MediaAttachment> = emptyList(),
        preferredProvider: String? = null
    ): SpecialistResult {
        val factory = llmFactoryProvider()
            ?: return SpecialistResult(
                ok = false,
                capability = capability,
                error = "LlmProviderFactory is not available."
            )

        val specialist = preferredProvider?.trim()?.takeIf { it.isNotEmpty() }?.let { factory.getProvider(it) }
            ?: factory.resolveSpecialistProvider(capability)
            ?: return SpecialistResult(
                ok = false,
                capability = capability,
                error = "No enabled specialist LLM provider is configured for capability ${capability.name}. Configure one in Settings -> AI Models."
            )

        val systemDirective = when (capability) {
            ModelCapability.IMAGE_GENERATION ->
                "You are a specialized Image Generation model. Generate the requested image accurately and concisely describe the generated visual."
            ModelCapability.VISION ->
                "You are a specialized Vision analysis model. Provide accurate, structured visual observations and OCR text."
            ModelCapability.AUDIO_INPUT ->
                "You are a specialized Audio transcription & understanding model. Transcribe accurately and note key audio details."
            ModelCapability.AUDIO_OUTPUT ->
                "You are a specialized Speech Synthesis (TTS) model. Generate the requested audio output."
            ModelCapability.VIDEO_INPUT ->
                "You are a specialized Video understanding model. Summarize visual events, timestamps, and spoken content."
            else ->
                "You are a specialized AI worker for ${capability.name}."
        }

        return try {
            val req = LlmRequest.builder()
                .addMetadata("specialist_capability", capability.name)
                .addMessage(ReveilaMessage.system(systemDirective))
                .addMessage(ReveilaMessage.user(prompt, attachments = attachments))
                .build()

            val resp = specialist.invoke(req)
            val text = resp.content?.trim().orEmpty()
            auditLogger(
                "MULTIMODAL_SPECIALIST_INVOKED",
                "capability=${capability.name} provider=${specialist.getName()} attachmentsIn=${attachments.size} attachmentsOut=${resp.attachments.size}"
            )
            SpecialistResult(
                ok = true,
                capability = capability,
                providerName = specialist.getName(),
                textOutput = text,
                generatedAttachments = resp.attachments
            )
        } catch (e: Exception) {
            auditLogger(
                "MULTIMODAL_SPECIALIST_FAILED",
                "capability=${capability.name} provider=${specialist.getName()} error=${e.message}"
            )
            SpecialistResult(
                ok = false,
                capability = capability,
                providerName = specialist.getName(),
                error = "Specialist [${specialist.getName()}] failed: ${e.message}"
            )
        }
    }

    /**
     * Returns a capability -> providerName summary of currently available specialists.
     */
    open fun describeConfiguredSpecialists(): Map<String, String> {
        val factory = llmFactoryProvider() ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        for (cap in listOf(
            ModelCapability.VISION,
            ModelCapability.IMAGE_GENERATION,
            ModelCapability.AUDIO_INPUT,
            ModelCapability.AUDIO_OUTPUT,
            ModelCapability.VIDEO_INPUT
        )) {
            result[cap.name] = factory.resolveSpecialistProvider(cap)?.getName() ?: "Not configured"
        }
        return result
    }
}
