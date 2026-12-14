package com.reveila.ai

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tier 2 — Optional Live DeepSeek Canary Suite.
 *
 * Disabled by default so normal CI and local unit tests stay fast and $0.
 * Enable by setting:
 *   -Daegin.live.canary=true -Daegin.deepseek.apiKey=<KEY>
 * or environment variables:
 *   AEGIN_LIVE_CANARY=true and DEEPSEEK_API_KEY=<KEY>
 */
class AeginLiveCanaryTest {

    private fun resolveCanaryConfig(): Pair<Boolean, String> {
        val enabled = System.getProperty("aegin.live.canary").equals("true", ignoreCase = true) ||
            System.getenv("AEGIN_LIVE_CANARY").equals("true", ignoreCase = true)
        val apiKey = System.getProperty("aegin.deepseek.apiKey")?.takeIf { it.isNotBlank() }
            ?: System.getenv("DEEPSEEK_API_KEY")?.takeIf { it.isNotBlank() }
            ?: ""
        return enabled to apiKey
    }

    @Test
    fun testDeepSeekLiveCanaryInvariants() {
        val (enabled, apiKey) = resolveCanaryConfig()
        if (!enabled || apiKey.isBlank()) {
            println("[AeginLiveCanaryTest] Skipped (set AEGIN_LIVE_CANARY=true and DEEPSEEK_API_KEY to enable).")
            return
        }

        val provider = OpenAiLlmProvider().apply {
            endpoint = "https://api.deepseek.com/v1/chat/completions"
            model = "deepseek-chat"
            this.apiKey = apiKey
            temperature = 0.2
        }
        val fabric = AgenticFabric()

        val req1 = LlmRequest.builder()
            .modelId("deepseek-chat")
            .addMessage(ReveilaMessage.system("Answer concisely in plain Markdown. Do not wrap in JSON."))
            .addMessage(ReveilaMessage.user("How many moons does Earth have?"))
            .build()

        val resp1 = provider.invoke(req1).content.orEmpty()
        val cleaned1 = fabric.stripInternalProtocolEnvelopes(resp1)

        assertTrue(cleaned1.isNotBlank(), "DeepSeek canary must return a non-empty answer")
        assertTrue(
            cleaned1.contains("1") || cleaned1.contains("one", ignoreCase = true),
            "Expected answer about Earth's 1 moon, got: $cleaned1"
        )
        assertFalse(
            cleaned1.contains("\"confidence-score\""),
            "Raw internal protocol JSON must not leak into user-visible text: $cleaned1"
        )
        assertFalse(
            cleaned1.contains("\"status\": \"COMPLETED\""),
            "Raw status envelope must not leak into user-visible text: $cleaned1"
        )
    }
}
