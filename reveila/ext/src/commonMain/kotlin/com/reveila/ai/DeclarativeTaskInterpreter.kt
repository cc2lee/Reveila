package com.reveila.ai

import com.reveila.util.json.JsonUtil

/**
 * Pure-Kotlin Multiplatform (`commonMain`) deterministic step interpreter for
 * `DECLARATIVE` and `HYBRID` Reveila Tasks.
 *
 * Works identically across Android, iOS, Desktop, and Server with zero `javac`,
 * zero `.dex`, and zero LLM token cost for deterministic steps.
 *
 * Supported step ops:
 * - `set`           : `{ "op": "set", "output": "x", "value": "..." }`
 * - `template`      : `{ "op": "template", "template": "Hello {{name}}", "output": "msg" }`
 * - `regex_extract` : `{ "op": "regex_extract", "input": "{{raw}}", "pattern": "...", "group": 1, "output": "val" }`
 * - `regex_replace` : `{ "op": "regex_replace", "input": "{{raw}}", "pattern": "...", "replacement": "...", "output": "clean" }`
 * - `json_extract`  : `{ "op": "json_extract", "input": "{{body}}", "path": "data.price", "output": "price" }`
 * - `csv_parse`     : `{ "op": "csv_parse", "input": "{{csv}}", "output": "rows" }`
 * - `math`          : `{ "op": "math", "fn": "add|sub|mul|div|pct_change", "a": "{{x}}", "b": "{{y}}", "output": "res" }`
 * - `condition`     : `{ "op": "condition", "left": "{{val}}", "comparator": "gt|gte|lt|lte|eq|neq|contains|not_empty", "right": "100", "stopOnFalse": true }`
 * - `http_get`      : `{ "op": "http_get", "url": "https://...", "output": "body" }`
 * - `call_tool`     : `{ "op": "call_tool", "tool": "knowledge_vault", "args": {...}, "output": "res" }`
 * - `llm_step`      : *(HYBRID mode only)* `{ "op": "llm_step", "prompt": "Summarize {{body}}", "output": "summary" }`
 */
object DeclarativeTaskInterpreter {

    enum class ExecutionMode {
        AI_INTERPRETED,
        DECLARATIVE,
        HYBRID;

        companion object {
            fun parse(raw: String?): ExecutionMode = when (raw?.trim()?.uppercase()) {
                "DECLARATIVE" -> DECLARATIVE
                "HYBRID" -> HYBRID
                else -> AI_INTERPRETED
            }
        }
    }

    data class ExecutionResult(
        val ok: Boolean,
        val output: String,
        val shortCircuited: Boolean = false,
        val stepsExecuted: Int = 0,
        val llmStepsExecuted: Int = 0,
        val variables: Map<String, Any?> = emptyMap(),
        val error: String? = null
    )

    private val PLACEHOLDER_REGEX = Regex("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*\\}\\}")

    fun execute(
        steps: List<Map<String, Any?>>,
        mode: ExecutionMode = ExecutionMode.DECLARATIVE,
        initialVars: Map<String, Any?> = emptyMap(),
        httpGetHandler: ((url: String) -> String)? = null,
        toolInvoker: ((toolName: String, args: Map<String, Any?>) -> String)? = null,
        llmInvoker: ((prompt: String) -> String)? = null,
        onStepProgress: ((stepIndex: Int, op: String) -> Unit)? = null
    ): ExecutionResult {
        if (steps.isEmpty()) {
            return ExecutionResult(ok = false, output = "", error = "Declarative task has no steps.")
        }

        val vars = LinkedHashMap<String, Any?>()
        vars.putAll(initialVars)
        var lastOutput: Any? = ""
        var stepsExecuted = 0
        var llmStepsExecuted = 0

        for ((idx, step) in steps.withIndex()) {
            val op = step["op"]?.toString()?.trim()?.lowercase().orEmpty()
            if (op.isEmpty()) {
                return ExecutionResult(
                    ok = false,
                    output = "",
                    stepsExecuted = stepsExecuted,
                    llmStepsExecuted = llmStepsExecuted,
                    variables = vars,
                    error = "Step #${idx + 1} is missing required field 'op'."
                )
            }
            onStepProgress?.invoke(idx + 1, op)

            val outputVar = step["output"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            try {
                when (op) {
                    "set" -> {
                        val raw = step["value"]
                        val resolved = if (raw is String) interpolate(raw, vars) else raw
                        lastOutput = resolved
                        if (outputVar != null) vars[outputVar] = resolved
                    }

                    "template" -> {
                        val tpl = step["template"]?.toString().orEmpty()
                        val rendered = interpolate(tpl, vars)
                        lastOutput = rendered
                        if (outputVar != null) vars[outputVar] = rendered
                    }

                    "regex_extract" -> {
                        val input = interpolate(step["input"]?.toString().orEmpty(), vars)
                        val pattern = step["pattern"]?.toString().orEmpty()
                        val group = (step["group"] as? Number)?.toInt() ?: 1
                        val match = Regex(pattern).find(input)
                        val extracted = match?.groups?.get(group)?.value ?: ""
                        lastOutput = extracted
                        if (outputVar != null) vars[outputVar] = extracted
                    }

                    "regex_replace" -> {
                        val input = interpolate(step["input"]?.toString().orEmpty(), vars)
                        val pattern = step["pattern"]?.toString().orEmpty()
                        val replacement = interpolate(step["replacement"]?.toString().orEmpty(), vars)
                        val replaced = Regex(pattern).replace(input, replacement)
                        lastOutput = replaced
                        if (outputVar != null) vars[outputVar] = replaced
                    }

                    "json_extract" -> {
                        val input = interpolate(step["input"]?.toString().orEmpty(), vars)
                        val path = step["path"]?.toString().orEmpty()
                        val extracted = extractJsonPath(input, path)
                        lastOutput = extracted
                        if (outputVar != null) vars[outputVar] = extracted
                    }

                    "csv_parse" -> {
                        val input = interpolate(step["input"]?.toString().orEmpty(), vars)
                        val parsed = parseCsv(input)
                        lastOutput = parsed
                        if (outputVar != null) vars[outputVar] = parsed
                    }

                    "math" -> {
                        val fn = step["fn"]?.toString()?.trim()?.lowercase().orEmpty()
                        val a = interpolate(step["a"]?.toString().orEmpty(), vars).toDoubleOrNull()
                            ?: throw IllegalArgumentException("Invalid numeric operand 'a' in math step.")
                        val b = interpolate(step["b"]?.toString().orEmpty(), vars).toDoubleOrNull()
                            ?: throw IllegalArgumentException("Invalid numeric operand 'b' in math step.")
                        val computed = when (fn) {
                            "add", "+" -> a + b
                            "sub", "-" -> a - b
                            "mul", "*" -> a * b
                            "div", "/" -> if (b == 0.0) throw ArithmeticException("Division by zero") else a / b
                            "pct_change" -> if (a == 0.0) 0.0 else ((b - a) / a) * 100.0
                            else -> throw IllegalArgumentException("Unsupported math fn '$fn'")
                        }
                        lastOutput = computed
                        if (outputVar != null) vars[outputVar] = computed
                    }

                    "condition" -> {
                        val left = interpolate(step["left"]?.toString().orEmpty(), vars)
                        val right = interpolate(step["right"]?.toString().orEmpty(), vars)
                        val comp = step["comparator"]?.toString()?.trim()?.lowercase() ?: "eq"
                        val passed = evaluateCondition(left, comp, right)
                        lastOutput = passed
                        if (outputVar != null) vars[outputVar] = passed
                        val stopOnFalse = (step["stopOnFalse"] as? Boolean) ?: true
                        if (!passed && stopOnFalse) {
                            val skipMsg = interpolate(
                                step["falseMessage"]?.toString() ?: "Condition not met ($left $comp $right); skipped remaining steps.",
                                vars
                            )
                            return ExecutionResult(
                                ok = true,
                                output = skipMsg,
                                shortCircuited = true,
                                stepsExecuted = stepsExecuted + 1,
                                llmStepsExecuted = llmStepsExecuted,
                                variables = vars
                            )
                        }
                    }

                    "http_get" -> {
                        val url = interpolate(step["url"]?.toString().orEmpty(), vars)
                        val handler = httpGetHandler
                            ?: throw IllegalStateException("HTTP GET handler is not available in this context.")
                        val body = handler(url)
                        lastOutput = body
                        if (outputVar != null) vars[outputVar] = body
                    }

                    "call_tool" -> {
                        val toolName = step["tool"]?.toString()?.trim().orEmpty()
                        val invoker = toolInvoker
                            ?: throw IllegalStateException("Tool invoker is not available in this context.")
                        @Suppress("UNCHECKED_CAST")
                        val rawArgs = (step["args"] as? Map<String, Any?>).orEmpty()
                        val resolvedArgs = rawArgs.mapValues { (_, v) ->
                            if (v is String) interpolate(v, vars) else v
                        }
                        val toolOut = invoker(toolName, resolvedArgs)
                        lastOutput = toolOut
                        if (outputVar != null) vars[outputVar] = toolOut
                    }

                    "llm_step" -> {
                        if (mode == ExecutionMode.DECLARATIVE) {
                            throw IllegalStateException("Step 'llm_step' is prohibited in pure DECLARATIVE mode. Use executionMode='HYBRID' to combine deterministic steps with LLM reasoning.")
                        }
                        val invoker = llmInvoker
                            ?: throw IllegalStateException("LLM invoker is not available for HYBRID llm_step.")
                        val prompt = interpolate(step["prompt"]?.toString().orEmpty(), vars)
                        val answer = invoker(prompt)
                        llmStepsExecuted++
                        lastOutput = answer
                        if (outputVar != null) vars[outputVar] = answer
                    }

                    else -> throw IllegalArgumentException("Unsupported declarative step op '$op'.")
                }
                stepsExecuted++
            } catch (e: Exception) {
                return ExecutionResult(
                    ok = false,
                    output = "",
                    stepsExecuted = stepsExecuted,
                    llmStepsExecuted = llmStepsExecuted,
                    variables = vars,
                    error = "Step #${idx + 1} ($op) failed: ${e.message}"
                )
            }
        }

        val finalOutput = when (lastOutput) {
            null -> ""
            is String -> lastOutput as String
            else -> JsonUtil.toJsonString(lastOutput)
        }
        return ExecutionResult(
            ok = true,
            output = finalOutput,
            shortCircuited = false,
            stepsExecuted = stepsExecuted,
            llmStepsExecuted = llmStepsExecuted,
            variables = vars
        )
    }

    internal fun interpolate(template: String, vars: Map<String, Any?>): String {
        return PLACEHOLDER_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            vars[key]?.toString() ?: ""
        }
    }

    private fun extractJsonPath(rawJson: String, path: String): Any? {
        if (rawJson.isBlank() || path.isBlank()) return ""
        var current: Any? = JsonUtil.parseJsonStringToMap(rawJson)
        for (segment in path.split('.')) {
            current = when (current) {
                is Map<*, *> -> current[segment]
                is List<*> -> segment.toIntOrNull()?.let { idx -> current.getOrNull(idx) }
                else -> return ""
            }
        }
        return current ?: ""
    }

    private fun parseCsv(rawCsv: String): List<Map<String, String>> {
        val lines = rawCsv.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size < 2) return emptyList()
        val headers = lines.first().split(',').map { it.trim() }
        return lines.drop(1).map { line ->
            val cells = line.split(',').map { it.trim() }
            val row = LinkedHashMap<String, String>()
            headers.forEachIndexed { i, h -> row[h] = cells.getOrElse(i) { "" } }
            row
        }
    }

    private fun evaluateCondition(left: String, comparator: String, right: String): Boolean {
        val leftNum = left.toDoubleOrNull()
        val rightNum = right.toDoubleOrNull()
        return when (comparator) {
            "gt", ">" -> leftNum != null && rightNum != null && leftNum > rightNum
            "gte", ">=" -> leftNum != null && rightNum != null && leftNum >= rightNum
            "lt", "<" -> leftNum != null && rightNum != null && leftNum < rightNum
            "lte", "<=" -> leftNum != null && rightNum != null && leftNum <= rightNum
            "eq", "==" -> if (leftNum != null && rightNum != null) leftNum == rightNum else left.equals(right, ignoreCase = true)
            "neq", "!=" -> if (leftNum != null && rightNum != null) leftNum != rightNum else !left.equals(right, ignoreCase = true)
            "contains" -> left.contains(right, ignoreCase = true)
            "not_empty" -> left.isNotBlank()
            else -> false
        }
    }
}
