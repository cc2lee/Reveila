package com.reveila.ai

import com.reveila.crypto.Cryptographer
import com.reveila.safety.ManagedInvocation
import com.reveila.safety.MetadataRegistry
import com.reveila.service.DataService
import com.reveila.system.Context
import com.reveila.system.PlatformAdapter
import com.reveila.system.Properties
import com.reveila.system.Proxy
import com.reveila.system.io.PlatformFileSystem
import com.reveila.system.logging.PlatformLogger
import com.reveila.system.platform.PlatformSystem
import com.reveila.util.json.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MultimodalOrchestratorTest {

    private class FakeSpecialistProvider(
        private val providerName: String,
        private val capabilities: Set<ModelCapability>,
        private val handler: (LlmRequest) -> LlmResponse
    ) : LlmProvider {
        val capturedRequests = mutableListOf<LlmRequest>()

        override fun invoke(request: LlmRequest): LlmResponse {
            capturedRequests.add(request)
            return handler(request)
        }

        override fun isEnabled(): Boolean = true
        override fun isConfigured(): Boolean = true
        override fun getName(): String = providerName
        override fun getCapabilities(): Set<ModelCapability> = capabilities
        override fun getSupportedIntents(): List<String> = TaskRoutingCategory.entries.map { it.name }
    }

    private class MultiProviderStubFactory(
        private val primaryWorker: LlmProvider,
        private val allProviders: Map<String, LlmProvider>
    ) : LlmProviderFactory() {
        override fun onStart() {}
        override fun getActiveProvider(): LlmProvider = primaryWorker
        override fun getProvider(name: String?): LlmProvider? =
            allProviders.entries.firstOrNull { it.key.equals(name?.trim(), ignoreCase = true) }?.value
        override fun isProviderConfigured(name: String?): Boolean = getProvider(name) != null
        override fun getProviderForIntent(intentCategory: String?): LlmProvider = primaryWorker

        override fun resolveSpecialistProvider(capability: ModelCapability): LlmProvider? {
            val bound = getSpecialistBindings()[capability]
            if (!bound.isNullOrBlank()) {
                getProvider(bound)?.let { return it }
            }
            return allProviders.values.firstOrNull { it.isEnabled() && it.isConfigured() && it.supportsCapability(capability) }
        }

        override fun resolveWorkerProviderForIntent(intentCategory: String?, forceAuto: Boolean): ProviderSelectionResult {
            return ProviderSelectionResult(primaryWorker, primaryWorker.getName(), forceAuto, true, TaskRoutingCategory.fromRawOrSafeDefault(intentCategory).name)
        }

        override fun resolveExplicitProviderForIntent(providerName: String, intentCategory: String?): ProviderSelectionResult {
            val target = getProvider(providerName) ?: primaryWorker
            return ProviderSelectionResult(target, target.getName(), false, true, TaskRoutingCategory.fromRawOrSafeDefault(intentCategory).name)
        }

        override fun resolveGovernanceProviderForIntent(intentCategory: String?): ProviderSelectionResult {
            return ProviderSelectionResult(null, "Disable", false, true, TaskRoutingCategory.fromRawOrSafeDefault(intentCategory).name)
        }
    }

    private class SimpleProxy(private val name: String, private val target: Any) : Proxy {
        override fun getName(): String = name
        override fun getRequiredRoles(): List<String> = emptyList()
        override fun invoke(methodName: String, args: Array<out Any?>?): Any? = null
        override fun getInstance(): Any = target
    }

    private fun freshDir(tag: String): String {
        val dir = "./build/tmp/multimodal-$tag-${PlatformSystem.currentTimeMillis()}"
        val fs = PlatformFileSystem()
        if (fs.exists(dir)) fs.delete(dir, recursive = true)
        fs.createDirectories(dir)
        return dir
    }

    @Test
    fun conductorDelegatesPhotoToVisionSpecialistAndAudioToAudioSpecialistBeforeFinalizing() {
        val dir = freshDir("conductor")

        val textOnlyConductor = FakeSpecialistProvider(
            providerName = "LocalQwenConductor",
            capabilities = setOf(ModelCapability.TEXT_REASONING, ModelCapability.TOOL_CALLING)
        ) {
            LlmResponse(
                content = """{"status":"completed","reasoning":"Combined vision and audio specialist analyses.","result":"1. Modernize the oak coffee table\n2. Add warm floor lamps as requested in your voice memo","confidence-score":0.95}""",
                finishReason = "stop",
                usage = null,
                toolCalls = null,
                requestId = null
            )
        }

        val visionSpecialist = FakeSpecialistProvider(
            providerName = "GeminiVision",
            capabilities = setOf(ModelCapability.VISION)
        ) {
            LlmResponse(
                content = "Living room with hardwood floors, beige sofa, and an oak coffee table.",
                finishReason = "stop",
                usage = null,
                toolCalls = null,
                requestId = null
            )
        }

        val audioSpecialist = FakeSpecialistProvider(
            providerName = "LocalWhisperSTT",
            capabilities = setOf(ModelCapability.AUDIO_INPUT)
        ) {
            LlmResponse(
                content = "Transcript: Please suggest modern lighting and keep the beige sofa.",
                finishReason = "stop",
                usage = null,
                toolCalls = null,
                requestId = null
            )
        }

        val imageGenSpecialist = FakeSpecialistProvider(
            providerName = "ImagenSpecialist",
            capabilities = setOf(ModelCapability.IMAGE_GENERATION)
        ) {
            LlmResponse(
                content = "Generated modern living room concept preview.",
                finishReason = "stop",
                usage = null,
                toolCalls = null,
                requestId = null,
                attachments = listOf(
                    MediaAttachment(
                        modality = MediaModality.IMAGE,
                        mimeType = "image/png",
                        filePath = "/vault/generated/living-room-opt1.png",
                        fileName = "living-room-opt1.png"
                    )
                )
            )
        }

        val factory = MultiProviderStubFactory(
            primaryWorker = textOnlyConductor,
            allProviders = mapOf(
                textOnlyConductor.getName() to textOnlyConductor,
                visionSpecialist.getName() to visionSpecialist,
                audioSpecialist.getName() to audioSpecialist,
                imageGenSpecialist.getName() to imageGenSpecialist
            )
        ).apply {
            setSpecialistProvider(ModelCapability.VISION, "GeminiVision")
            setSpecialistProvider(ModelCapability.AUDIO_INPUT, "LocalWhisperSTT")
            setSpecialistProvider(ModelCapability.IMAGE_GENERATION, "ImagenSpecialist")
        }

        val props = Properties().apply {
            setProperty("data.dir", dir)
            setProperty("system.home", dir)
            setProperty("ai.worker.llm", textOnlyConductor.getName())
            setProperty("ai.assistant.llm", textOnlyConductor.getName())
            setProperty("ai.governance.llm", "Disable")
        }
        val proxies = mutableMapOf<String, Proxy>()
        val ctx = object : Context {
            override fun getLogger(): PlatformLogger? = null
            override val properties: Properties = props
            override val cryptographer: Cryptographer? = null
            override val platformAdapter: PlatformAdapter? = null
            override fun getProxy(name: String): Proxy = proxies[name] ?: throw IllegalArgumentException("Missing $name")
        }
        val ds = DataService().apply { context = ctx; start() }
        proxies["DataService"] = SimpleProxy("DataService", ds)
        val sm = AgentSessionManager().apply { context = ctx; start() }
        proxies["AgentSessionManager"] = SimpleProxy("AgentSessionManager", sm)
        val orch = OrchestrationService().apply { context = ctx; start() }
        proxies["OrchestrationService"] = SimpleProxy("OrchestrationService", orch)
        val mr = MetadataRegistry().apply { context = ctx; start() }
        proxies["MetadataRegistry"] = SimpleProxy("MetadataRegistry", mr)
        val mi = object : ManagedInvocation() { override fun onStart() {} }.apply { context = ctx; start() }
        proxies["ManagedInvocation"] = SimpleProxy("ManagedInvocation", mi)
        factory.context = ctx; factory.start()
        proxies["LlmProviderFactory"] = SimpleProxy("LlmProviderFactory", factory)
        val instStore = AgentInstructionStore().apply { context = ctx; start() }
        proxies[AgentInstructionStore.COMPONENT_NAME] = SimpleProxy(AgentInstructionStore.COMPONENT_NAME, instStore)

        val fabric = AgenticFabric().apply { context = ctx; start() }

        // 1. User sends a photo + voice memo to a text-only Conductor
        val response = fabric.askAgentWithAttachments(
            userIntent = "Suggest redesign ideas based on my photo and voice note.",
            attachments = listOf(
                MediaAttachment(modality = MediaModality.IMAGE, mimeType = "image/jpeg", filePath = "/photos/room.jpg", fileName = "room.jpg"),
                MediaAttachment(modality = MediaModality.AUDIO, mimeType = "audio/m4a", filePath = "/audio/memo.m4a", fileName = "memo.m4a")
            ),
            spaceId = "home"
        )

        assertEquals(1, visionSpecialist.capturedRequests.size)
        assertEquals(1, audioSpecialist.capturedRequests.size)
        val conductorUserMsg = textOnlyConductor.capturedRequests.last().messages.last { it.role == LlmRole.USER }.content
        assertTrue(conductorUserMsg.contains("Specialist IMAGE Analysis via GeminiVision"))
        assertTrue(conductorUserMsg.contains("hardwood floors"))
        assertTrue(conductorUserMsg.contains("Specialist AUDIO Analysis via LocalWhisperSTT"))
        assertTrue(conductorUserMsg.contains("warm floor lamps") || conductorUserMsg.contains("modern lighting"))
        assertTrue(response["answer"].toString().contains("oak coffee table"))

        // 2. Mid-turn image generation via multimodal_specialist tool
        val coordinator = fabric.getToolCoordinator()!!
        val session = AgentSession("sess-mm", "trace-mm", spaceId = "home")
        val genOut = coordinator.authorizeAndExecute(
            toolCallObj = mapOf(
                "name" to "generate_image",
                "arguments" to mapOf(
                    "action" to "generate_image",
                    "prompt" to "Modern living room with beige sofa and warm floor lamps"
                )
            ),
            session = session,
            actorId = "alice",
            preferredProviderName = null
        )
        val genMap = JsonUtil.parseJsonStringToMap(genOut)
        assertEquals(true, genMap["ok"])
        assertEquals("ImagenSpecialist", genMap["provider"])
        val outAtts = genMap["attachments"] as List<*>
        assertEquals(1, outAtts.size)
    }

    @Test
    fun nativeMultimodalWorkerReceivesAttachmentsDirectlyWithoutExtraHop() {
        val nativeVisionWorker = FakeSpecialistProvider(
            providerName = "GeminiProMultimodal",
            capabilities = setOf(ModelCapability.TEXT_REASONING, ModelCapability.VISION, ModelCapability.VIDEO_INPUT)
        ) {
            LlmResponse("Direct vision answer", "stop", null, null, null)
        }
        val factory = MultiProviderStubFactory(
            primaryWorker = nativeVisionWorker,
            allProviders = mapOf(nativeVisionWorker.getName() to nativeVisionWorker)
        )
        val orchestrator = MultimodalOrchestrator(llmFactoryProvider = { factory })
        val photo = MediaAttachment(modality = MediaModality.IMAGE, mimeType = "image/png", filePath = "/img/chart.png")

        val prep = orchestrator.preprocessAttachments("Explain this chart", listOf(photo), nativeVisionWorker)
        assertEquals(1, prep.passthroughAttachments.size)
        assertEquals(0, prep.specialistResults.size)
        assertEquals("Explain this chart", prep.enrichedPrompt)
    }
}
