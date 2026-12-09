package com.reveila.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeclarativeTaskInterpreterTest {

    @Test
    fun declarativePipeline_executesZeroLlmJsonMathConditionAndTemplate() {
        val steps = listOf(
            mapOf("op" to "http_get", "url" to "https://api.example.com/quote/NVDA", "output" to "raw"),
            mapOf("op" to "json_extract", "input" to "{{raw}}", "path" to "quote.prevClose", "output" to "prev"),
            mapOf("op" to "json_extract", "input" to "{{raw}}", "path" to "quote.price", "output" to "curr"),
            mapOf("op" to "math", "fn" to "pct_change", "a" to "{{prev}}", "b" to "{{curr}}", "output" to "pct"),
            mapOf("op" to "condition", "left" to "{{pct}}", "comparator" to "gte", "right" to "3.0", "stopOnFalse" to true),
            mapOf("op" to "template", "template" to "ALERT: NVDA moved {{pct}}% to {{curr}}", "output" to "msg")
        )

        val result = DeclarativeTaskInterpreter.execute(
            steps = steps,
            mode = DeclarativeTaskInterpreter.ExecutionMode.DECLARATIVE,
            httpGetHandler = { """{"quote":{"prevClose":100.0,"price":105.0}}""" }
        )

        assertTrue(result.ok)
        assertFalse(result.shortCircuited)
        assertEquals(6, result.stepsExecuted)
        assertEquals(0, result.llmStepsExecuted)
        assertEquals("ALERT: NVDA moved 5.0% to 105.0", result.output)
    }

    @Test
    fun hybridPipeline_shortCircuitsWithoutCallingLlmWhenConditionFalse() {
        var llmCalled = false
        val steps = listOf(
            mapOf("op" to "set", "value" to "1.5", "output" to "pct"),
            mapOf("op" to "condition", "left" to "{{pct}}", "comparator" to "gte", "right" to "3.0", "stopOnFalse" to true),
            mapOf("op" to "llm_step", "prompt" to "Write alert for {{pct}}%", "output" to "summary")
        )

        val result = DeclarativeTaskInterpreter.execute(
            steps = steps,
            mode = DeclarativeTaskInterpreter.ExecutionMode.HYBRID,
            llmInvoker = {
                llmCalled = true
                "LLM output"
            }
        )

        assertTrue(result.ok)
        assertTrue(result.shortCircuited)
        assertFalse(llmCalled, "LLM must NOT be invoked when threshold condition is false")
        assertEquals(0, result.llmStepsExecuted)
    }

    @Test
    fun pureDeclarativeMode_blocksLlmStep() {
        val steps = listOf(
            mapOf("op" to "llm_step", "prompt" to "Hello", "output" to "out")
        )

        val result = DeclarativeTaskInterpreter.execute(
            steps = steps,
            mode = DeclarativeTaskInterpreter.ExecutionMode.DECLARATIVE,
            llmInvoker = { "should not run" }
        )

        assertFalse(result.ok)
        assertTrue(result.error?.contains("prohibited in pure DECLARATIVE mode", ignoreCase = true) == true)
    }
}
