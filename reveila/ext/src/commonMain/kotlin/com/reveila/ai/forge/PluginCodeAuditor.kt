package com.reveila.ai.forge

/**
 * Gate 3: Static Security Auditor for AI-synthesized Java plugin source code.
 * Scans code prior to compilation and blocks dangerous JVM / OS escape primitives.
 */
object PluginCodeAuditor {

    private val PLUGIN_ID_REGEX = Regex("^[A-Za-z][A-Za-z0-9_-]{1,63}$")
    private val PACKAGE_REGEX = Regex("^\\s*package\\s+com\\.reveila\\.forged(\\.[a-z0-9_]+)*\\s*;", RegexOption.MULTILINE)

    private val FORBIDDEN_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("\\bRuntime\\s*\\.\\s*getRuntime\\s*\\(") to "Prohibited process execution: Runtime.getRuntime()",
        Regex("\\bProcessBuilder\\b") to "Prohibited process execution: ProcessBuilder",
        Regex("\\bSystem\\s*\\.\\s*exit\\s*\\(") to "Prohibited JVM termination: System.exit()",
        Regex("\\bRuntime\\s*\\.\\s*getRuntime\\s*\\(.*\\)\\s*\\.\\s*halt\\s*\\(") to "Prohibited JVM termination: Runtime.halt()",
        Regex("\\bsun\\.misc\\.Unsafe\\b|\\bjdk\\.internal\\.misc\\.Unsafe\\b") to "Prohibited low-level memory access: Unsafe",
        Regex("\\bsetAccessible\\s*\\(\\s*true\\s*\\)") to "Prohibited reflection bypass: setAccessible(true)",
        Regex("\\bMethodHandles\\s*\\.\\s*privateLookupIn\\b") to "Prohibited reflection bypass: MethodHandles.privateLookupIn",
        Regex("\\bSystem\\s*\\.\\s*load(Library)?\\s*\\(") to "Prohibited native library loading: System.load/loadLibrary",
        Regex("\\bURLClassLoader\\b|\\bdefineClass\\s*\\(") to "Prohibited dynamic ClassLoader escape",
        Regex("\\bjavax\\.script\\.ScriptEngineManager\\b") to "Prohibited nested dynamic script engine",
        Regex("\\bFiles\\s*\\.\\s*delete(IfExists)?\\s*\\(") to "Prohibited uncontrolled file deletion in forged plugin"
    )

    private val NETWORK_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("\\bjava\\.net\\.(Socket|ServerSocket|DatagramSocket|URL|HttpURLConnection)\\b") to "Network access blocked by global perimeter",
        Regex("\\bjava\\.net\\.http\\.HttpClient\\b") to "HTTP client access blocked by global perimeter"
    )

    fun isValidPluginId(pluginId: String): Boolean {
        return PLUGIN_ID_REGEX.matches(pluginId)
    }

    fun audit(
        pluginId: String,
        sourceCode: String,
        internetAccessBlocked: Boolean = false
    ): PluginAuditResult {
        val violations = mutableListOf<String>()

        if (!isValidPluginId(pluginId)) {
            violations.add("Invalid pluginId '$pluginId': must start with a letter and contain only [A-Za-z0-9_-] (2-64 chars).")
        }

        if (sourceCode.isBlank()) {
            violations.add("Source code cannot be empty.")
            return PluginAuditResult(passed = false, violations = violations)
        }

        if (!PACKAGE_REGEX.containsMatchIn(sourceCode)) {
            violations.add("Forged plugins must declare package 'com.reveila.forged' (or a subpackage).")
        }

        for ((regex, message) in FORBIDDEN_PATTERNS) {
            if (regex.containsMatchIn(sourceCode)) {
                violations.add(message)
            }
        }

        if (internetAccessBlocked) {
            for ((regex, message) in NETWORK_PATTERNS) {
                if (regex.containsMatchIn(sourceCode)) {
                    violations.add(message)
                }
            }
        }

        return PluginAuditResult(passed = violations.isEmpty(), violations = violations)
    }
}
