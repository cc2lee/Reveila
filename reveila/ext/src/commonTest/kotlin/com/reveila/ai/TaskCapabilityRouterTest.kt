package com.reveila.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TaskCapabilityRouterTest {

    @Test
    fun testStep1ExplicitOverrideLocalSucceedsForOfflineTask() {
        val assessment = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Summarize my local meeting notes into 3 bullet points.",
            executionTarget = "local"
        )
        assertEquals("local", assessment.executionTarget)
        assertEquals(TaskRoutingCategory.LOCAL_TEXT_TRANSFORM, assessment.category)
        assertFalse(assessment.routeToCloud)
        assertFalse(assessment.hasCapabilityConflict)
        assertEquals("EXPLICIT_OVERRIDE_LOCAL", assessment.routingStage)
    }

    @Test
    fun testStep1ExplicitOverrideLocalFailsFastWhenLiveInternetRequired() {
        val assessment = TaskCapabilityRouter.assessTask(
            intent = "news.search",
            prompt = "Find the latest news about AI security and provide a summary.",
            executionTarget = "local"
        )
        assertTrue(assessment.hasCapabilityConflict)
        assertEquals("EXPLICIT_OVERRIDE_CONFLICT", assessment.routingStage)
        assertEquals(TaskRoutingCategory.CLOUD_LIVE_RETRIEVAL, assessment.category)
    }

    @Test
    fun testStep1ExplicitOverrideCloudForcesCloudRoute() {
        val assessment = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Summarize my local meeting notes.",
            executionTarget = "cloud"
        )
        assertEquals("cloud", assessment.executionTarget)
        assertTrue(assessment.routeToCloud)
        assertEquals("EXPLICIT_OVERRIDE_CLOUD", assessment.routingStage)
    }

    @Test
    fun testStep2StaticIntentRegistryShortCircuitsInO1() {
        val newsAssessment = TaskCapabilityRouter.assessTask(
            intent = "news.search",
            prompt = "Find the latest news about AI security and provide a summary.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.CLOUD_LIVE_RETRIEVAL, newsAssessment.category)
        assertTrue(newsAssessment.routeToCloud)
        assertEquals("STATIC_INTENT_REGISTRY", newsAssessment.routingStage)

        val vaultAssessment = TaskCapabilityRouter.assessTask(
            intent = "vault.summarize",
            prompt = "Summarize the key architectural decisions from my indexed Reference Documents.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.LOCAL_TEXT_TRANSFORM, vaultAssessment.category)
        assertFalse(vaultAssessment.routeToCloud)
        assertEquals("STATIC_INTENT_REGISTRY", vaultAssessment.routingStage)
    }

    @Test
    fun testStep3PreprocessorClassifiesIntoSixCategoryTaxonomy() {
        val liveWeb = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "What is the latest bitcoin price today and breaking market news?",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.CLOUD_LIVE_RETRIEVAL, liveWeb.category)
        assertTrue(liveWeb.routeToCloud)

        val localExtract = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Extract dates and amounts from my local notification log.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.LOCAL_STRUCTURED_EXTRACT, localExtract.category)
        assertFalse(localExtract.routeToCloud)

        val localDevice = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Toggle a setting and query local notes.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.LOCAL_DEVICE_ACTION, localDevice.category)
        assertFalse(localDevice.routeToCloud)

        val deepReason = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Analyze a multi-page contract and debug a stack trace.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.CLOUD_DEEP_REASONING, deepReason.category)
        assertTrue(deepReason.routeToCloud)

        val multiStep = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "Research three vendors across apps and compile a comparison report.",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.CLOUD_MULTI_STEP_AGENT, multiStep.category)
        assertTrue(multiStep.routeToCloud)
    }

    @Test
    fun testSimpleConversationalPromptRoutesLocallyWithoutDeepAnalysisAlert() {
        val assessment = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = "are you AI?",
            executionTarget = "auto"
        )
        assertEquals(TaskRoutingCategory.LOCAL_TEXT_TRANSFORM, assessment.category)
        assertTrue(assessment.localCapable)
        assertFalse(assessment.routeToCloud)
        assertEquals("CONVERSATIONAL_FAST_PATH", assessment.routingStage)
    }

    @Test
    fun testSafetyRuleDefaultsUnknownCategoryToCloudDeepReasoning() {
        val fallback = TaskRoutingCategory.fromRawOrSafeDefault("UNKNOWN_HALLUCINATED_CATEGORY")
        assertEquals(TaskRoutingCategory.CLOUD_DEEP_REASONING, fallback)
        assertTrue(fallback.isCloudRoute)
    }

    @Test
    fun testGbnfGrammarEnforcesClosedSixCategories() {
        val gbnf = TaskCapabilityRouter.TASK_ROUTING_GBNF_GRAMMAR
        for (cat in TaskRoutingCategory.entries) {
            assertTrue(gbnf.contains(cat.name), "GBNF grammar missing category ${cat.name}")
        }
    }

    @Test
    fun testLlmProviderFactorySelectsProviderByIntentWithLocalPreference() {
        val factory = object : LlmProviderFactory() {
            override fun getSettings(tab: String): String = """
                {
                  "onboarded.providers": [
                    {
                      "Name": "OpenAI",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://api.openai.com/v1/chat/completions",
                      "Model": "gpt-4o",
                      "Temperature": 0.7,
                      "api.key": "sk-test-openai-key",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "LOCAL_TEXT_TRANSFORM"]
                    },
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-reasoner",
                      "Temperature": 0.7,
                      "api.key": "sk-test-deepseek-key",
                      "Intent.Options": ["CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "gemma-2-2b-it-Q4_K_M.gguf",
                      "Temperature": 0.7,
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()

        // 1. Both OpenAI and On-Device Model support LOCAL_TEXT_TRANSFORM -> On-Device Model wins (higher preference)
        val localSelected = factory.getProviderForIntent("LOCAL_TEXT_TRANSFORM")
        assertEquals("On-Device Model", localSelected?.getName())

        // 2. Only OpenAI supports CLOUD_LIVE_RETRIEVAL -> OpenAI is selected
        val liveSelected = factory.getProviderForIntent("CLOUD_LIVE_RETRIEVAL")
        assertEquals("OpenAI", liveSelected?.getName())

        // 3. Only DeepSeek supports CLOUD_DEEP_REASONING -> DeepSeek is selected
        val deepSelected = factory.getProviderForIntent("CLOUD_DEEP_REASONING")
        assertEquals("DeepSeek", deepSelected?.getName())
    }

    private fun createConfiguredFactory(
        workerName: String,
        governanceName: String
    ): LlmProviderFactory {
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = workerName
            override fun getConfiguredGovernanceName(): String = governanceName
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "$workerName",
                  "ai.governance.llm": "$governanceName",
                  "onboarded.providers": [
                    {
                      "Name": "OpenAI",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://api.openai.com/v1/chat/completions",
                      "Model": "gpt-4o",
                      "Temperature": 0.7,
                      "api.key": "sk-test-openai-key",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "LOCAL_TEXT_TRANSFORM"]
                    },
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-reasoner",
                      "Temperature": 0.7,
                      "api.key": "sk-test-deepseek-key",
                      "Intent.Options": ["CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "gemma-2-2b-it-Q4_K_M.gguf",
                      "Temperature": 0.7,
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()
        return factory
    }

    @Test
    fun testAutoWorkerUsesLocalFirstRuleAcrossAllCategories() {
        val factory = createConfiguredFactory(workerName = "Auto", governanceName = "Disable")
        assertTrue(factory.isAutoWorker())

        // LOCAL_* chooses On-Device Model even though OpenAI also declares LOCAL_TEXT_TRANSFORM
        val localResult = factory.resolveWorkerProviderForIntent("LOCAL_TEXT_TRANSFORM")
        assertTrue(localResult.isAutoMode)
        assertTrue(localResult.isCapable)
        assertEquals("On-Device Model", localResult.providerName)

        // CLOUD_* chooses matching Cloud LLM (OpenAI for live retrieval, DeepSeek for deep reasoning)
        val cloudLive = factory.resolveWorkerProviderForIntent("CLOUD_LIVE_RETRIEVAL")
        assertTrue(cloudLive.isAutoMode)
        assertTrue(cloudLive.isCapable)
        assertEquals("OpenAI", cloudLive.providerName)

        val cloudDeep = factory.resolveWorkerProviderForIntent("CLOUD_DEEP_REASONING")
        assertTrue(cloudDeep.isAutoMode)
        assertTrue(cloudDeep.isCapable)
        assertEquals("DeepSeek", cloudDeep.providerName)
    }

    @Test
    fun testExplicitWorkerEnforcedAndAlertsWhenIncapable() {
        val factory = createConfiguredFactory(workerName = "DeepSeek", governanceName = "Disable")
        assertFalse(factory.isAutoWorker())

        // Capable category succeeds with the explicitly chosen provider
        val capable = factory.resolveWorkerProviderForIntent("CLOUD_DEEP_REASONING")
        assertFalse(capable.isAutoMode)
        assertTrue(capable.isCapable)
        assertEquals("DeepSeek", capable.providerName)

        // Incapable category does NOT silently fall back; returns isCapable=false + alert message
        val incapable = factory.resolveWorkerProviderForIntent("CLOUD_LIVE_RETRIEVAL")
        assertFalse(incapable.isAutoMode)
        assertFalse(incapable.isCapable)
        assertEquals("DeepSeek", incapable.providerName)
        assertTrue(incapable.errorMessage?.contains("cannot handle task type 'CLOUD_LIVE_RETRIEVAL'") == true)
    }

    @Test
    fun testGovernanceResolutionSupportsDisableAutoAndExplicitAlert() {
        val disabled = createConfiguredFactory(workerName = "Auto", governanceName = "Disable")
            .resolveGovernanceProviderForIntent("CLOUD_LIVE_RETRIEVAL")
        assertTrue(disabled.isCapable)
        assertEquals("Disable", disabled.providerName)
        assertEquals(null, disabled.provider)

        // Privacy-first Auto: tiny 2B embedded model is not safety-review capable and Cloud is never silently used
        val autoTinyOnly = createConfiguredFactory(workerName = "Auto", governanceName = "Auto")
            .resolveGovernanceProviderForIntent("LOCAL_STRUCTURED_EXTRACT")
        assertTrue(autoTinyOnly.isAutoMode)
        assertTrue(autoTinyOnly.isCapable)
        assertEquals("Disable", autoTinyOnly.providerName)
        assertEquals(null, autoTinyOnly.provider)
        assertTrue(autoTinyOnly.advisoryMessage?.contains("Deterministic policy guardrails remain active") == true)

        // Explicit tiny embedded model is rejected with a clear alert
        val explicitIncapable = createConfiguredFactory(workerName = "Auto", governanceName = "On-Device Model")
            .resolveGovernanceProviderForIntent("CLOUD_DEEP_REASONING")
        assertFalse(explicitIncapable.isAutoMode)
        assertFalse(explicitIncapable.isCapable)
        assertEquals("On-Device Model", explicitIncapable.providerName)
        assertTrue(explicitIncapable.errorMessage?.contains("not powerful enough for reliable AI Safety Review") == true)

        // Privacy-first Auto selects Self-Hosted private-network model when available
        val selfHostedFactory = object : LlmProviderFactory() {
            override fun getConfiguredGovernanceName(): String = "Auto"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Auto",
                  "onboarded.providers": [
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "qwen2.5-1.5b-instruct-q4_k_m.gguf"
                    },
                    {
                      "Name": "Ollama LAN",
                      "Type": "Self-Hosted",
                      "Provider": "OpenAI",
                      "Endpoint": "http://192.168.1.50:11434/v1/chat/completions",
                      "Model": "qwen2.5:14b"
                    }
                  ]
                }
            """.trimIndent()
        }
        selfHostedFactory.loadProviders()
        val autoSelfHosted = selfHostedFactory.resolveGovernanceProviderForIntent("CLOUD_DEEP_REASONING")
        assertTrue(autoSelfHosted.isAutoMode)
        assertTrue(autoSelfHosted.isCapable)
        assertEquals("Ollama LAN", autoSelfHosted.providerName)

        // Privacy-first Auto selects capable 7B+ desktop local model first
        val desktop7bFactory = object : LlmProviderFactory() {
            override fun getConfiguredGovernanceName(): String = "Auto"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Auto",
                  "onboarded.providers": [
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "http://127.0.0.1:8888/completion",
                      "Model": "qwen2.5-7b-instruct-q4_k_m.gguf"
                    }
                  ]
                }
            """.trimIndent()
        }
        desktop7bFactory.loadProviders()
        val autoDesktopLocal = desktop7bFactory.resolveGovernanceProviderForIntent("CLOUD_DEEP_REASONING")
        assertTrue(autoDesktopLocal.isAutoMode)
        assertTrue(autoDesktopLocal.isCapable)
        assertEquals("On-Device Model", autoDesktopLocal.providerName)
    }

    @Test
    fun testSelfHostedProviderWithoutApiKeyAndDeletedDefaultProviders() {
        val factory = object : LlmProviderFactory() {
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Ollama Local",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "Ollama Local",
                      "Type": "Self-Hosted",
                      "Provider": "OpenAI",
                      "Endpoint": "http://localhost:11434/v1/chat/completions",
                      "Model": "llama3.2",
                      "Temperature": 0.7,
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "CLOUD_DEEP_REASONING"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()

        // Deleted default cloud providers (OpenAI, DeepSeek, Qwen, Google Gemini) are NOT resurrected
        assertEquals(null, factory.getProvider("OpenAI"))
        assertEquals(null, factory.getProvider("DeepSeek"))

        // Self-Hosted provider is configured even with no API key
        assertTrue(factory.isProviderConfigured("Ollama Local"))
        assertEquals("Ollama Local", factory.getProviderForIntent("CLOUD_DEEP_REASONING")?.getName())
    }

    @Test
    fun testAssistantModeDecouplingAndTestedFingerprintGate() {
        var testedFp = ""
        val factory = object : LlmProviderFactory() {
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Ollama Local",
                  "ai.governance.llm": "On-Device Model",
                  "ai.assistant.llm": "Auto",
                  "onboarded.providers": [
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "gemma-2-2b-it-Q4_K_M.gguf",
                      "Tested": true,
                      "Tested.Fingerprint": "$testedFp",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    },
                    {
                      "Name": "Ollama Local",
                      "Type": "Self-Hosted",
                      "Provider": "OpenAI",
                      "Endpoint": "http://localhost:11434/v1/chat/completions",
                      "Model": "llama3.2",
                      "Tested": false,
                      "Tested.Fingerprint": "",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "CLOUD_DEEP_REASONING"]
                    }
                  ]
                }
            """.trimIndent()
        }

        val testResult = factory.testProviderConfigJson(
            """
            {
              "Name": "On-Device Model",
              "Type": "Local",
              "Endpoint": "local://on-device",
              "Model": "gemma-2-2b-it-Q4_K_M.gguf",
              "localModelReady": true
            }
            """.trimIndent()
        )
        val parsedResult = com.reveila.util.json.JsonUtil.parseJsonStringToMap(testResult)
        assertEquals(true, parsedResult["ok"])
        testedFp = parsedResult["fingerprint"]?.toString().orEmpty()
        assertTrue(testedFp.isNotBlank())

        factory.loadProviders()
        assertEquals("Auto", factory.getConfiguredAssistantName())
        assertTrue(factory.isProviderTested("On-Device Model"))
        assertFalse(factory.isProviderTested("Ollama Local"))

        val explicitSel = factory.resolveExplicitProviderForIntent("Ollama Local", "LOCAL_TEXT_TRANSFORM")
        assertTrue(explicitSel.isCapable)
        val missingSel = factory.resolveExplicitProviderForIntent("OpenAI", "CLOUD_DEEP_REASONING")
        assertFalse(missingSel.isCapable)
        assertTrue(missingSel.errorMessage?.contains("Studio -> Configuration") == true)
    }

    @Test
    fun testAutoRouterBalancesCostAndPerformanceAcrossCloudCategories() {
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = "Auto"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "OpenAI",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://api.openai.com/v1/chat/completions",
                      "Model": "gpt-4o",
                      "api.key": "sk-test-openai",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "Google Gemini",
                      "Type": "Cloud",
                      "Provider": "Gemini",
                      "Endpoint": "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                      "Model": "gemini-3-flash",
                      "api.key": "sk-test-gemini",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-reasoner",
                      "api.key": "sk-test-deepseek",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "gemma-2-2b-it-Q4_K_M.gguf",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()

        // Local-first for LOCAL_*
        assertEquals("On-Device Model", factory.resolveWorkerProviderForIntent("LOCAL_TEXT_TRANSFORM").providerName)

        // Economy/fast cloud (Gemini Flash) wins for CLOUD_LIVE_RETRIEVAL over expensive GPT-4o
        assertEquals("Google Gemini", factory.resolveWorkerProviderForIntent("CLOUD_LIVE_RETRIEVAL").providerName)

        // Best cost/performance frontier model (DeepSeek Reasoner) wins for CLOUD_DEEP_REASONING
        assertEquals("DeepSeek", factory.resolveWorkerProviderForIntent("CLOUD_DEEP_REASONING").providerName)

        // Live telemetry: if DeepSeek hits consecutive failures, Auto automatically routes around it to OpenAI
        factory.recordProviderInvocation("DeepSeek", latencyMs = 1500L, success = false)
        factory.recordProviderInvocation("DeepSeek", latencyMs = 1500L, success = false)
        assertEquals("OpenAI", factory.resolveWorkerProviderForIntent("CLOUD_DEEP_REASONING").providerName)
    }

    @Test
    fun testAutoRouterPrefersSelfHostedOverPaidCloudAndHonorsUserConfigOverrides() {
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = "Auto"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "OpenAI",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://api.openai.com/v1/chat/completions",
                      "Model": "gpt-4o",
                      "api.key": "sk-test-openai",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING"]
                    },
                    {
                      "Name": "Ollama LAN",
                      "Type": "Self-Hosted",
                      "Provider": "OpenAI",
                      "Endpoint": "http://192.168.1.50:11434/v1/chat/completions",
                      "Model": "qwen2.5:7b",
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING"]
                    },
                    {
                      "Name": "Custom Enterprise",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://llm.internal.example/v1/chat/completions",
                      "Model": "custom-model-v1",
                      "api.key": "sk-test-enterprise",
                      "Cost.Per1MTokens": 0.20,
                      "Performance.Tier": "FRONTIER",
                      "Intent.Options": ["CLOUD_DEEP_REASONING"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()

        // Free Self-Hosted 7B beats paid GPT-4o for CLOUD_LIVE_RETRIEVAL
        assertEquals("Ollama LAN", factory.resolveWorkerProviderForIntent("CLOUD_LIVE_RETRIEVAL").providerName)

        // User-configured Cost.Per1MTokens + Performance.Tier overrides model priors and wins CLOUD_DEEP_REASONING
        val customProfile = factory.getProviderRoutingProfile("Custom Enterprise")
        assertEquals("USER_CONFIG", customProfile.source)
        assertEquals(0.20, customProfile.costPer1MTokens)
        assertEquals(4.9, customProfile.performanceTier)
        assertEquals("Custom Enterprise", factory.resolveWorkerProviderForIntent("CLOUD_DEEP_REASONING").providerName)
    }

    @Test
    fun testAutoFallsBackToCapableCloudWhenLocalModelNotConfigured() {
        val emptySysHome = "/tmp/reveila-test-no-local-models-${kotlin.random.Random.nextInt(100000, 999999)}"
        val testProps = com.reveila.system.Properties().apply {
            setProperty("system.home", emptySysHome)
        }
        val testContext = object : com.reveila.system.Context {
            override fun getLogger(): com.reveila.system.logging.PlatformLogger? = null
            override fun getProxy(name: String): com.reveila.system.Proxy = throw IllegalArgumentException("No proxy: $name")
            override val properties: com.reveila.system.Properties = testProps
            override val platformAdapter: com.reveila.system.PlatformAdapter? = null
        }
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = "Auto"
            override fun getConfiguredGovernanceName(): String = "Disable"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "local://on-device",
                      "Model": "gemma-2-2b-it-Q4_K_M.gguf",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    },
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-chat",
                      "api.key": "sk-test-deepseek",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION", "CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT", "Video Generation"]
                    },
                    {
                      "Name": "OpenAI",
                      "Type": "Cloud",
                      "Provider": "OpenAI",
                      "Endpoint": "https://api.openai.com/v1/chat/completions",
                      "Model": "gpt-4o",
                      "api.key": "sk-test-openai",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION", "CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    }
                  ]
                }
            """.trimIndent()
        }.apply {
            context = testContext
        }
        factory.loadProviders()

        // No GGUF model exists in emptySysHome/models -> On-Device Model is NOT configured
        assertFalse(factory.getProvider("On-Device Model")!!.isConfigured())

        // For a LOCAL_* task, Auto automatically falls back to the best cost/perf capable Cloud model (DeepSeek over GPT-4o)
        assertEquals("DeepSeek", factory.getProviderForIntent("LOCAL_TEXT_TRANSFORM")?.getName())
        assertEquals("DeepSeek", factory.resolveWorkerProviderForIntent("LOCAL_DEVICE_ACTION").providerName)

        // Custom capability routes to capable Cloud model via capability map
        assertEquals("DeepSeek", factory.getProviderForIntent("Video Generation")?.getName())
    }

    @Test
    fun testAutoFallsBackToCloudWhenLoopbackLocalEndpointHasNoDownloadedModel() {
        // Reproduces Aegin Mobile: the bundled llm.json leaves On-Device Model with
        // Endpoint=http://127.0.0.1:8888/completion, but no GGUF model is downloaded on the device.
        val emptySysHome = "/tmp/reveila-test-no-local-models-loopback-${kotlin.random.Random.nextInt(100000, 999999)}"
        val testProps = com.reveila.system.Properties().apply {
            setProperty("system.home", emptySysHome)
        }
        val testContext = object : com.reveila.system.Context {
            override fun getLogger(): com.reveila.system.logging.PlatformLogger? = null
            override fun getProxy(name: String): com.reveila.system.Proxy = throw IllegalArgumentException("No proxy: $name")
            override val properties: com.reveila.system.Properties = testProps
            override val platformAdapter: com.reveila.system.PlatformAdapter? = null
        }
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = "Auto"
            override fun getConfiguredGovernanceName(): String = "Disable"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "Auto",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "http://127.0.0.1:8888/completion",
                      "Model": "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    },
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-chat",
                      "api.key": "sk-test-deepseek",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION", "CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    }
                  ]
                }
            """.trimIndent()
        }.apply {
            context = testContext
        }
        factory.loadProviders()

        // No GGUF file exists and the loopback llama-server isn't running -> On-Device Model is NOT configured
        assertFalse(factory.getProvider("On-Device Model")!!.isConfigured())

        // Auto must skip the unavailable on-device model and route LOCAL_* tasks to DeepSeek
        assertEquals("DeepSeek", factory.getProviderForIntent("LOCAL_TEXT_TRANSFORM")?.getName())
        assertEquals("DeepSeek", factory.resolveWorkerProviderForIntent("LOCAL_DEVICE_ACTION").providerName)
    }

    @Test
    fun testAutoGuardSkipsLocalWhenConfiguredModelFileMissingEvenIfStrayGgufExists() {
        // Defensive router guard: LocalLlamaProvider.isConfigured() accepts any .gguf in models/,
        // but the Auto router must only choose On-Device Model when the exact configured GGUF is present.
        val fs = com.reveila.system.io.PlatformFileSystem()
        val sysHome = "build/tmp/reveila-guard-stray-gguf-${kotlin.random.Random.nextInt(100000, 999999)}"
        fs.createDirectories(fs.resolve(sysHome, "models"))
        fs.writeBytes(fs.resolve(sysHome, "models/unrelated-other-model.gguf"), ByteArray(1))

        val prevDelegate = LocalLlamaProvider.nativeDelegate
        LocalLlamaProvider.registerNativeDelegate(null)
        try {
            val testProps = com.reveila.system.Properties().apply {
                setProperty("system.home", sysHome)
            }
            val testContext = object : com.reveila.system.Context {
                override fun getLogger(): com.reveila.system.logging.PlatformLogger? = null
                override fun getProxy(name: String): com.reveila.system.Proxy = throw IllegalArgumentException("No proxy: $name")
                override val properties: com.reveila.system.Properties = testProps
                override val platformAdapter: com.reveila.system.PlatformAdapter? = null
            }
            val factory = object : LlmProviderFactory() {
                override fun getConfiguredWorkerName(): String = "Auto"
                override fun getConfiguredGovernanceName(): String = "Disable"
                override fun getSettings(tab: String): String = """
                    {
                      "ai.worker.llm": "Auto",
                      "ai.governance.llm": "Disable",
                      "onboarded.providers": [
                        {
                          "Name": "On-Device Model",
                          "Type": "Local",
                          "Endpoint": "http://127.0.0.1:8888/completion",
                          "Model": "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                          "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                        },
                        {
                          "Name": "DeepSeek",
                          "Type": "Cloud",
                          "Provider": "DeepSeek",
                          "Endpoint": "https://api.deepseek.com/chat/completions",
                          "Model": "deepseek-chat",
                          "api.key": "sk-test-deepseek",
                          "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION", "CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                        }
                      ]
                    }
                """.trimIndent()
            }.apply {
                context = testContext
            }
            factory.loadProviders()

            // The lenient configuration check sees the stray .gguf and treats On-Device Model as configured...
            assertTrue(factory.getProvider("On-Device Model")!!.isConfigured())
            // ...but the Auto guard skips it because the exact configured model file is missing.
            assertEquals("DeepSeek", factory.getProviderForIntent("LOCAL_TEXT_TRANSFORM")?.getName())
            assertEquals("DeepSeek", factory.resolveWorkerProviderForIntent("LOCAL_DEVICE_ACTION").providerName)
        } finally {
            LocalLlamaProvider.registerNativeDelegate(prevDelegate)
            runCatching { fs.delete(sysHome, recursive = true) }
        }
    }

    @Test
    fun testLegacyCloudOnlyIntentsUpgradeAllowsExplicitDeepSeekForLocalTextTransform() {
        val factory = object : LlmProviderFactory() {
            override fun getConfiguredWorkerName(): String = "DeepSeek"
            override fun getConfiguredGovernanceName(): String = "Disable"
            override fun getSettings(tab: String): String = """
                {
                  "ai.worker.llm": "DeepSeek",
                  "ai.governance.llm": "Disable",
                  "onboarded.providers": [
                    {
                      "Name": "DeepSeek",
                      "Type": "Cloud",
                      "Provider": "DeepSeek",
                      "Endpoint": "https://api.deepseek.com/chat/completions",
                      "Model": "deepseek-chat",
                      "Api.Key": "sk-test-deepseek",
                      "Tested": true,
                      "Intent.Options": ["CLOUD_LIVE_RETRIEVAL", "CLOUD_DEEP_REASONING", "CLOUD_MULTI_STEP_AGENT"]
                    },
                    {
                      "Name": "On-Device Model",
                      "Type": "Local",
                      "Endpoint": "http://127.0.0.1:8888/completion",
                      "Model": "qwen2.5-14b-instruct-q4_k_m.gguf",
                      "Intent.Options": ["LOCAL_TEXT_TRANSFORM", "LOCAL_STRUCTURED_EXTRACT", "LOCAL_DEVICE_ACTION"]
                    }
                  ]
                }
            """.trimIndent()
        }
        factory.loadProviders()

        val deepSeek = factory.getProvider("DeepSeek")!!
        assertTrue(deepSeek.supportsIntent("LOCAL_TEXT_TRANSFORM"))
        assertTrue(deepSeek.supportsIntent("CLOUD_DEEP_REASONING"))

        val assessmentJson = factory.assessPromptForProviderJson("Summarize this paragraph for me", "DeepSeek")
        assertTrue(assessmentJson.contains("\"isCapable\":true") || assessmentJson.contains("\"isCapable\": true"))
    }

    @Test
    fun testShortFollowUpAffirmationRetainsPriorLiveRetrievalContext() {
        val enriched = TaskCapabilityRouter.buildContextAwareRoutingPrompt(
            currentPrompt = "yes",
            recentUserPrompt = "What's the weather in Montgomery today?",
            recentAssistantReply = "Clear and dry all day. Want the hourly breakdown or a multi-day outlook?"
        )
        assertTrue(enriched.contains("[Follow-up context]"))

        val assessment = TaskCapabilityRouter.assessTask(
            intent = "auto",
            prompt = enriched,
            executionTarget = "auto",
            allowLocalSlm = false
        )
        assertEquals(TaskRoutingCategory.CLOUD_LIVE_RETRIEVAL, assessment.category)
        assertTrue(assessment.routeToCloud)
        assertTrue(assessment.requiresLiveInternet)

        // Unrelated full prompts must NOT inherit the previous turn's live-web classification
        val unrelated = TaskCapabilityRouter.buildContextAwareRoutingPrompt(
            currentPrompt = "Write a haiku about a quiet pine forest in winter",
            recentUserPrompt = "What's the weather in Montgomery today?",
            recentAssistantReply = "Want the hourly breakdown or a multi-day outlook?"
        )
        assertEquals("Write a haiku about a quiet pine forest in winter", unrelated)
    }
}
