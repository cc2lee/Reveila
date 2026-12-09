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
            diagnostics = listOf("In-process Java plugin compilation is only available on JVM hosts. Delegate forging to a Reveila JVM Cluster Lead Node.")
        )
    }
}
