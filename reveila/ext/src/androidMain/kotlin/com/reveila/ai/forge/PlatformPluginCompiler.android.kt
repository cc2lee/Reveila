package com.reveila.ai.forge

actual object PlatformPluginCompiler {
    actual fun isCompilationSupported(): Boolean = false

    actual fun compilePackageAndSmokeTest(
        pluginId: String,
        className: String,
        sourceCode: String,
        stagingDirPath: String,
        smokeTestMethodName: String?,
        smokeTestArgs: List<Any?>,
        timeoutSeconds: Long
    ): PluginCompileResult {
        return PluginCompileResult(
            success = false,
            diagnostics = listOf("In-process Java plugin compilation is not available on Android. Pair with a Reveila Desktop or Server Lead Node to forge and run custom plugins.")
        )
    }
}
