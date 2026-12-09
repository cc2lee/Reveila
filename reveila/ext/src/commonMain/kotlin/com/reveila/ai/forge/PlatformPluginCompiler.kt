package com.reveila.ai.forge

/**
 * Platform-specific in-process Java plugin compiler, JAR packager, and isolated smoke-test runner.
 * - JVM (Desktop / Server): compiles with JDK's {@code ToolProvider.getSystemJavaCompiler()},
 *   packages into a JAR, computes SHA-256, and runs smoke tests in a disposable ClassLoader.
 * - Android / Native: returns a structured message indicating forging requires a JVM host or Cluster Lead.
 */
expect object PlatformPluginCompiler {
    fun isCompilationSupported(): Boolean

    fun compilePackageAndSmokeTest(
        pluginId: String,
        className: String,
        sourceCode: String,
        stagingDirPath: String,
        smokeTestMethodName: String? = null,
        smokeTestArgs: List<Any?> = emptyList(),
        timeoutSeconds: Long = 10L
    ): PluginCompileResult
}
