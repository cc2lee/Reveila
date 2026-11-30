package com.reveila.tools.multimodal
import com.reveila.ai.MediaAttachment
import com.reveila.ai.MediaModality
import com.reveila.ai.ModelCapability
import com.reveila.ai.MultimodalOrchestrator
import com.reveila.ai.ReveilaTool
import com.reveila.util.json.JsonUtil

/**
 * Built-in Reveila tool (`multimodal_specialist`) allowing the main Worker LLM (Conductor)
 * to delegate image generation, photo/vision analysis, audio transcription, speech synthesis,
 * and video analysis to specialized LLM providers mid-turn.
 */
class MultimodalSpecialistTool(
    private val orchestratorProvider: () -> MultimodalOrchestrator?
) : ReveilaTool {

    override fun getName(): String = "multimodal_specialist"

    override fun getDescription(): String =
        "Delegate media generation or analysis to a specialized LLM (image generation, vision/photo analysis, " +
            "audio transcription, speech synthesis, or video analysis). Actions: generate_image, analyze_image, " +
            "transcribe_audio, analyze_video, synthesize_speech, list_specialists."

    @Suppress("UNCHECKED_CAST")
    override fun execute(args: Map<String, Any?>): String {
        val orchestrator = orchestratorProvider()
            ?: return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "MultimodalOrchestrator is not available."))

        val action = (args["action"] as? String)?.trim()?.lowercase()
            ?: inferAction(args)

        if (action == "list_specialists" || action == "list" || action == "status") {
            return JsonUtil.toJsonString(
                mapOf(
                    "ok" to true,
                    "specialists" to orchestrator.describeConfiguredSpecialists()
                )
            )
        }

        val capability = when (action) {
            "generate_image", "create_image", "draw", "image_gen" -> ModelCapability.IMAGE_GENERATION
            "analyze_image", "vision", "describe_image", "ocr" -> ModelCapability.VISION
            "transcribe_audio", "analyze_audio", "stt" -> ModelCapability.AUDIO_INPUT
            "synthesize_speech", "text_to_speech", "tts" -> ModelCapability.AUDIO_OUTPUT
            "analyze_video", "video" -> ModelCapability.VIDEO_INPUT
            else -> ModelCapability.fromRawOrNull(args["capability"]?.toString())
                ?: return JsonUtil.toJsonString(
                    mapOf("ok" to false, "error" to "Unsupported action '$action'. Use generate_image, analyze_image, transcribe_audio, analyze_video, synthesize_speech, or list_specialists.")
                )
        }

        val prompt = (args["prompt"] ?: args["text"] ?: args["description"] ?: args["instruction"])
            ?.toString()?.trim().orEmpty()
        if (prompt.isEmpty() && capability == ModelCapability.IMAGE_GENERATION) {
            return JsonUtil.toJsonString(mapOf("ok" to false, "error" to "A 'prompt' describing the image is required."))
        }

        val attachments = extractAttachments(args, capability)
        val preferredProvider = (args["provider"] as? String)?.trim()?.takeIf { it.isNotEmpty() }

        val res = orchestrator.invokeSpecialist(
            capability = capability,
            prompt = prompt.ifBlank { "Analyze the attached media." },
            attachments = attachments,
            preferredProvider = preferredProvider
        )

        return JsonUtil.toJsonString(
            linkedMapOf(
                "ok" to res.ok,
                "capability" to res.capability.name,
                "provider" to res.providerName,
                "output" to res.textOutput,
                "attachments" to res.generatedAttachments.map { it.toMap() },
                "error" to (res.error ?: "")
            )
        )
    }

    private fun inferAction(args: Map<String, Any?>): String {
        val path = (args["filePath"] ?: args["path"] ?: args["url"])?.toString().orEmpty()
        val mime = args["mimeType"]?.toString()
        if (path.isNotBlank() || !mime.isNullOrBlank()) {
            return when (MediaModality.fromPathOrMime(path, mime)) {
                MediaModality.IMAGE -> "analyze_image"
                MediaModality.AUDIO -> "transcribe_audio"
                MediaModality.VIDEO -> "analyze_video"
                MediaModality.DOCUMENT -> "analyze_image"
            }
        }
        return if (!args["prompt"]?.toString().isNullOrBlank()) "generate_image" else "list_specialists"
    }

    private fun extractAttachments(args: Map<String, Any?>, capability: ModelCapability): List<MediaAttachment> {
        val result = mutableListOf<MediaAttachment>()
        val rawList = args["attachments"] as? List<*>
        rawList?.forEach { item ->
            val map = item as? Map<*, *> ?: return@forEach
            val strMap = map.entries.associate { (k, v) -> k.toString() to v }
            MediaAttachment.fromMap(strMap)?.let { result.add(it) }
        }
        val singlePath = (args["filePath"] ?: args["path"])?.toString()?.trim().orEmpty()
        val singleUrl = args["url"]?.toString()?.trim().orEmpty()
        val singleBase64 = args["base64Data"]?.toString()?.trim().orEmpty()
        if (singlePath.isNotEmpty() || singleUrl.isNotEmpty() || singleBase64.isNotEmpty()) {
            val mime = args["mimeType"]?.toString()?.trim().orEmpty()
            val modality = when (capability) {
                ModelCapability.VISION -> MediaModality.IMAGE
                ModelCapability.AUDIO_INPUT -> MediaModality.AUDIO
                ModelCapability.VIDEO_INPUT -> MediaModality.VIDEO
                else -> MediaModality.fromPathOrMime(singlePath.ifBlank { singleUrl }, mime)
            }
            result.add(
                MediaAttachment(
                    modality = modality,
                    mimeType = mime.ifBlank {
                        when (modality) {
                            MediaModality.IMAGE -> "image/png"
                            MediaModality.AUDIO -> "audio/mpeg"
                            MediaModality.VIDEO -> "video/mp4"
                            MediaModality.DOCUMENT -> "application/octet-stream"
                        }
                    },
                    filePath = singlePath,
                    url = singleUrl,
                    base64Data = singleBase64,
                    fileName = singlePath.substringAfterLast('/').substringAfterLast('\\')
                )
            )
        }
        return result
    }
}
